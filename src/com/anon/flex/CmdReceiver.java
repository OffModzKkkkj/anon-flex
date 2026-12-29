// [MAHI68] CmdReceiver — canal de broadcast do Flex para disparar trabalhos root conhecidos.
// ação com.anon.flex.TOMATO_DL: enfileira tomato-dl no rootd (baixa o episódio atual do Tomato).
package com.anon.flex;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

import java.io.File;
import java.io.FileOutputStream;

public class CmdReceiver extends BroadcastReceiver {
    public static final String ACTION_TOMATO_DL = "com.anon.flex.TOMATO_DL";
    private static final String CMD_TOMATO_DL =
            "nohup /data/adb/anon_phone/tools/bin/tomato-dl </dev/null >/data/local/tmp/tomato-dl.out 2>&1 & echo queued";
    private static final String TAG = "AnonFlex/Cmd";

    @Override
    public void onReceive(final Context context, Intent intent) {
        if (context == null || intent == null) return;
        if (!ACTION_TOMATO_DL.equals(intent.getAction())) return;
        final Context ctx = context.getApplicationContext();
        final PendingResult pending = goAsync();
        Thread t = new Thread(new Runnable() {
            @Override public void run() {
                boolean ok = false;
                String detail = "";
                try {
                    RootLink.init(ctx);
                    ok = RootLink.enqueue(CMD_TOMATO_DL);
                    if (!ok) {
                        RootLink.tryStart();
                        ok = RootLink.enqueue(CMD_TOMATO_DL);
                    }
                    if (!ok) {
                        Payload.Result r = Payload.sh(CMD_TOMATO_DL, 10);
                        detail = " sh=" + r.code;
                        ok = r.out != null && r.out.indexOf("queued") >= 0;
                    }
                } catch (Throwable e) {
                    detail = " erro=" + e;
                } finally {
                    log(ctx, "TOMATO_DL ok=" + ok + detail);
                    try { pending.finish(); } catch (Throwable ignored) {}
                }
            }
        }, "anon-cmd");
        t.start();
    }

    private static void log(Context ctx, String s) {
        try {
            File f = new File(ctx.getFilesDir(), "cmd.log");
            FileOutputStream o = new FileOutputStream(f, true);
            try {
                o.write((System.currentTimeMillis() + " " + s + "\n").getBytes("UTF-8"));
                o.flush();
            } finally {
                o.close();
            }
            if (f.length() > 32768) f.delete();
        } catch (Throwable ignored) {}
    }
}
