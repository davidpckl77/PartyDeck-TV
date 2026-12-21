package app.partydeck;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Re-register a previously enabled LAN player. Never starts an Activity or a queue. */
public final class SpinBoot extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        if (Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction()) ||
                Intent.ACTION_MY_PACKAGE_REPLACED.equals(intent.getAction())) {
            SpinSettings.connect(context);
        }
    }
}
