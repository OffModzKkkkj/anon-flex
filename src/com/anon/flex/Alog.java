// [MAHI68] Alog — log wrapper (XposedBridge when available, logcat otherwise) + in-memory ring for the debug tab.
package com.anon.flex;

import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Date;
import java.util.Locale;

final class Alog {
    private static final int CAP = 400;
    private static final String FILE = "/data/user/0/com.anon.flex/files/flex-debug.log";
    private static final long MAX_FILE = 1024 * 1024;
    private static final ArrayDeque<String> RING = new ArrayDeque<String>();
    private static volatile int sErrors = 0;

    private Alog() {}

    private static String stamp() {
        try {
            return new SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(new Date());
        } catch (Throwable t) {
            return String.valueOf(System.currentTimeMillis());
        }
    }

    private static synchronized void add(String lvl, String msg) {
        try {
            String line = stamp() + " " + lvl + " " + (msg == null ? "" : msg);
            RING.addLast(line);
            while (RING.size() > CAP) RING.removeFirst();
            if ("E".equals(lvl)) sErrors++;
            appendFile(line);
        } catch (Throwable ignored) {}
    }

    // persisted debug log for later review (root shell can read the app's own files dir)
    private static void appendFile(String line) {
        try {
            File f = new File(FILE);
            if (f.exists() && f.length() > MAX_FILE) {
                File old = new File(FILE + ".1");
                if (old.exists()) old.delete();
                f.renameTo(old);
            }
            File parent = f.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            String full = new SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US).format(new Date()) + " " + line + "\n";
            FileOutputStream fos = new FileOutputStream(f, true);
            try {
                fos.write(full.getBytes("UTF-8"));
                fos.flush();
            } finally {
                fos.close();
            }
        } catch (Throwable ignored) {}
    }

    static String filePath() { return FILE; }

    static void log(String msg) {
        try { Log.i("AnonFlex", msg); } catch (Throwable ignored) {}
        add("I", msg);
    }

    static void warn(String msg) {
        try { Log.w("AnonFlex", msg); } catch (Throwable ignored) {}
        add("W", msg);
    }

    static void err(String msg, Throwable t) {
        try { Log.e("AnonFlex", msg, t); } catch (Throwable ignored) {}
        add("E", msg + (t == null ? "" : " · " + t.getClass().getSimpleName() + ": " + t.getMessage()));
    }

    static void event(String tag, String msg) {
        log("[" + tag + "] " + msg);
    }

    static synchronized String tail(int n) {
        if (n <= 0 || n > CAP) n = CAP;
        StringBuilder sb = new StringBuilder();
        int skip = Math.max(0, RING.size() - n);
        int i = 0;
        for (String s : RING) {
            if (i++ < skip) continue;
            if (sb.length() > 0) sb.append('\n');
            sb.append(s);
        }
        return sb.toString();
    }

    static synchronized void clear() {
        RING.clear();
        sErrors = 0;
    }

    static int errorCount() {
        return sErrors;
    }
}
