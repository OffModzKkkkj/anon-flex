// [MAHI68] Optim — perfis de otimizacao do aparelho (turbo/equilibrado/eco) + limpeza de cache/RAM.
package com.anon.flex;

import android.app.Activity;
import android.app.ActivityManager;
import android.content.Context;
import android.os.SystemClock;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.LinkedHashMap;
import java.util.Map;

final class Optim {
    private Optim() {}

    static final String BAK = "/data/adb/anon_phone/optim_bak.json";
    static final String CUR = "/data/adb/anon_phone/optim.json";

    private static final String[] KEYS = {
            "global|cached_apps_freezer", "global|hwui_enable_trilinear_filtering",
            "system|high_performance_mode_on", "system|window_animation_scale",
            "system|transition_animation_scale", "system|animator_duration_scale",
            "system|peak_refresh_rate", "system|min_refresh_rate", "system|user_refresh_rate"
    };

    private static String shq(String s) {
        return "'" + (s == null ? "" : s.replace("'", "'\\''")) + "'";
    }

    private static Map<String, String> profile(String mode) {
        Map<String, String> m = new LinkedHashMap<String, String>();
        if ("turbo".equals(mode)) {
            m.put("global|cached_apps_freezer", "enabled");
            m.put("global|hwui_enable_trilinear_filtering", "0");
            m.put("system|high_performance_mode_on", "1");
            m.put("system|window_animation_scale", "0.0");
            m.put("system|transition_animation_scale", "0.0");
            m.put("system|animator_duration_scale", "0.0");
            m.put("system|peak_refresh_rate", "90.0");
            m.put("system|min_refresh_rate", "60.0");
            m.put("system|user_refresh_rate", "90");
        } else if ("eco".equals(mode)) {
            m.put("global|cached_apps_freezer", "enabled");
            m.put("global|hwui_enable_trilinear_filtering", "0");
            m.put("system|high_performance_mode_on", "0");
            m.put("system|window_animation_scale", "1.0");
            m.put("system|transition_animation_scale", "1.0");
            m.put("system|animator_duration_scale", "1.0");
            m.put("system|peak_refresh_rate", "60.0");
            m.put("system|min_refresh_rate", "60.0");
            m.put("system|user_refresh_rate", "60");
        } else {
            m.put("global|cached_apps_freezer", "enabled");
            m.put("global|hwui_enable_trilinear_filtering", "0");
            m.put("system|high_performance_mode_on", "0");
            m.put("system|window_animation_scale", "1.0");
            m.put("system|transition_animation_scale", "1.0");
            m.put("system|animator_duration_scale", "1.0");
            m.put("system|peak_refresh_rate", "__del__");
            m.put("system|min_refresh_rate", "__del__");
            m.put("system|user_refresh_rate", "__del__");
        }
        return m;
    }

    private static String readFile(String path) {
        try {
            Payload.Result r = Payload.sh("cat " + shq(path) + " 2>/dev/null", 10);
            if (r.code == 0 && r.out != null) return r.out.trim();
        } catch (Throwable ignored) {}
        return "";
    }

    private static boolean writeFile(String path, String content) {
        try {
            String b64 = Base64.encodeToString(content.getBytes("UTF-8"), Base64.NO_WRAP);
            String cmd = "mkdir -p /data/adb/anon_phone && printf '%s' " + shq(b64) + " | base64 -d > " + path
                    + ".tmp && chmod 600 " + path + ".tmp && mv " + path + ".tmp " + path + " && echo OK";
            Payload.Result r = Payload.sh(cmd, 15);
            return r.out != null && r.out.contains("OK");
        } catch (Throwable t) { return false; }
    }

    private static JSONObject backupOnce() {
        try {
            String cur = readFile(BAK);
            if (cur.length() > 2) {
                JSONObject o = new JSONObject(cur);
                if (o.length() > 0) return o;
            }
            StringBuilder cmd = new StringBuilder();
            for (int i = 0; i < KEYS.length; i++) {
                String[] p = KEYS[i].split("\\|");
                cmd.append("printf '%s=' '").append(KEYS[i]).append("'; settings get ").append(p[0]).append(' ')
                        .append(p[1]).append(" 2>/dev/null; ");
            }
            Payload.Result r = Payload.sh(cmd.toString(), 20);
            JSONObject bak = new JSONObject();
            if (r.out != null) {
                String[] lines = r.out.split("\\n");
                for (int i = 0; i < lines.length; i++) {
                    int eq = lines[i].indexOf('=');
                    if (eq <= 0) continue;
                    String k = lines[i].substring(0, eq).trim();
                    String v = lines[i].substring(eq + 1).trim();
                    if (v.length() == 0 || "null".equals(v)) bak.put(k, JSONObject.NULL);
                    else bak.put(k, v);
                }
            }
            if (bak.length() > 0) writeFile(BAK, bak.toString());
            return bak;
        } catch (Throwable t) {
            return new JSONObject();
        }
    }

    private static String settingsGet(String ns, String key) {
        try {
            Payload.Result r = Payload.sh("settings get " + ns + " " + key + " 2>/dev/null", 10);
            if (r.out != null) return r.out.trim();
        } catch (Throwable ignored) {}
        return "";
    }

    private static String memJson(Activity a) {
        try {
            if (a != null) {
                ActivityManager am = (ActivityManager) a.getSystemService(Context.ACTIVITY_SERVICE);
                ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
                am.getMemoryInfo(mi);
                JSONObject o = new JSONObject();
                o.put("totalMb", mi.totalMem / 1048576L);
                o.put("availMb", mi.availMem / 1048576L);
                o.put("percent", mi.totalMem > 0 ? Math.round((mi.availMem * 100.0 / mi.totalMem)) : 0);
                o.put("low", mi.lowMemory);
                return o.toString();
            }
        } catch (Throwable ignored) {}
        return "{}";
    }

    static String status(Activity a) {
        JSONObject out = new JSONObject();
        try {
            JSONObject values = new JSONObject();
            StringBuilder batch = new StringBuilder();
            for (int i = 0; i < KEYS.length; i++) {
                String[] p = KEYS[i].split("\\|");
                batch.append("printf '%s=' '").append(KEYS[i]).append("'; settings get ").append(p[0]).append(' ')
                        .append(p[1]).append(" 2>/dev/null; echo; ");
            }
            batch.append("echo '###CUR'; cat ").append(shq(CUR)).append(" 2>/dev/null");
            String profile = "";
            String cur = "";
            Payload.Result br = Payload.sh(batch.toString(), 20);
            if (br.out != null) {
                String vs = br.out;
                int ci = vs.indexOf("###CUR");
                String keysOut = vs;
                if (ci >= 0) {
                    cur = vs.substring(ci + 6).trim();
                    keysOut = vs.substring(0, ci);
                }
                String[] lines = keysOut.split("\n");
                for (int i = 0; i < lines.length; i++) {
                    int eq = lines[i].indexOf('=');
                    if (eq <= 0) continue;
                    String k = lines[i].substring(0, eq).trim();
                    if (k.indexOf('|') < 0) continue;
                    values.put(k, lines[i].substring(eq + 1).trim());
                }
            }
            if (values.length() == 0) {
                for (int i = 0; i < KEYS.length; i++) {
                    String[] p = KEYS[i].split("\\|");
                    values.put(KEYS[i], settingsGet(p[0], p[1]));
                }
            }
            if (cur.length() == 0) cur = readFile(CUR);
            if (cur.length() > 0) {
                try { profile = new JSONObject(cur).optString("profile", ""); } catch (Throwable ignored) {}
            }
            String load = "";
            try {
                byte[] b = new byte[64];
                java.io.FileInputStream in = new java.io.FileInputStream("/proc/loadavg");
                int n = in.read(b);
                in.close();
                if (n > 0) load = new String(b, 0, n, "UTF-8").trim();
            } catch (Throwable ignored) {}
            out.put("ok", true);
            out.put("profile", profile);
            out.put("values", values);
            out.put("mem", new JSONObject(memJson(a)));
            out.put("uptimeSec", SystemClock.elapsedRealtime() / 1000L);
            out.put("load", load);
            out.put("canRestore", new File(BAK).exists() || readFile(BAK).length() > 2);
            return out.toString();
        } catch (Throwable t) {
            try { out.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return out.toString();
        }
    }

    static String apply(Activity a, String mode) {
        JSONObject out = new JSONObject();
        try {
            String m = mode == null ? "" : mode.trim().toLowerCase(java.util.Locale.US);
            if ("restore".equals(m) || "padrao".equals(m)) {
                JSONObject bak = backupOnce();
                JSONArray changed = new JSONArray();
                JSONArray failed = new JSONArray();
                for (int i = 0; i < KEYS.length; i++) {
                    String k = KEYS[i];
                    String[] p = k.split("\\|");
                    if (!bak.has(k)) continue;
                    if (bak.isNull(k)) {
                        Payload.Result r = Payload.sh("settings delete " + p[0] + " " + p[1] + " 2>&1", 10);
                        if (r.code == 0) changed.put(k + "=default"); else failed.put(k);
                    } else {
                        String v = bak.optString(k, "");
                        Payload.Result r = Payload.sh("settings put " + p[0] + " " + p[1] + " " + shq(v) + " 2>&1", 10);
                        if (r.code == 0) changed.put(k + "=" + v); else failed.put(k);
                    }
                }
                writeFile(CUR, new JSONObject().put("profile", "restore").put("ts", System.currentTimeMillis()).toString());
                out.put("ok", true);
                out.put("mode", "restore");
                out.put("changed", changed);
                out.put("failed", failed);
                return out.toString();
            }
            if (!"turbo".equals(m) && !"eco".equals(m) && !"equilibrado".equals(m)) {
                out.put("error", "modo invalido (turbo|equilibrado|eco|restore)");
                return out.toString();
            }
            backupOnce();
            Map<String, String> prof = profile(m);
            JSONArray changed = new JSONArray();
            JSONArray failed = new JSONArray();
            for (Map.Entry<String, String> en : prof.entrySet()) {
                String[] p = en.getKey().split("\\|");
                String v = en.getValue();
                Payload.Result r;
                if ("__del__".equals(v)) {
                    r = Payload.sh("settings delete " + p[0] + " " + p[1] + " 2>&1", 10);
                    if (r.code == 0) changed.put(en.getKey() + "=default"); else failed.put(en.getKey());
                } else {
                    r = Payload.sh("settings put " + p[0] + " " + p[1] + " " + shq(v) + " 2>&1", 10);
                    if (r.code == 0) changed.put(en.getKey() + "=" + v); else failed.put(en.getKey());
                }
            }
            writeFile(CUR, new JSONObject().put("profile", m).put("ts", System.currentTimeMillis()).toString());
            out.put("ok", failed.length() == 0);
            out.put("mode", m);
            out.put("changed", changed);
            out.put("failed", failed);
            return out.toString();
        } catch (Throwable t) {
            try { out.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return out.toString();
        }
    }

    static String clean(Activity a) {
        JSONObject out = new JSONObject();
        try {
            String before = memJson(a);
            Payload.Result trim = Payload.sh("pm trim-caches 999999999999 2>&1", 25);
            Payload.sh("am kill-all 2>&1", 15);
            Payload.sh("sync; echo 3 > /proc/sys/vm/drop_caches 2>&1", 10);
            String after = memJson(a);
            out.put("ok", true);
            out.put("before", new JSONObject(before));
            out.put("after", new JSONObject(after));
            out.put("trim", trim.out == null ? "" : trim.out.trim());
            return out.toString();
        } catch (Throwable t) {
            try { out.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return out.toString();
        }
    }
}
