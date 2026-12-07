package net.kdt.pojavlaunch.recording;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioPlaybackCaptureConfiguration;
import android.media.AudioRecord;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.media.MediaRecorder;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.Surface;
import android.view.WindowManager;
import android.widget.Toast;

import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.core.content.ContextCompat;

import net.kdt.pojavlaunch.R;

import java.nio.ByteBuffer;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Records the screen, the game's sound and the microphone (as its own audio track) into one MP4
 * in Movies/Duotone. The microphone is read by a second AudioRecord, so voice chat mods keep
 * working and the mic keeps recording even when voice chat is muted.
 * Needs Android 10+ (audio playback capture).
 */
public class RecordingService extends Service {
    private static final String TAG = "DuotoneRecording";
    public static final String ACTION_START = "net.kdt.pojavlaunch.recording.START";
    public static final String ACTION_STOP = "net.kdt.pojavlaunch.recording.STOP";
    public static final String EXTRA_RESULT_CODE = "result_code";
    public static final String EXTRA_DATA = "data";
    private static final String CHANNEL_ID = "duotone_recording";
    private static final int NOTIFICATION_ID = 7411;
    private static final int SAMPLE_RATE = 44100;

    private static volatile boolean sRunning;
    private static volatile long sStartMs;

    public static boolean isRunning() { return sRunning; }
    public static long startedAtMs() { return sStartMs; }

    private final Object mMuxLock = new Object();
    private final Handler mMain = new Handler(Looper.getMainLooper());
    private final AtomicBoolean mStopping = new AtomicBoolean(false);
    private MediaProjection mProjection;
    private VirtualDisplay mDisplay;
    private MediaCodec mVideoEnc;
    private MediaMuxer mMuxer;
    private ParcelFileDescriptor mPfd;
    private Uri mOutUri;
    private AudioRecord mGameRec;
    private AudioRecord mMicRec;
    private Thread mVideoThread;
    private Thread mGameThread;
    private Thread mMicThread;
    private volatile boolean mRunning;
    private volatile boolean mFinishing;
    private volatile long mDeadlineNs;
    private int mExpectedTracks;
    private int mAddedTracks;
    private boolean mMuxStarted;
    private long mBaseUs;

    @Nullable
    @Override
    public IBinder onBind(Intent intent) { return null; }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        if (ACTION_STOP.equals(action)) {
            if (sRunning) stopRecording(); else stopSelf();
            return START_NOT_STICKY;
        }
        if (ACTION_START.equals(action) && !sRunning) {
            if (!startRecording(intent)) {
                cleanupAfterFailure();
                stopForeground(true);
                stopSelf();
            }
        } else if (!sRunning) {
            stopSelf();
        }
        return START_NOT_STICKY;
    }

    private boolean hasMic() {
        return ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED;
    }

    private void toast(final String text) {
        mMain.post(() -> Toast.makeText(getApplicationContext(), text, Toast.LENGTH_LONG).show());
    }

    private boolean startRecording(Intent intent) {
        if (Build.VERSION.SDK_INT < 29) {
            toast("Recording needs Android 10 or newer");
            return false;
        }
        startAsForeground();
        Intent data = intent.getParcelableExtra(EXTRA_DATA);
        int resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0);
        if (data == null) return false;
        try {
            MediaProjectionManager mpm = (MediaProjectionManager)
                    getSystemService(Context.MEDIA_PROJECTION_SERVICE);
            mProjection = mpm.getMediaProjection(resultCode, data);
            mProjection.registerCallback(new MediaProjection.Callback() {
                @Override
                public void onStop() { stopRecording(); }
            }, mMain);

            setupOutput();
            Surface input = setupVideoEncoder();
            DisplayMetrics dm = new DisplayMetrics();
            ((WindowManager) getSystemService(Context.WINDOW_SERVICE))
                    .getDefaultDisplay().getRealMetrics(dm);
            int[] size = videoSize(dm);
            // (the encoder was configured in setupVideoEncoder with the same size)
            mDisplay = mProjection.createVirtualDisplay("duotone-recording", size[0], size[1],
                    dm.densityDpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, input, null, null);

            boolean game = setupGameAudio();
            boolean mic = setupMicAudio();
            mExpectedTracks = 1 + (game ? 1 : 0) + (mic ? 1 : 0);
            mBaseUs = System.nanoTime() / 1000L;
            mRunning = true;
            sRunning = true;
            sStartMs = SystemClock.elapsedRealtime();

            final Pump videoPump = new Pump(mVideoEnc, true);
            mVideoThread = new Thread(() -> {
                while (!videoPump.eos) {
                    videoPump.drain(10000);
                    if (mFinishing && System.nanoTime() > mDeadlineNs) break;
                }
            }, "duotone-rec-video");
            mVideoThread.start();
            if (game) {
                mGameThread = new Thread(() -> audioLoop(mGameRec, 2, 128000), "duotone-rec-game");
                mGameThread.start();
            }
            if (mic) {
                mMicThread = new Thread(() -> audioLoop(mMicRec, 1, 96000), "duotone-rec-mic");
                mMicThread.start();
            }
            if (!mic) toast("Recording without microphone (permission not granted)");
            return true;
        } catch (Exception e) {
            Log.e(TAG, "Could not start recording", e);
            toast("Could not start recording: " + e.getMessage());
            return false;
        }
    }

    private void startAsForeground() {
        Notification n = buildNotification();
        if (Build.VERSION.SDK_INT >= 29) {
            int types = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION;
            if (Build.VERSION.SDK_INT >= 30 && hasMic()) {
                types |= ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE;
            }
            startForeground(NOTIFICATION_ID, n, types);
        } else {
            startForeground(NOTIFICATION_ID, n);
        }
    }

    private Notification buildNotification() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(CHANNEL_ID, "Recording",
                    NotificationManager.IMPORTANCE_LOW);
            ((NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE))
                    .createNotificationChannel(ch);
        }
        Intent stop = new Intent(this, RecordingService.class).setAction(ACTION_STOP);
        PendingIntent pi = PendingIntent.getService(this, 0, stop,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        return new NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.notif_icon)
                .setContentTitle("Duotone is recording")
                .setContentText("Screen, game sound and microphone")
                .setOngoing(true)
                .addAction(0, "Stop", pi)
                .build();
    }

    private void setupOutput() throws Exception {
        String name = "Duotone_" + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
        ContentValues cv = new ContentValues();
        cv.put(MediaStore.Video.Media.DISPLAY_NAME, name + ".mp4");
        cv.put(MediaStore.Video.Media.MIME_TYPE, "video/mp4");
        cv.put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/Duotone");
        cv.put(MediaStore.Video.Media.IS_PENDING, 1);
        mOutUri = getContentResolver().insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, cv);
        if (mOutUri == null) throw new IllegalStateException("MediaStore refused the file");
        mPfd = getContentResolver().openFileDescriptor(mOutUri, "rw");
        mMuxer = new MediaMuxer(mPfd.getFileDescriptor(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
    }

    private int[] videoSize(DisplayMetrics dm) {
        float scale = Math.min(1f, 1280f / Math.max(dm.widthPixels, dm.heightPixels));
        return new int[]{((int) (dm.widthPixels * scale)) & ~1, ((int) (dm.heightPixels * scale)) & ~1};
    }

    private Surface setupVideoEncoder() throws Exception {
        DisplayMetrics dm = new DisplayMetrics();
        ((WindowManager) getSystemService(Context.WINDOW_SERVICE)).getDefaultDisplay().getRealMetrics(dm);
        int[] size = videoSize(dm);
        MediaFormat f = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, size[0], size[1]);
        f.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
        f.setInteger(MediaFormat.KEY_BIT_RATE, 8000000);
        f.setInteger(MediaFormat.KEY_FRAME_RATE, 30);
        f.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2);
        mVideoEnc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
        mVideoEnc.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
        Surface s = mVideoEnc.createInputSurface();
        mVideoEnc.start();
        return s;
    }

    private int bufferSize(int channelMask) {
        return Math.max(16384, AudioRecord.getMinBufferSize(SAMPLE_RATE, channelMask,
                AudioFormat.ENCODING_PCM_16BIT) * 2);
    }

    private boolean setupGameAudio() {
        if (!hasMic()) return false; // playback capture also needs the RECORD_AUDIO permission
        try {
            AudioPlaybackCaptureConfiguration cfg = new AudioPlaybackCaptureConfiguration.Builder(mProjection)
                    .addMatchingUsage(AudioAttributes.USAGE_GAME)
                    .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                    .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                    .addMatchingUid(android.os.Process.myUid())
                    .build();
            AudioFormat fmt = new AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                    .build();
            mGameRec = new AudioRecord.Builder()
                    .setAudioFormat(fmt)
                    .setAudioPlaybackCaptureConfig(cfg)
                    .setBufferSizeInBytes(bufferSize(AudioFormat.CHANNEL_IN_STEREO))
                    .build();
            return mGameRec.getState() == AudioRecord.STATE_INITIALIZED;
        } catch (Exception e) {
            Log.w(TAG, "No game audio", e);
            return false;
        }
    }

    private boolean setupMicAudio() {
        if (!hasMic()) return false;
        try {
            mMicRec = new AudioRecord(MediaRecorder.AudioSource.MIC, SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                    bufferSize(AudioFormat.CHANNEL_IN_MONO));
            return mMicRec.getState() == AudioRecord.STATE_INITIALIZED;
        } catch (Exception e) {
            Log.w(TAG, "No microphone", e);
            return false;
        }
    }

    /** Drains one encoder into the muxer. */
    private final class Pump {
        final MediaCodec enc;
        final boolean video;
        final MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        int track = -1;
        volatile boolean eos;

        Pump(MediaCodec enc, boolean video) {
            this.enc = enc;
            this.video = video;
        }

        void drain(long timeoutUs) {
            while (!eos) {
                int i = enc.dequeueOutputBuffer(info, timeoutUs);
                if (i == MediaCodec.INFO_TRY_AGAIN_LATER) return;
                if (i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    track = addTrack(enc.getOutputFormat());
                    continue;
                }
                if (i < 0) continue;
                ByteBuffer out = enc.getOutputBuffer(i);
                if ((info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) info.size = 0;
                if (info.size > 0 && out != null && track >= 0) {
                    out.position(info.offset);
                    out.limit(info.offset + info.size);
                    if (video) info.presentationTimeUs = Math.max(0, info.presentationTimeUs - mBaseUs);
                    writeSample(track, out, info);
                }
                if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) eos = true;
                enc.releaseOutputBuffer(i, false);
            }
        }
    }

    private int addTrack(MediaFormat format) {
        synchronized (mMuxLock) {
            int t = mMuxer.addTrack(format);
            mAddedTracks++;
            if (mAddedTracks == mExpectedTracks) {
                mMuxer.start();
                mMuxStarted = true;
                mMuxLock.notifyAll();
            }
            return t;
        }
    }

    private void writeSample(int track, ByteBuffer buf, MediaCodec.BufferInfo info) {
        synchronized (mMuxLock) {
            long end = SystemClock.elapsedRealtime() + 3000;
            while (!mMuxStarted && SystemClock.elapsedRealtime() < end) {
                try {
                    mMuxLock.wait(100);
                } catch (InterruptedException e) {
                    return;
                }
            }
            if (!mMuxStarted) return;
            try {
                mMuxer.writeSampleData(track, buf, info);
            } catch (Exception e) {
                Log.w(TAG, "Dropped a sample", e);
            }
        }
    }

    private void audioLoop(AudioRecord rec, int channels, int bitrate) {
        MediaCodec enc = null;
        try {
            MediaFormat f = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, SAMPLE_RATE, channels);
            f.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC);
            f.setInteger(MediaFormat.KEY_BIT_RATE, bitrate);
            f.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384);
            enc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC);
            enc.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            enc.start();
            Pump pump = new Pump(enc, false);
            rec.startRecording();
            byte[] buf = new byte[4096];
            long samples = 0;
            long startUs = System.nanoTime() / 1000L - mBaseUs;
            while (mRunning) {
                int n = rec.read(buf, 0, buf.length);
                if (n < 0) break;
                if (n == 0) continue;
                int idx = enc.dequeueInputBuffer(10000);
                if (idx >= 0) {
                    ByteBuffer in = enc.getInputBuffer(idx);
                    in.clear();
                    in.put(buf, 0, n);
                    long pts = startUs + samples * 1000000L / SAMPLE_RATE;
                    enc.queueInputBuffer(idx, 0, n, pts, 0);
                    samples += n / (2 * channels);
                }
                pump.drain(0);
            }
            long endPts = startUs + samples * 1000000L / SAMPLE_RATE;
            for (int tries = 0; tries < 20; tries++) {
                int idx = enc.dequeueInputBuffer(10000);
                if (idx >= 0) {
                    enc.queueInputBuffer(idx, 0, 0, endPts, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                    break;
                }
            }
            long deadline = System.nanoTime() + 3000000000L;
            while (!pump.eos && System.nanoTime() < deadline) pump.drain(10000);
        } catch (Exception e) {
            Log.e(TAG, "Audio thread failed", e);
        } finally {
            try { rec.stop(); } catch (Exception ignored) { }
            try { rec.release(); } catch (Exception ignored) { }
            if (enc != null) {
                try { enc.stop(); } catch (Exception ignored) { }
                try { enc.release(); } catch (Exception ignored) { }
            }
        }
    }

    private void stopRecording() {
        if (!sRunning) {
            stopForeground(true);
            stopSelf();
            return;
        }
        if (!mStopping.compareAndSet(false, true)) return;
        mRunning = false;
        new Thread(this::finishRecording, "duotone-rec-finish").start();
    }

    private void finishRecording() {
        mDeadlineNs = System.nanoTime() + 4000000000L;
        mFinishing = true;
        try { if (mVideoEnc != null) mVideoEnc.signalEndOfInputStream(); } catch (Exception ignored) { }
        join(mVideoThread);
        join(mGameThread);
        join(mMicThread);
        boolean wrote;
        synchronized (mMuxLock) {
            wrote = mMuxStarted;
            try { if (mMuxStarted) mMuxer.stop(); } catch (Exception e) { Log.w(TAG, "Muxer stop", e); }
            try { if (mMuxer != null) mMuxer.release(); } catch (Exception ignored) { }
            mMuxStarted = false;
        }
        releaseCapture();
        finalizeOutput(wrote);
        sRunning = false;
        final boolean saved = wrote;
        mMain.post(() -> {
            if (saved) Toast.makeText(getApplicationContext(), "Recording saved to Movies/Duotone", Toast.LENGTH_LONG).show();
            stopForeground(true);
            stopSelf();
        });
    }

    private void join(Thread t) {
        if (t == null) return;
        try { t.join(6000); } catch (InterruptedException ignored) { }
    }

    private void releaseCapture() {
        try { if (mVideoEnc != null) { mVideoEnc.stop(); mVideoEnc.release(); } } catch (Exception ignored) { }
        try { if (mDisplay != null) mDisplay.release(); } catch (Exception ignored) { }
        try { if (mProjection != null) mProjection.stop(); } catch (Exception ignored) { }
        try { if (mPfd != null) mPfd.close(); } catch (Exception ignored) { }
    }

    private void finalizeOutput(boolean wrote) {
        if (mOutUri == null) return;
        try {
            if (wrote) {
                ContentValues cv = new ContentValues();
                cv.put(MediaStore.Video.Media.IS_PENDING, 0);
                getContentResolver().update(mOutUri, cv, null, null);
            } else {
                getContentResolver().delete(mOutUri, null, null);
            }
        } catch (Exception e) {
            Log.w(TAG, "Finalize", e);
        }
    }

    private void cleanupAfterFailure() {
        releaseCapture();
        try { if (mMuxer != null) mMuxer.release(); } catch (Exception ignored) { }
        finalizeOutput(false);
        sRunning = false;
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        if (sRunning && mStopping.compareAndSet(false, true)) {
            mRunning = false;
            new Thread(this::finishRecording, "duotone-rec-finish").start();
        }
    }
}
