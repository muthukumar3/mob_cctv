package local.cctv;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

public class BootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context c, Intent i) {
        if (!Settings.usedBefore(c)) return;
        if (Intent.ACTION_BOOT_COMPLETED.equals(i.getAction()) && Settings.RESUME.on(c)) Settings.setRecording(c, true);
        RecorderService.start(c); // records only if turned on, but always uploads waiting clips
    }
}
