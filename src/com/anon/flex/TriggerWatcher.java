// [MAHI68] TriggerWatcher — lightweight in-process triggers for the Flex overlay.
// three-finger triple-tap · VOL+ x3 · broadcast net.anon.flex.toggle.
package com.anon.flex;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.view.KeyEvent;
import android.view.MotionEvent;

public final class TriggerWatcher {
    private TriggerWatcher() {}

    private static final String ACTION_TOGGLE = "net.anon.flex.toggle";
    private static final String ACTION_TOGGLE_ALT = "com.anon.flex.TOGGLE";

    private static boolean receiverRegistered = false;
    private static int maxPointers = 0;
    private static int tapCount = 0;
    private static long firstTapAt = 0L;
    private static long lastTapAt = 0L;
    private static int volCount = 0;
    private static long volFirstAt = 0L;
    private static long volLastAt = 0L;

    private static final BroadcastReceiver RECEIVER = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null || intent.getAction() == null) return;
            String a = intent.getAction();
            if (ACTION_TOGGLE.equals(a) || ACTION_TOGGLE_ALT.equals(a)) {
                final Activity act = FlexPanel.currentHost();
                if (act != null) toggleSoon(act);
            }
        }
    };

    public static void onResume(Activity activity) {
        if (activity == null) return;
        FlexPanel.onHostResume(activity);
        if (!receiverRegistered) {
            try {
                IntentFilter f = new IntentFilter();
                f.addAction(ACTION_TOGGLE);
                f.addAction(ACTION_TOGGLE_ALT);
                if (Build.VERSION.SDK_INT >= 33) {
                    activity.getApplicationContext().registerReceiver(RECEIVER, f, Context.RECEIVER_EXPORTED);
                } else {
                    activity.getApplicationContext().registerReceiver(RECEIVER, f);
                }
                receiverRegistered = true;
            } catch (Throwable ignored) {
                receiverRegistered = false;
            }
        }
    }

    private static void toggleSoon(final Activity act) {
        if (act == null) return;
        act.runOnUiThread(new Runnable() {
            @Override
            public void run() {
                try {
                    if (act.isFinishing() || act.isDestroyed()) return;
                    boolean open = FlexPanel.isOpenFor(act);
                    // broadcast vindo de outro processo: so abre se a activity for a visivel
                    if (!open && act.getWindow() != null
                            && act.getWindow().getDecorView() != null
                            && !act.getWindow().getDecorView().isShown()) return;
                    FlexPanel.toggle(act);
                } catch (Throwable ignored) {}
            }
        });
    }

    public static void onTouch(Activity activity, MotionEvent e) {
        if (activity == null || e == null) return;
        if (FlexPanel.isOpenFor(activity)) return;
        try {
            int action = e.getActionMasked();
            switch (action) {
                case MotionEvent.ACTION_DOWN:
                    maxPointers = 1;
                    break;
                case MotionEvent.ACTION_POINTER_DOWN:
                    if (e.getPointerCount() > maxPointers) maxPointers = e.getPointerCount();
                    break;
                case MotionEvent.ACTION_UP:
                    if (maxPointers >= 3) {
                        long now = System.currentTimeMillis();
                        if (tapCount > 0 && now - lastTapAt > 1400L) tapCount = 0;
                        if (tapCount == 0) firstTapAt = now;
                        lastTapAt = now;
                        tapCount++;
                        if (tapCount >= 3 && now - firstTapAt <= 3200L) {
                            tapCount = 0;
                            firstTapAt = 0L;
                            toggleSoon(activity);
                        }
                    }
                    maxPointers = 0;
                    break;
                case MotionEvent.ACTION_CANCEL:
                    maxPointers = 0;
                    break;
                default:
                    break;
            }
        } catch (Throwable ignored) {}
    }

    // returns true when the event is consumed (back closes the overlay)
    public static boolean onKey(Activity activity, KeyEvent e) {
        if (activity == null || e == null) return false;
        try {
            if (FlexPanel.isOpenFor(activity)) {
                if (e.getKeyCode() == KeyEvent.KEYCODE_BACK && e.getAction() == KeyEvent.ACTION_DOWN) {
                    FlexPanel.closeFor(activity);
                    return true;
                }
                return false;
            }
            if (e.getKeyCode() == KeyEvent.KEYCODE_VOLUME_UP && e.getAction() == KeyEvent.ACTION_DOWN
                    && e.getRepeatCount() == 0) {
                long now = System.currentTimeMillis();
                if (volCount > 0 && now - volLastAt > 1400L) volCount = 0;
                if (volCount == 0) volFirstAt = now;
                volLastAt = now;
                volCount++;
                if (volCount >= 3 && now - volFirstAt <= 3000L) {
                    volCount = 0;
                    volFirstAt = 0L;
                    toggleSoon(activity);
                }
            }
        } catch (Throwable ignored) {}
        return false;
    }
}
