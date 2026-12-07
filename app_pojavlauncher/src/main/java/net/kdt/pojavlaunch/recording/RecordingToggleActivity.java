package net.kdt.pojavlaunch.recording;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Bundle;
import android.widget.Toast;

import androidx.core.content.ContextCompat;

/**
 * Invisible activity: starts a recording (asking for the microphone and screen capture
 * permissions first) or stops the running one. Can be opened from the launcher or from the game.
 */
public class RecordingToggleActivity extends Activity {
    private static final int REQ_MIC = 1;
    private static final int REQ_PROJECTION = 2;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (RecordingService.isRunning()) {
            startService(new Intent(this, RecordingService.class).setAction(RecordingService.ACTION_STOP));
            finish();
            return;
        }
        if (Build.VERSION.SDK_INT < 29) {
            Toast.makeText(this, "Recording needs Android 10 or newer", Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_MIC);
        } else {
            askProjection();
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        // The microphone is optional: without it only the screen is recorded.
        askProjection();
    }

    private void askProjection() {
        MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
        startActivityForResult(mpm.createScreenCaptureIntent(), REQ_PROJECTION);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_PROJECTION && resultCode == RESULT_OK && data != null) {
            Intent start = new Intent(this, RecordingService.class)
                    .setAction(RecordingService.ACTION_START)
                    .putExtra(RecordingService.EXTRA_RESULT_CODE, resultCode)
                    .putExtra(RecordingService.EXTRA_DATA, data);
            ContextCompat.startForegroundService(this, start);
        }
        finish();
    }
}
