package net.kdt.pojavlaunch.recording;

import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.text.format.DateFormat;
import android.text.format.Formatter;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.fragment.app.Fragment;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import net.kdt.pojavlaunch.R;

import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** Lists the recordings made by Duotone (Movies/Duotone) and lets you play, share or delete them. */
public class RecordingsFragment extends Fragment {
    public static final String TAG = "RECORDINGS_FRAGMENT";

    private static final class Item {
        long id;
        String name;
        long dateMs;
        long size;
        long durationMs;
        Uri uri;
    }

    private final List<Item> mItems = new ArrayList<>();
    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private Adapter mAdapter;
    private TextView mStatus;
    private TextView mEmpty;
    private Button mToggle;
    private boolean mWasRunning;

    private final Runnable mTick = new Runnable() {
        @Override
        public void run() {
            updateStatus();
            mHandler.postDelayed(this, 1000);
        }
    };

    public RecordingsFragment() {
        super(R.layout.fragment_recordings);
    }

    @Override
    public void onViewCreated(@NonNull View view, Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        mStatus = view.findViewById(R.id.rec_status);
        mEmpty = view.findViewById(R.id.rec_empty);
        mToggle = view.findViewById(R.id.rec_toggle);
        RecyclerView list = view.findViewById(R.id.rec_list);
        list.setLayoutManager(new LinearLayoutManager(requireContext()));
        mAdapter = new Adapter();
        list.setAdapter(mAdapter);
        mToggle.setOnClickListener(v ->
                startActivity(new Intent(requireContext(), RecordingToggleActivity.class)));
    }

    @Override
    public void onResume() {
        super.onResume();
        mWasRunning = RecordingService.isRunning();
        load();
        mHandler.post(mTick);
    }

    @Override
    public void onPause() {
        super.onPause();
        mHandler.removeCallbacks(mTick);
    }

    private void updateStatus() {
        boolean running = RecordingService.isRunning();
        if (running) {
            long s = (SystemClock.elapsedRealtime() - RecordingService.startedAtMs()) / 1000;
            mStatus.setText(String.format(Locale.US, "Recording  %02d:%02d", s / 60, s % 60));
            mToggle.setText("Stop recording");
        } else {
            mStatus.setText("Not recording");
            mToggle.setText("Start recording");
        }
        if (mWasRunning && !running) load();
        mWasRunning = running;
    }

    private void load() {
        mItems.clear();
        if (Build.VERSION.SDK_INT >= 29) {
            String[] proj = {MediaStore.Video.Media._ID, MediaStore.Video.Media.DISPLAY_NAME,
                    MediaStore.Video.Media.DATE_ADDED, MediaStore.Video.Media.SIZE,
                    MediaStore.Video.Media.DURATION};
            ContentResolver cr = requireContext().getContentResolver();
            try (Cursor c = cr.query(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, proj,
                    MediaStore.Video.Media.RELATIVE_PATH + " LIKE ?", new String[]{"Movies/Duotone%"},
                    MediaStore.Video.Media.DATE_ADDED + " DESC")) {
                while (c != null && c.moveToNext()) {
                    Item it = new Item();
                    it.id = c.getLong(0);
                    it.name = c.getString(1);
                    it.dateMs = c.getLong(2) * 1000L;
                    it.size = c.getLong(3);
                    it.durationMs = c.getLong(4);
                    it.uri = ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, it.id);
                    mItems.add(it);
                }
            } catch (Exception e) {
                Toast.makeText(requireContext(), "Could not read recordings", Toast.LENGTH_SHORT).show();
            }
            mEmpty.setText("No recordings yet. Tap Start recording.");
        } else {
            mEmpty.setText("Recording needs Android 10 or newer.");
        }
        mEmpty.setVisibility(mItems.isEmpty() ? View.VISIBLE : View.GONE);
        if (mAdapter != null) mAdapter.notifyDataSetChanged();
    }

    private void play(Item it) {
        Intent i = new Intent(Intent.ACTION_VIEW).setDataAndType(it.uri, "video/mp4")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivity(i);
        } catch (Exception e) {
            Toast.makeText(requireContext(), "No video player found", Toast.LENGTH_SHORT).show();
        }
    }

    private void share(Item it) {
        Intent i = new Intent(Intent.ACTION_SEND).setType("video/mp4")
                .putExtra(Intent.EXTRA_STREAM, it.uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivity(Intent.createChooser(i, "Share recording"));
    }

    private void confirmDelete(final Item it) {
        new AlertDialog.Builder(requireContext())
                .setTitle("Delete recording?")
                .setMessage(it.name)
                .setPositiveButton("Delete", (d, w) -> {
                    try {
                        requireContext().getContentResolver().delete(it.uri, null, null);
                    } catch (Exception e) {
                        Toast.makeText(requireContext(), "Could not delete", Toast.LENGTH_SHORT).show();
                    }
                    load();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private final class Adapter extends RecyclerView.Adapter<Adapter.Holder> {
        @NonNull
        @Override
        public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            return new Holder(LayoutInflater.from(parent.getContext())
                    .inflate(R.layout.item_recording, parent, false));
        }

        @Override
        public void onBindViewHolder(@NonNull Holder h, int position) {
            final Item it = mItems.get(position);
            h.name.setText(it.name);
            long s = it.durationMs / 1000;
            h.meta.setText(DateFormat.format("d MMM yyyy, HH:mm", new Date(it.dateMs)) + "  |  "
                    + String.format(Locale.US, "%d:%02d", s / 60, s % 60) + "  |  "
                    + Formatter.formatShortFileSize(requireContext(), it.size));
            h.play.setOnClickListener(v -> play(it));
            h.share.setOnClickListener(v -> share(it));
            h.delete.setOnClickListener(v -> confirmDelete(it));
        }

        @Override
        public int getItemCount() { return mItems.size(); }

        final class Holder extends RecyclerView.ViewHolder {
            final TextView name;
            final TextView meta;
            final Button play;
            final Button share;
            final Button delete;

            Holder(View v) {
                super(v);
                name = v.findViewById(R.id.item_rec_name);
                meta = v.findViewById(R.id.item_rec_meta);
                play = v.findViewById(R.id.item_rec_play);
                share = v.findViewById(R.id.item_rec_share);
                delete = v.findViewById(R.id.item_rec_delete);
            }
        }
    }
}
