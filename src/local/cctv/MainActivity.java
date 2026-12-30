package local.cctv;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.PowerManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

public class MainActivity extends Activity {
    private final Handler ui = new Handler();
    private TextView status;
    private Button battery;
    private final Runnable refresh = new Runnable() {
        @Override public void run() {
            status.setText(RecorderService.status + "\n\n" + Uploader.status);
            ui.postDelayed(this, 1000);
        }
    };

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        LinearLayout page = Ui.page(this);
        page.addView(Ui.button(this, "Start recording", v -> startRecording()));
        page.addView(Ui.button(this, "Stop recording", v -> {
            Settings.setRecording(this, false);
            RecorderService.start(this);
        }));
        page.addView(Ui.button(this, "Watch recordings", v -> startActivity(new Intent(this, ClipListActivity.class))));
        page.addView(Ui.button(this, "Settings", v -> startActivity(new Intent(this, SettingsActivity.class))));
        battery = Ui.button(this, "Allow running in the background", v -> startActivity(new Intent(
                android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + getPackageName()))));
        page.addView(battery);
        status = Ui.text(this, "", 18);
        page.addView(status);
        if (Settings.recording(this)) startRecording(); else if (Settings.usedBefore(this)) RecorderService.start(this);
    }

    private boolean allowed(String permission) {
        return checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
    }

    private boolean canRecord() {
        return allowed(Manifest.permission.CAMERA) && allowed(Manifest.permission.WRITE_EXTERNAL_STORAGE);
    }

    private void startRecording() {
        if (!canRecord() || (Settings.SOUND.on(this) && !allowed(Manifest.permission.RECORD_AUDIO))) {
            requestPermissions(new String[]{Manifest.permission.CAMERA, Manifest.permission.WRITE_EXTERNAL_STORAGE,
                    Manifest.permission.RECORD_AUDIO}, 1);
            return;
        }
        begin();
    }

    private void begin() {
        Settings.setRecording(this, true);
        RecorderService.start(this);
    }

    /** Without the microphone it still records, only without sound. */
    @Override public void onRequestPermissionsResult(int code, String[] p, int[] r) { if (canRecord()) begin(); }

    @Override protected void onResume() {
        super.onResume();
        battery.setVisibility(getSystemService(PowerManager.class).isIgnoringBatteryOptimizations(getPackageName())
                ? Button.GONE : Button.VISIBLE);
        ui.post(refresh);
    }

    @Override protected void onPause() { ui.removeCallbacks(refresh); super.onPause(); }
}
