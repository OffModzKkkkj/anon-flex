// [MAHI68] ApkFuncs — toggleable APK patch functions (manifest / zip entry edits) bound to an app.
// Library (root): /data/adb/anon_phone/apkfuncs.json
package com.anon.flex;

import android.app.Activity;
import android.content.pm.ApplicationInfo;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

final class ApkFuncs {
    private ApkFuncs() {}

    static final String LIB = "/data/adb/anon_phone/apkfuncs.json";

    private static String shq(String s) {
        return "'" + (s == null ? "" : s.replace("'", "'\\''")) + "'";
    }

    private static String trim(String s, int max) {
        if (s == null) return "";
        s = s.trim();
        return s.length() > max ? s.substring(0, max) : s;
    }

    private static boolean validPkg(String p) {
        return p != null && p.length() > 0 && p.length() <= 160 && (p.equals("*") || p.matches("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+"));
    }

    private static String validEntry(String n) {
        n = trim(n, 300);
        if (n.length() == 0 || n.startsWith("/") || n.contains("..")) return null;
        return n;
    }

    private static String readDirect(File f) {
        if (f == null || !f.isFile() || !f.canRead() || f.length() > 2097152L) return null;
        FileInputStream in = null;
        try {
            in = new FileInputStream(f);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            return new String(bos.toByteArray(), "UTF-8");
        } catch (Throwable t) {
            return null;
        } finally {
            if (in != null) try { in.close(); } catch (Throwable ignored) {}
        }
    }

    static JSONObject emptyLib() {
        JSONObject o = new JSONObject();
        try {
            o.put("version", 1);
            o.put("funcs", new JSONArray());
        } catch (Throwable ignored) {}
        return o;
    }

    static JSONObject readLib(Activity a) {
        String text = readDirect(new File(LIB));
        if (text == null || text.trim().length() == 0) {
            try {
                if (a != null) RootLink.init(a.getApplicationContext());
                Payload.Result r = Payload.sh("cat " + shq(LIB) + " 2>/dev/null", 10);
                if (r.code == 0 && r.out != null && r.out.trim().length() > 0) text = r.out;
            } catch (Throwable ignored) {}
        }
        if (text == null || text.trim().length() == 0) return emptyLib();
        try {
            JSONObject o = new JSONObject(text);
            if (o.optJSONArray("funcs") == null) o.put("funcs", new JSONArray());
            return o;
        } catch (Throwable t) {
            return emptyLib();
        }
    }

    static boolean writeLib(JSONObject lib) {
        try {
            String b64 = Base64.encodeToString(lib.toString().getBytes("UTF-8"), Base64.NO_WRAP);
            String cmd = "mkdir -p /data/adb/anon_phone && printf '%s' " + shq(b64)
                    + " | base64 -d > /data/adb/anon_phone/.apkfuncs.tmp && chmod 600 /data/adb/anon_phone/.apkfuncs.tmp"
                    + " && mv /data/adb/anon_phone/.apkfuncs.tmp " + LIB + " && echo OK";
            Payload.Result r = Payload.sh(cmd, 20);
            return r.code == 0 && r.out != null && r.out.indexOf("OK") >= 0;
        } catch (Throwable t) {
            return false;
        }
    }

    static JSONObject list(Activity a) {
        JSONObject out = readLib(a);
        try {
            out.put("path", LIB);
            JSONArray arr = out.optJSONArray("funcs");
            if (arr == null) { arr = new JSONArray(); out.put("funcs", arr); }
            if (a != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject f = arr.optJSONObject(i);
                    if (f == null) continue;
                    String pkg = f.optString("pkg", "");
                    if (pkg.length() == 0 || "*".equals(pkg)) continue;
                    try {
                        ApplicationInfo ai = a.getPackageManager().getApplicationInfo(pkg, 0);
                        f.put("appLabel", String.valueOf(a.getPackageManager().getApplicationLabel(ai)));
                    } catch (Throwable ignored) {}
                }
            }
            out.put("ok", true);
        } catch (Throwable ignored) {}
        return out;
    }

    private static JSONArray normalizeUnits(JSONArray in) {
        JSONArray out = new JSONArray();
        if (in == null) return out;
        for (int i = 0; i < in.length(); i++) {
            JSONObject u = in.optJSONObject(i);
            if (u == null) continue;
            String type = u.optString("type", "manifest").trim();
            try {
                JSONObject n = new JSONObject();
                if ("manifest".equals(type)) {
                    String elem = trim(u.optString("elem", ""), 120);
                    String attr = trim(u.optString("attr", ""), 120);
                    String value = trim(u.optString("value", ""), 500);
                    if (elem.length() == 0 || attr.length() == 0) continue;
                    n.put("type", "manifest");
                    n.put("elem", elem);
                    n.put("attr", attr);
                    n.put("value", value);
                    out.put(n);
                } else if ("entry".equals(type) || "remove".equals(type)) {
                    String name = validEntry(u.optString("name", ""));
                    if (name == null) continue;
                    n.put("type", type);
                    n.put("name", name);
                    if ("entry".equals(type)) n.put("content", u.optString("content", ""));
                    out.put(n);
                } else if ("dexstr".equals(type)) {
                    String oldS = trim(u.optString("old", ""), 300);
                    String newS = trim(u.optString("new", ""), 300);
                    if (oldS.length() == 0 || oldS.length() != newS.length()) continue;
                    n.put("type", "dexstr");
                    n.put("old", oldS);
                    n.put("new", newS);
                    out.put(n);
                }
            } catch (Throwable ignored) {}
        }
        return out;
    }

    static JSONObject save(Activity a, String json) {
        JSONObject res = new JSONObject();
        try {
            JSONObject in = new JSONObject(json == null ? "{}" : json);
            String name = trim(in.optString("name", ""), 120);
            String pkg = trim(in.optString("pkg", ""), 160);
            JSONArray units = normalizeUnits(in.optJSONArray("units"));
            if (name.length() == 0) { res.put("error", "nome vazio"); return res; }
            if (!validPkg(pkg)) { res.put("error", "pacote inválido"); return res; }
            if (units.length() == 0) { res.put("error", "sem unidades válidas"); return res; }
            JSONObject lib = readLib(a);
            JSONArray arr = lib.optJSONArray("funcs");
            if (arr == null) { arr = new JSONArray(); lib.put("funcs", arr); }
            String id = trim(in.optString("id", ""), 80);
            if (id.length() == 0) id = "f" + UUID.randomUUID().toString().substring(0, 10);
            JSONObject f = new JSONObject();
            f.put("id", id);
            f.put("name", name);
            f.put("desc", trim(in.optString("desc", ""), 500));
            f.put("pkg", pkg);
            f.put("enabled", in.optBoolean("enabled", true));
            f.put("units", units);
            long now = System.currentTimeMillis();
            f.put("updatedAt", now);
            boolean found = false;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject old = arr.optJSONObject(i);
                if (old != null && id.equals(old.optString("id", ""))) {
                    f.put("createdAt", old.optLong("createdAt", now));
                    arr.put(i, f);
                    found = true;
                    break;
                }
            }
            if (!found) {
                f.put("createdAt", now);
                arr.put(f);
            }
            if (!writeLib(lib)) { res.put("error", "falha ao gravar biblioteca (root?)"); return res; }
            return list(a);
        } catch (Throwable t) {
            try { res.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return res;
        }
    }

    static JSONObject remove(Activity a, String id) {
        JSONObject res = new JSONObject();
        try {
            JSONObject lib = readLib(a);
            JSONArray arr = lib.optJSONArray("funcs");
            JSONArray next = new JSONArray();
            boolean hit = false;
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject f = arr.optJSONObject(i);
                    if (f != null && id != null && id.equals(f.optString("id", ""))) { hit = true; continue; }
                    if (f != null) next.put(f);
                }
            }
            if (!hit) { res.put("error", "função não encontrada"); return res; }
            lib.put("funcs", next);
            if (!writeLib(lib)) { res.put("error", "falha ao gravar"); return res; }
            return list(a);
        } catch (Throwable t) {
            try { res.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return res;
        }
    }

    static JSONObject toggle(Activity a, String id, boolean on) {
        JSONObject res = new JSONObject();
        try {
            JSONObject lib = readLib(a);
            JSONArray arr = lib.optJSONArray("funcs");
            boolean hit = false;
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject f = arr.optJSONObject(i);
                    if (f != null && id != null && id.equals(f.optString("id", ""))) {
                        f.put("enabled", on);
                        f.put("updatedAt", System.currentTimeMillis());
                        hit = true;
                    }
                }
            }
            if (!hit) { res.put("error", "função não encontrada"); return res; }
            if (!writeLib(lib)) { res.put("error", "falha ao gravar"); return res; }
            return list(a);
        } catch (Throwable t) {
            try { res.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return res;
        }
    }

    static JSONObject exportAll(Activity a) {
        JSONObject res = new JSONObject();
        try {
            JSONObject lib = readLib(a);
            res.put("ok", true);
            res.put("text", lib.toString(2));
            res.put("count", lib.optJSONArray("funcs") == null ? 0 : lib.optJSONArray("funcs").length());
            return res;
        } catch (Throwable t) {
            try { res.put("ok", false); res.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return res;
        }
    }

    // accepts {funcs:[...]}, a single function object, or a bare array
    static JSONObject importText(Activity a, String text) {
        JSONObject res = new JSONObject();
        try {
            if (a != null) RootLink.init(a.getApplicationContext());
            if (text == null || text.trim().length() == 0) {
                res.put("ok", false); res.put("error", "json vazio"); return res;
            }
            JSONArray incoming = new JSONArray();
            String trimmed = text.trim();
            if (trimmed.startsWith("[")) {
                JSONArray arr = new JSONArray(trimmed);
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject f = arr.optJSONObject(i);
                    if (f != null) incoming.put(f);
                }
            } else {
                JSONObject parsed = new JSONObject(trimmed);
                JSONArray arr = parsed.optJSONArray("funcs");
                if (arr != null) {
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject f = arr.optJSONObject(i);
                        if (f != null) incoming.put(f);
                    }
                } else if (parsed.has("units") || parsed.has("name")) {
                    incoming.put(parsed);
                }
            }
            if (incoming.length() == 0) { res.put("ok", false); res.put("error", "nenhuma função no json"); return res; }
            JSONObject lib = readLib(a);
            JSONArray arr = lib.optJSONArray("funcs");
            if (arr == null) { arr = new JSONArray(); lib.put("funcs", arr); }
            Set<String> ids = new HashSet<String>();
            Set<String> keys = new HashSet<String>();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject f = arr.optJSONObject(i);
                if (f == null) continue;
                ids.add(f.optString("id", ""));
                keys.add(f.optString("name", "") + "|" + f.optString("pkg", "") + "|" + String.valueOf(f.optJSONArray("units")));
            }
            int added = 0, skipped = 0;
            long now = System.currentTimeMillis();
            for (int i = 0; i < incoming.length(); i++) {
                JSONObject in = incoming.optJSONObject(i);
                if (in == null) continue;
                String name = trim(in.optString("name", ""), 120);
                String pkg = trim(in.optString("pkg", ""), 160);
                JSONArray units = normalizeUnits(in.optJSONArray("units"));
                if (name.length() == 0 || !validPkg(pkg) || units.length() == 0) { skipped++; continue; }
                String key = name + "|" + pkg + "|" + units.toString();
                if (keys.contains(key)) { skipped++; continue; }
                String id = trim(in.optString("id", ""), 80);
                if (id.length() == 0 || ids.contains(id)) id = "f" + UUID.randomUUID().toString().substring(0, 10);
                JSONObject f = new JSONObject();
                f.put("id", id);
                f.put("name", name);
                f.put("desc", trim(in.optString("desc", ""), 500));
                f.put("pkg", pkg);
                f.put("enabled", in.optBoolean("enabled", true));
                f.put("units", units);
                f.put("createdAt", now);
                f.put("updatedAt", now);
                arr.put(f);
                ids.add(id);
                keys.add(key);
                added++;
            }
            if (added == 0) {
                res.put("ok", true);
                res.put("imported", 0);
                res.put("skipped", skipped);
                res.put("funcs", arr);
                return res;
            }
            if (!writeLib(lib)) { res.put("ok", false); res.put("error", "falha ao gravar biblioteca (root?)"); return res; }
            JSONObject out = list(a);
            out.put("imported", added);
            out.put("skipped", skipped);
            return out;
        } catch (Throwable t) {
            try { res.put("ok", false); res.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return res;
        }
    }

    static List<JSONObject> activeFor(Activity a, String pkg) {
        List<JSONObject> out = new ArrayList<JSONObject>();
        JSONObject lib = readLib(a);
        JSONArray arr = lib.optJSONArray("funcs");
        if (arr == null || pkg == null) return out;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject f = arr.optJSONObject(i);
            if (f == null || !f.optBoolean("enabled", true)) continue;
            String p = f.optString("pkg", "");
            if (pkg.equals(p) || "*".equals(p)) out.add(f);
        }
        return out;
    }
}
