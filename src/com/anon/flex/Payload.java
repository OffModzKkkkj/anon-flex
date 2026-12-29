// [MAHI68] Payload — self-contained anon-ksu runtime extracted from the Flex APK.
package com.anon.flex;

import android.content.Context;
import android.content.pm.PackageInfo;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.util.concurrent.TimeUnit;

public final class Payload {
    public static final String DIR = "/data/adb/anon_phone";
    public static final String MOD = "/data/adb/modules/anon_phone";
    private static final String STAMP = DIR + "/.apk_payload";
    private static final String MOD_ZIPS = "/sdcard/Download/MTK/anon_phone-module.zip /sdcard/anon_phone-module.zip /sdcard/Download/anon_phone-module.zip";
    private static final String SERVICE_HOOK = "/data/adb/service.d/anon_phone.sh";
    private static volatile int sReady = -1;
    private static volatile int sExtracting = -1;

    private Payload() {}

    public static int versionCode(Context ctx) {
        try {
            PackageInfo pi = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
            return pi.versionCode;
        } catch (Throwable t) {
            return 0;
        }
    }

    private static String q(String s) {
        return "'" + s.replace("'", "'\\''") + "'";
    }

    public static final class Result {
        public final int code;
        public final String out;
        public final String err;

        Result(int c, String o, String e) {
            code = c;
            out = o == null ? "" : o;
            err = e == null ? "" : e;
        }
    }

    // run a command through KernelSU su as root (bounded time, split stdout/stderr)
    public static Result sh(String cmd, int timeoutSec) {
        // preferred path: root daemon started at boot (no KernelSU su grant needed)
        if (RootLink.alive()) {
            try {
                Result rr = RootLink.exec(cmd, timeoutSec);
                if (rr != null) return rr;
            } catch (Throwable ignored) {}
        }
        Process p = null;
        try {
            p = new ProcessBuilder("su", "-c", cmd).start();
            final InputStream is = p.getInputStream();
            final InputStream es = p.getErrorStream();
            final ByteArrayOutputStream ob = new ByteArrayOutputStream();
            final ByteArrayOutputStream eb = new ByteArrayOutputStream();
            Thread to = new Thread(new Runnable() {
                public void run() {
                    try {
                        byte[] b = new byte[8192];
                        int n;
                        while ((n = is.read(b)) > 0) {
                            if (ob.size() < 4 * 1024 * 1024) ob.write(b, 0, n);
                        }
                    } catch (Throwable ignored) {}
                }
            }, "anon-sh-out");
            Thread te = new Thread(new Runnable() {
                public void run() {
                    try {
                        byte[] b = new byte[4096];
                        int n;
                        while ((n = es.read(b)) > 0) {
                            if (eb.size() < 262144) eb.write(b, 0, n);
                        }
                    } catch (Throwable ignored) {}
                }
            }, "anon-sh-err");
            to.start();
            te.start();
            boolean done = p.waitFor(Math.max(1, timeoutSec), TimeUnit.SECONDS);
            if (!done) try { p.destroyForcibly(); } catch (Throwable ignored) {}
            try { to.join(1500); } catch (Throwable ignored) {}
            try { te.join(600); } catch (Throwable ignored) {}
            String out = new String(ob.toByteArray(), "UTF-8");
            String err = new String(eb.toByteArray(), "UTF-8");
            int code = done ? p.exitValue() : 124;
            return new Result(code, out, err);
        } catch (Throwable e) {
            return new Result(-1, "", String.valueOf(e));
        } finally {
            if (p != null) try { p.destroy(); } catch (Throwable ignored) {}
        }
    }

    // link: o módulo KSU anon_phone é a única cópia do runtime (tools/anon/ios/webroot/zygisk).
    // /data/adb/anon_phone fica só com dados (patches, kb, cfg) + symlinks pro módulo.
    private static boolean moduleLink(int v) {
        String cmd =
            "M=" + q(MOD) + "; D=" + q(DIR) + "; " +
            "[ -f \"$M/tools/ai.sh\" ] || { echo NO_MODULE; exit 0; }; " +
            "mkdir -p \"$D\"; " +
            "for d in tools anon ios webroot zygisk; do " +
            "  [ -d \"$M/$d\" ] || continue; " +
            "  if [ ! -L \"$D/$d\" ] || [ \"$(readlink \"$D/$d\" 2>/dev/null)\" != \"$M/$d\" ]; then " +
            "    rm -rf \"$D/$d\"; ln -s \"$M/$d\" \"$D/$d\"; " +
            "  fi; " +
            "done; " +
            "for f in module.prop post-fs-data.sh service.sh action.sh; do " +
            "  [ -f \"$M/$f\" ] && cp -f \"$M/$f\" \"$D/$f\"; " +
            "done; " +
            "[ -f \"$D/knative.cfg\" ] || : > \"$D/knative.cfg\"; chmod 600 \"$D/knative.cfg\" 2>/dev/null; " +
            "printf '%s\\n' " + q(String.valueOf(v)) + " > \"$D/.apk_payload\"; " +
            "echo LINKED;";
        Result r = sh(cmd, 40);
        return r.out != null && r.out.indexOf("LINKED") >= 0;
    }

    private static boolean installModuleZip() {
        String cmd =
            "for z in " + MOD_ZIPS + "; do " +
            "  [ -f \"$z\" ] || continue; " +
            "  if [ -x /data/adb/ksu/bin/ksud ]; then /data/adb/ksu/bin/ksud module install \"$z\" 2>&1; " +
            "  elif command -v magisk >/dev/null 2>&1; then magisk --install-module \"$z\" 2>&1; fi; " +
            "  echo ZIP_INSTALLED; exit 0; " +
            "done; echo NO_ZIP;";
        Result r = sh(cmd, 60);
        return r.out != null && r.out.indexOf("ZIP_INSTALLED") >= 0;
    }

    public static synchronized boolean ensure(Context ctx) {
        if (ctx == null) return false;
        RootLink.init(ctx);
        RootLink.tryStart();
        int v = versionCode(ctx);
        if (sReady == v) return true;
        if (sExtracting == v) return false;
        if (moduleLink(v)) {
            sReady = v;
            sh("sh " + q(DIR + "/tools/agents.sh") + " init >/dev/null 2>&1", 15);
            sh("sh " + q(DIR + "/tools/bridge.sh") + " sync >/dev/null 2>&1", 12);
            return true;
        }
        if (sExtracting == -2) return false;
        sExtracting = -2;
        boolean ok = false;
        try {
            if (installModuleZip()) {
                // ksud stages em modules_update; vale no próximo boot
                ok = moduleLink(v);
            }
        } catch (Throwable ignored) {
        } finally {
            sExtracting = -1;
            if (!ok) sExtracting = -2; // não repete nas próximas chamadas neste processo
        }
        if (ok) sReady = v;
        return ok;
    }

    private static void deleteRec(File f) {
        try {
            if (f == null || !f.exists()) return;
            if (f.isDirectory()) {
                File[] cs = f.listFiles();
                if (cs != null) for (File c : cs) deleteRec(c);
            }
            f.delete();
        } catch (Throwable ignored) {}
    }

    private static String hookScript() {
        return "#!/system/bin/sh\n"
             + "# [MAHI68] anon-phone runtime launcher (installed by com.anon.flex APK)\n"
             + "D=/data/adb/anon_phone\n"
             + "[ -f \"$D/tools/rootd.sh\" ] && sh \"$D/tools/rootd.sh\" serve >/dev/null 2>&1\n"
             + "[ -f \"$D/tools/bootsvc.sh\" ] && nohup sh \"$D/tools/bootsvc.sh\" \"$D\" >/dev/null 2>&1 < /dev/null &\n"
             + "[ -f \"$D/tools/termux.sh\" ] && sh \"$D/tools/termux.sh\" install >/dev/null 2>&1 &\n"
             + "[ -f \"$D/tools/agents.sh\" ] && sh \"$D/tools/agents.sh\" init >/dev/null 2>&1 &\n"
             + "exit 0\n";
    }

    public static void hookServiceD() {
        try {
            String cmd =
                "mkdir -p /data/adb/service.d; H=" + q(SERVICE_HOOK) + "; " +
                "if [ ! -x \"$H\" ] || ! grep -q 'D=/data/adb/anon_phone' \"$H\" 2>/dev/null; then " +
                "cat > \"$H\" <<'EOS'\n" + hookScript() + "EOS\n" +
                "chmod 755 \"$H\"; fi; echo HDONE;";
            sh(cmd, 10);
        } catch (Throwable ignored) {}
    }

    public static boolean launchBootsvc() {
        Result r = sh("sh " + q(DIR + "/tools/bootsvc.sh") + " " + q(DIR) + " >/dev/null 2>&1 & echo STARTED", 10);
        return r.out != null && r.out.indexOf("STARTED") >= 0;
    }
}
