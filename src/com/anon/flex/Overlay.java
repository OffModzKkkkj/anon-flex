// [MAHI68] Overlay — apply a patched work.apk over an installed app without reinstalling (root bind mount).
// Changes live until reboot or overlayRestore; ART oat cache is cleared so the app reloads the new dex.
package com.anon.flex;

import android.app.Activity;
import android.content.pm.ApplicationInfo;

import org.json.JSONObject;

import java.io.File;

final class Overlay {
    private Overlay() {}

    static final String DIR = "/data/adb/anon_phone/overlay";

    private static String shq(String s) {
        return "'" + (s == null ? "" : s.replace("'", "'\\''")) + "'";
    }

    private static boolean validPkg(String p) {
        return p != null && p.length() > 0 && p.length() <= 160 && p.matches("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+");
    }

    private static String baseApk(String pkg) {
        try {
            Payload.Result r = Payload.sh("pm path " + shq(pkg) + " 2>/dev/null | head -1 | sed 's/^package://'", 10);
            String p = r.out == null ? "" : r.out.trim();
            if (p.length() > 0 && p.startsWith("/")) return p;
        } catch (Throwable ignored) {}
        return "";
    }

    static String status(Activity a, String pkg) {
        JSONObject o = new JSONObject();
        try {
            if (!validPkg(pkg)) { o.put("ok", false); o.put("error", "pacote inválido"); return o.toString(); }
            String base = baseApk(pkg);
            String cmd = "D=" + DIR + "; T=" + shq(base) + "; "
                    + "M=$(grep -F \" $T \" /proc/mounts 2>/dev/null | wc -l); "
                    + "echo BASE=$T; echo MOUNTED=$M; "
                    + "[ -f \"$D/" + pkg + ".apk\" ] && echo STAGED=1 || echo STAGED=0; "
                    + "[ -f \"$D/" + pkg + ".path\" ] && echo MARK=1 || echo MARK=0; "
                    + "echo PLATFORM=$(echo " + shq(base) + " | cut -d/ -f2)";
            Payload.Result r = Payload.sh(cmd, 15);
            String out = r.out == null ? "" : r.out;
            o.put("ok", true);
            o.put("pkg", pkg);
            o.put("base", base);
            for (String ln : out.split("\\n")) {
                int eq = ln.indexOf('=');
                if (eq > 0) o.put(ln.substring(0, eq).trim(), ln.substring(eq + 1).trim());
            }
            o.put("mounted", "1".equals(o.optString("MOUNTED", "0")));
            o.put("staged", "1".equals(o.optString("STAGED", "0")));
            return o.toString();
        } catch (Throwable t) {
            try { o.put("ok", false); o.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return o.toString();
        }
    }

    // bind mount work.apk over the installed base.apk; reversible (overlayRestore / reboot)
    static String apply(Activity a, String pkg) {
        JSONObject o = new JSONObject();
        try {
            if (!validPkg(pkg)) { o.put("ok", false); o.put("error", "pacote inválido"); return o.toString(); }
            File wk = ApkWork.workFile(a, pkg);
            if (!wk.isFile()) { o.put("ok", false); o.put("error", "abra o APK primeiro"); return o.toString(); }
            String base = baseApk(pkg);
            if (base.length() == 0) { o.put("ok", false); o.put("error", "apk instalado não encontrado"); return o.toString(); }
            String cmd = "set +e; D=" + DIR + "; mkdir -p \"$D\" || { echo ERR=mkdir; exit 0; }; "
                    + "T=" + shq(base) + "; [ -f \"$T\" ] || { echo ERR=base_ausente; exit 0; }; "
                    + "cp " + shq(wk.getAbsolutePath()) + " \"$D/" + pkg + ".apk\" || { echo ERR=cp; exit 0; }; "
                    + "chmod 644 \"$D/" + pkg + ".apk\"; "
                    + "chcon u:object_r:apk_data_file:s0 \"$D/" + pkg + ".apk\" 2>/dev/null; "
                    + "umount \"$T\" 2>/dev/null; "
                    + "if ! mount --bind \"$D/" + pkg + ".apk\" \"$T\" 2>/dev/null; then "
                    + "  if ! mount -o bind \"$D/" + pkg + ".apk\" \"$T\" 2>/dev/null; then echo ERR=mount; exit 0; fi; "
                    + "fi; "
                    + "printf '%s' \"$T\" > \"$D/" + pkg + ".path\"; "
                    + "APPDIR=$(dirname \"$T\"); rm -rf \"$APPDIR/oat\" 2>/dev/null; "
                    + "am force-stop " + pkg + " >/dev/null 2>&1; "
                    + "echo OK=1; echo BASE=$T; "
                    + "echo MOUNTED=$(grep -F \" $T \" /proc/mounts 2>/dev/null | wc -l)";
            Payload.Result r = Payload.sh(cmd, 60);
            String out = r.out == null ? "" : r.out;
            if (out.indexOf("ERR=") >= 0) {
                o.put("ok", false);
                o.put("error", "overlay falhou: " + out.replaceAll("(?s).*ERR=([^\\n]+).*", "$1"));
                o.put("log", out.trim());
                return o.toString();
            }
            if (out.indexOf("OK=1") < 0) {
                o.put("ok", false);
                o.put("error", "overlay sem resposta");
                o.put("log", (out + "\n" + (r.err == null ? "" : r.err)).trim());
                return o.toString();
            }
            o.put("ok", true);
            o.put("pkg", pkg);
            o.put("base", base);
            o.put("mounted", out.indexOf("MOUNTED=1") >= 0 || out.matches("(?s).*MOUNTED=[1-9].*"));
            o.put("hint", "sem instalar: abra o app agora. some no reboot; use restaurar para desmontar.");
            Alog.event("overlay", "apply " + pkg + " -> " + base);
            return o.toString();
        } catch (Throwable t) {
            try { o.put("ok", false); o.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return o.toString();
        }
    }

    static String restore(Activity a, String pkg) {
        JSONObject o = new JSONObject();
        try {
            if (!validPkg(pkg)) { o.put("ok", false); o.put("error", "pacote inválido"); return o.toString(); }
            String cmd = "set +e; D=" + DIR + "; "
                    + "T=$(cat \"$D/" + pkg + ".path\" 2>/dev/null); [ -n \"$T\" ] || T=" + shq(baseApk(pkg)) + "; "
                    + "[ -n \"$T\" ] && umount \"$T\" 2>/dev/null; "
                    + "rm -f \"$D/" + pkg + ".path\" \"$D/" + pkg + ".apk\"; "
                    + "if [ -n \"$T\" ]; then APPDIR=$(dirname \"$T\"); rm -rf \"$APPDIR/oat\" 2>/dev/null; fi; "
                    + "am force-stop " + pkg + " >/dev/null 2>&1; "
                    + "M=0; [ -n \"$T\" ] && M=$(grep -F \" $T \" /proc/mounts 2>/dev/null | wc -l); echo OK=1; echo MOUNTED=$M";
            Payload.Result r = Payload.sh(cmd, 30);
            String out = r.out == null ? "" : r.out;
            o.put("ok", out.indexOf("OK=1") >= 0);
            o.put("mounted", out.indexOf("MOUNTED=0") < 0);
            o.put("pkg", pkg);
            Alog.event("overlay", "restore " + pkg);
            return o.toString();
        } catch (Throwable t) {
            try { o.put("ok", false); o.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return o.toString();
        }
    }
}
