// [MAHI68] BootReceiver — starts the APK-bundled runtime (AI daemon + agent supervisor) at boot.
package com.anon.flex;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (context == null || intent == null) return;
        final String action = intent.getAction();
        if (!Intent.ACTION_BOOT_COMPLETED.equals(action)
                && !Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) return;
        final Context ctx = context.getApplicationContext();
        final PendingResult pr = goAsync();
        new Thread(new Runnable() {
            public void run() {
                try {
                    boolean ok = false;
                    for (int i = 0; i < 3 && !ok; i++) {
                        ok = Payload.ensure(ctx);
                        if (!ok) try { Thread.sleep(1200); } catch (Throwable ignored) {}
                    }
                    if (Intent.ACTION_BOOT_COMPLETED.equals(action) && ok) Payload.launchBootsvc();
                } finally {
                    try { pr.finish(); } catch (Throwable ignored) {}
                }
            }
        }, "anon-boot").start();
    }
}
