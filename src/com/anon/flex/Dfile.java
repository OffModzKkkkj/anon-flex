// [MAHI68] Dfile — root-backed read/write for JSON import/export and debug dumps.
package com.anon.flex;

import android.util.Base64;

import java.io.ByteArrayOutputStream;

final class Dfile {
    static final String EXPORT_DIR = "/sdcard/Download/anon-flex";
    static final String DEF_FUNCS = EXPORT_DIR + "/functions.json";
    static final String DEF_MODS = EXPORT_DIR + "/mods.json";

    private Dfile() {}

    static String shq(String s) {
        return "'" + (s == null ? "" : s.replace("'", "'\\''")) + "'";
    }

    // allow only paths we own or world dirs; no traversal
    static String clean(String path, String def) {
        String p = path == null ? "" : path.trim();
        if (p.length() == 0) p = def;
        if (p == null) return null;
        if (p.contains("..") || p.length() > 300) return null;
        if (!(p.startsWith("/sdcard/") || p.startsWith("/data/local/tmp/")
                || p.startsWith("/data/adb/anon_phone/")
                || p.startsWith("/data/user/0/com.anon.flex/")
                || p.startsWith("/data/data/com.anon.flex/"))) return null;
        return p;
    }

    static String read(String path, int max) {
        try {
            Payload.Result r = Payload.sh("cat " + shq(path) + " 2>/dev/null", 15);
            if (r.code != 0 || r.out == null) return null;
            String out = r.out;
            if (max > 0 && out.length() > max) out = out.substring(0, max);
            return out;
        } catch (Throwable t) {
            return null;
        }
    }

    static String readBase64(String path, int max) {
        try {
            Payload.Result r = Payload.sh("base64 " + shq(path) + " 2>/dev/null", 15);
            if (r.code != 0 || r.out == null || r.out.trim().length() == 0) return null;
            byte[] raw = Base64.decode(r.out.replaceAll("\\s+", ""), Base64.DEFAULT);
            if (raw == null) return null;
            String out = new String(raw, "UTF-8");
            if (max > 0 && out.length() > max) out = out.substring(0, max);
            return out;
        } catch (Throwable t) {
            return null;
        }
    }

    static boolean write(String path, String text) {
        try {
            String b64 = Base64.encodeToString((text == null ? "" : text).getBytes("UTF-8"), Base64.NO_WRAP);
            int slash = path.lastIndexOf('/');
            String dir = slash > 0 ? path.substring(0, slash) : "/sdcard";
            String cmd = "mkdir -p " + shq(dir) + " && printf '%s' " + shq(b64)
                    + " | base64 -d > " + shq(path + ".tmp")
                    + " && chmod 644 " + shq(path + ".tmp")
                    + " && mv " + shq(path + ".tmp") + " " + shq(path)
                    + " && echo OK";
            Payload.Result r = Payload.sh(cmd, 20);
            return r.code == 0 && r.out != null && r.out.indexOf("OK") >= 0;
        } catch (Throwable t) {
            return false;
        }
    }

    static String baseName(String path) {
        int i = path == null ? -1 : path.lastIndexOf('/');
        return i >= 0 ? path.substring(i + 1) : String.valueOf(path);
    }
}
