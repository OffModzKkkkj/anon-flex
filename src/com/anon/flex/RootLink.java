// [MAHI68] RootLink — app-side client for tools/rootd.sh (root exec without KernelSU su).
package com.anon.flex;

import android.content.Context;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.concurrent.atomic.AtomicLong;

public final class RootLink {
    private static final long ALIVE_MS = 6000L;
    private static final int MAX_OUT = 4 * 1024 * 1024;
    private static final int MAX_ERR = 262144;
    private static final AtomicLong SEQ = new AtomicLong();
    private static volatile Context sCtx;
    private static volatile boolean sStartTried;

    private RootLink() {}

    public static void init(Context c) {
        if (c != null) sCtx = c.getApplicationContext();
    }

    private static File base() {
        Context c = sCtx;
        if (c == null) return null;
        File b = new File(c.getFilesDir(), "rootcmd");
        if (!b.isDirectory()) b.mkdirs();
        return b;
    }

    private static long ownerUid() {
        Context c = sCtx;
        if (c == null) return 0L;
        try {
            return c.getApplicationInfo().uid;
        } catch (Throwable t) {
            return 0L;
        }
    }

    public static boolean alive() {
        try {
            File b = base();
            if (b == null || !b.isDirectory()) return false;
            File a = new File(b, ".alive");
            if (!a.isFile()) return false;
            long age = System.currentTimeMillis() - a.lastModified();
            return age >= 0 && age < ALIVE_MS;
        } catch (Throwable t) {
            return false;
        }
    }

    private static String readText(File f, int max) {
        if (f == null || !f.isFile()) return "";
        FileInputStream in = null;
        try {
            in = new FileInputStream(f);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) {
                int room = max - out.size();
                if (room <= 0) break;
                out.write(buf, 0, Math.min(n, room));
            }
            return new String(out.toByteArray(), "UTF-8");
        } catch (Throwable t) {
            return "";
        } finally {
            if (in != null) try { in.close(); } catch (Throwable ignored) {}
        }
    }

    private static void rm(File f) {
        try { if (f != null) f.delete(); } catch (Throwable ignored) {}
    }

    // best-effort: ask su to start rootd. Works when a manager grant exists;
    // otherwise the boot hook (service.d + bootsvc) is what starts the daemon.
    public static synchronized void tryStart() {
        if (alive() || sStartTried) return;
        sStartTried = true;
        Process p = null;
        try {
            String cmd = "for d in /data/adb/anon_phone /data/adb/modules/anon_phone /data/adb/modules_update/anon_phone; do "
                    + "[ -f $d/tools/rootd.sh ] && sh $d/tools/rootd.sh serve && break; done";
            p = new ProcessBuilder("su", "-c", cmd).redirectErrorStream(true).start();
            p.waitFor();
        } catch (Throwable ignored) {
        } finally {
            if (p != null) try { p.destroy(); } catch (Throwable ignored) {}
        }
    }

    // enfileira sem esperar a resposta (fire-and-forget); o rootd executa em background
    public static boolean enqueue(String cmd) {
        File b = base();
        if (b == null || cmd == null || cmd.length() == 0 || !alive()) return false;
        String id = System.currentTimeMillis() + "-" + android.os.Process.myPid() + "-" + SEQ.incrementAndGet();
        File tmp = new File(b, "new." + id);
        File req = new File(b, "req." + id);
        try {
            FileOutputStream fos = new FileOutputStream(tmp);
            try {
                fos.write(cmd.getBytes("UTF-8"));
                fos.flush();
            } finally {
                fos.close();
            }
            if (!tmp.renameTo(req)) {
                FileOutputStream f2 = new FileOutputStream(req);
                try {
                    f2.write(cmd.getBytes("UTF-8"));
                } finally {
                    f2.close();
                }
                rm(tmp);
            }
            return true;
        } catch (Throwable t) {
            rm(tmp);
            rm(req);
            return false;
        }
    }

    // Returns null when the daemon is not alive (caller falls back to su).
    public static Payload.Result exec(String cmd, int timeoutSec) {
        File b = base();
        if (b == null || cmd == null || cmd.length() == 0) return null;
        if (!alive()) return null;

        String id = System.currentTimeMillis() + "-" + android.os.Process.myPid() + "-" + SEQ.incrementAndGet();
        File tmp = new File(b, "new." + id);
        File req = new File(b, "req." + id);
        try {
            FileOutputStream fos = new FileOutputStream(tmp);
            try {
                fos.write(cmd.getBytes("UTF-8"));
                fos.flush();
            } finally {
                fos.close();
            }
            if (!tmp.renameTo(req)) {
                FileOutputStream f2 = new FileOutputStream(req);
                try {
                    f2.write(cmd.getBytes("UTF-8"));
                } finally {
                    f2.close();
                }
                rm(tmp);
            }
        } catch (Throwable t) {
            rm(tmp);
            rm(req);
            return null;
        }

        long deadline = System.currentTimeMillis() + Math.max(1, timeoutSec) * 1000L;
        File rcF = new File(b, "rc." + id);
        File outF = new File(b, "out." + id);
        File errF = new File(b, "err." + id);
        while (System.currentTimeMillis() < deadline) {
            if (rcF.isFile()) {
                String rcs = readText(rcF, 32).trim();
                if (rcs.length() > 0) {
                    int rc;
                    try {
                        rc = Integer.parseInt(rcs);
                    } catch (Throwable t) {
                        rc = -1;
                    }
                    String out = readText(outF, MAX_OUT);
                    String err = readText(errF, MAX_ERR);
                    rm(rcF); rm(outF); rm(errF);
                    return new Payload.Result(rc, out, err);
                }
            }
            if (!alive()) {
                // daemon died mid-request; clean up and let caller fall back
                rm(req); rm(rcF); rm(outF); rm(errF);
                return null;
            }
            try { Thread.sleep(60L); } catch (Throwable ignored) {}
        }
        try { new FileOutputStream(new File(b, "cancelled." + id)).close(); } catch (Throwable ignored) {}
        rm(req);
        return new Payload.Result(124, "", "rootd: timeout after " + timeoutSec + "s");
    }
}
