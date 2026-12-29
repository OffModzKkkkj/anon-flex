// [MAHI68] Mods — Flex-style patch library: named mods (functions) bound to a target app.
// Library (root):  /data/adb/anon_phone/patches.json
// Compiled per app: /data/user/0/<pkg>/files/flex-mods.json  (read by JsonHooks in the target process)
package com.anon.flex;

import android.app.Activity;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeSet;

final class Mods {
    private Mods() {}

    static final String LIB = "/data/adb/anon_phone/patches.json";
    static final String APP_FILE = "flex-mods.json";
    private static final String[] KINDS = {"string", "int", "long", "float", "bool", "remove"};
    private static final Map<String, String> sIconCache = new HashMap<String, String>();
    private static final Map<String, String> sCompiledCache = new HashMap<String, String>();
    private static final String CACHE_FILE = "patches.cache.json";
    private static final String EMPTY_RULES = "{\"version\":1,\"rules\":[],\"prefs\":[]}";
    private static volatile Context sAppCtx = null;
    private static final Random sRng = new Random();

    private static String shq(String s) {
        return "'" + (s == null ? "" : s.replace("'", "'\\''")) + "'";
    }

    private static String trim(String s, int max) {
        if (s == null) return "";
        s = s.trim();
        return s.length() > max ? s.substring(0, max) : s;
    }

    private static boolean validPkg(String pkg) {
        return pkg != null && pkg.length() > 0 && pkg.length() <= 160
                && pkg.matches("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+");
    }

    private static String readDirect(File f) {
        if (f == null || !f.isFile() || !f.canRead()) return null;
        FileInputStream in = null;
        try {
            if (f.length() > 2097152L) return null;
            in = new FileInputStream(f);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            return new String(bos.toByteArray(), "UTF-8");
        } catch (Throwable t) {
            return null;
        } finally {
            try {
                if (in != null) in.close();
            } catch (Throwable ignored) {}
        }
    }

    private static JSONObject emptyLib() {
        JSONObject o = new JSONObject();
        try {
            o.put("version", 1);
            o.put("patches", new JSONArray());
        } catch (Throwable ignored) {}
        return o;
    }

    static JSONObject readLib(Activity a) {
        if (a != null) sAppCtx = a.getApplicationContext();
        String text = readDirect(new File(LIB));
        // app não lê /data/adb direto: busca pelo root antes de cair no cache (cache pode estar velho)
        if ((text == null || text.trim().length() == 0) && a != null) {
            try {
                RootLink.init(a.getApplicationContext());
                Payload.Result r = Payload.sh("cat " + shq(LIB) + " 2>/dev/null", 10);
                if (r.code == 0 && r.out != null && r.out.trim().length() > 0) {
                    text = r.out;
                    writeCache(text);
                }
            } catch (Throwable ignored) {}
        }
        if ((text == null || text.trim().length() == 0) && a != null) {
            text = readDirect(new File(a.getFilesDir(), CACHE_FILE));
        }
        if (text == null || text.trim().length() == 0) return emptyLib();
        try {
            JSONObject o = new JSONObject(text);
            if (o.optJSONArray("patches") == null) o.put("patches", new JSONArray());
            return o;
        } catch (Throwable t) {
            return emptyLib();
        }
    }

    private static void writeCache(String text) {
        try {
            Context c = sAppCtx;
            if (c == null || text == null) return;
            File f = new File(c.getFilesDir(), CACHE_FILE + ".tmp");
            FileOutputStream out = new FileOutputStream(f);
            try { out.write(text.getBytes("UTF-8")); } finally { out.close(); }
            f.renameTo(new File(c.getFilesDir(), CACHE_FILE));
        } catch (Throwable ignored) {}
    }

    private static boolean writeLib(JSONObject lib) {
        try {
            String text = lib.toString();
            String b64 = Base64.encodeToString(text.getBytes("UTF-8"), Base64.NO_WRAP);
            String cmd = "mkdir -p /data/adb/anon_phone && "
                    + "printf '%s' " + shq(b64) + " | base64 -d > /data/adb/anon_phone/.patches.tmp && "
                    + "chmod 600 /data/adb/anon_phone/.patches.tmp && "
                    + "mv /data/adb/anon_phone/.patches.tmp " + LIB + " && echo OK";
            Payload.Result r = Payload.sh(cmd, 20);
            if (r.code == 0 && r.out != null && r.out.indexOf("OK") >= 0) {
                writeCache(text);
                return true;
            }
            return false;
        } catch (Throwable t) {
            return false;
        }
    }

    private static void writeEmpty(String pkg) {
        if (!validPkg(pkg)) return;
        writeAppFile(pkg, EMPTY_RULES);
        synchronized (sCompiledCache) { sCompiledCache.remove(pkg); }
    }

    private static String scopePkg(String pkg) {
        String sql = "PRAGMA busy_timeout=4000; "
                + "INSERT OR IGNORE INTO scope(module_pkg_name,app_pkg_name,user_id) VALUES('com.anon.flex'," + shq(pkg) + ",0); "
                + "UPDATE modules_state SET enabled=1 WHERE module_pkg_name='com.anon.flex' AND user_id=0;";
        String q = "select count(*) from scope where module_pkg_name='com.anon.flex' and app_pkg_name=" + shq(pkg) + ";";
        String cmd = "S=/data/adb/anon_phone/tools/bin/sqlite3; "
                + "$S /data/adb/lspd/config/modules_config.db " + shq(sql) + " 2>&1; "
                + "echo -n 'SCOPE='; $S /data/adb/lspd/config/modules_config.db " + shq(q) + " 2>/dev/null";
        Payload.Result r = Payload.sh(cmd, 20);
        return r.out == null ? "" : r.out;
    }

    private static boolean writeAppFile(String pkg, String content) {
        if (!validPkg(pkg)) return false;
        try {
            String b64 = Base64.encodeToString(content.getBytes("UTF-8"), Base64.NO_WRAP);
            String cmd = "D=/data/user/0/" + pkg + "; [ -d \"$D\" ] || exit 3; "
                    + "u=$(stat -c %u \"$D\" 2>/dev/null); [ -n \"$u\" ] || exit 4; "
                    + "ctx=$(ls -Zd \"$D\" 2>/dev/null | awk '{print $1}'); "
                    + "if [ ! -d \"$D/files\" ]; then mkdir -p \"$D/files\" && chown \"$u:$u\" \"$D/files\" "
                    + "&& chmod 700 \"$D/files\" && [ -n \"$ctx\" ] && chcon \"$ctx\" \"$D/files\" 2>/dev/null; fi; "
                    + "printf '%s' " + shq(b64) + " | base64 -d > \"$D/files/.flex-mods.tmp\" && "
                    + "chown \"$u:$u\" \"$D/files/.flex-mods.tmp\" && chmod 600 \"$D/files/.flex-mods.tmp\" && "
                    + "{ [ -z \"$ctx\" ] || chcon \"$ctx\" \"$D/files/.flex-mods.tmp\" 2>/dev/null; }; "
                    + "mv \"$D/files/.flex-mods.tmp\" \"$D/files/" + APP_FILE + "\" && echo OK";
            Payload.Result r = Payload.sh(cmd, 20);
            return r.code == 0 && r.out != null && r.out.indexOf("OK") >= 0;
        } catch (Throwable t) {
            return false;
        }
    }

    private static void compileAndWrite(JSONObject lib) {
        Map<String, JSONArray> hookByPkg = new LinkedHashMap<String, JSONArray>();
        Map<String, JSONArray> prefByPkg = new LinkedHashMap<String, JSONArray>();
        JSONArray patches = lib.optJSONArray("patches");
        if (patches != null) {
            for (int i = 0; i < patches.length(); i++) {
                JSONObject p = patches.optJSONObject(i);
                if (p == null || !p.optBoolean("enabled", true)) continue;
                String pkg = p.optString("pkg", "").trim();
                if (!validPkg(pkg)) continue;
                String modName = p.optString("name", "");
                JSONArray units = p.optJSONArray("units");
                if (units == null) continue;
                for (int u = 0; u < units.length(); u++) {
                    JSONObject unit = units.optJSONObject(u);
                    if (unit == null) continue;
                    String type = unit.optString("type", "");
                    if ("hook".equals(type)) {
                        String cls = unit.optString("class", "").trim();
                        String method = unit.optString("method", "").trim();
                        String find = unit.optString("find", "").trim();
                        if (find.length() == 0 && (cls.length() == 0 || method.length() == 0)) continue;
                        try {
                            JSONObject r = new JSONObject();
                            r.put("pkg", pkg);
                            r.put("mod", modName);
                            if (find.length() > 0) {
                                r.put("find", find);
                                r.put("class", cls);
                                r.put("method", method);
                            } else {
                                r.put("class", cls);
                                r.put("method", method);
                            }
                            r.put("params", unit.optString("params", ""));
                            String before = unit.optString("before", "");
                            String after = unit.optString("after", "");
                            if (before.length() > 0) r.put("before", before);
                            if (after.length() > 0) r.put("after", after);
                            JSONObject uargs = unit.optJSONObject("args");
                            if (uargs != null && uargs.length() > 0) r.put("args", uargs);
                            r.put("log", unit.optBoolean("log", false));
                            JSONArray arr = hookByPkg.get(pkg);
                            if (arr == null) {
                                arr = new JSONArray();
                                hookByPkg.put(pkg, arr);
                            }
                            arr.put(r);
                        } catch (Throwable ignored) {}
                    } else if ("js".equals(type)) {
                        String cls = unit.optString("class", "").trim();
                        String method = unit.optString("method", "").trim();
                        String find = unit.optString("find", "").trim();
                        String code = unit.optString("code", "");
                        if (find.length() == 0 && (cls.length() == 0 || method.length() == 0)) continue;
                        if (code.trim().length() == 0) continue;
                        try {
                            JSONObject r = new JSONObject();
                            r.put("pkg", pkg);
                            r.put("mod", modName);
                            if (find.length() > 0) {
                                r.put("find", find);
                                r.put("class", cls);
                                r.put("method", method);
                            } else {
                                r.put("class", cls);
                                r.put("method", method);
                            }
                            r.put("params", unit.optString("params", ""));
                            String phase = unit.optString("phase", "before");
                            if ("after".equals(phase)) r.put("jsAfter", code);
                            else r.put("js", code);
                            JSONArray arr = hookByPkg.get(pkg);
                            if (arr == null) {
                                arr = new JSONArray();
                                hookByPkg.put(pkg, arr);
                            }
                            arr.put(r);
                        } catch (Throwable ignored) {}
                    } else if ("pref".equals(type)) {
                        String name = unit.optString("name", "").trim();
                        String key = unit.optString("key", "").trim();
                        String kind = unit.optString("kind", "string").trim();
                        if (name.length() == 0) name = "*"; // "*" = aplica em qualquer shared_prefs via hook
                        if (key.length() == 0) continue;
                        if (!"*".equals(name) && !name.matches("[A-Za-z0-9_.-]+")) continue;
                        boolean kindOk = false;
                        for (String k : KINDS) if (k.equals(kind)) { kindOk = true; break; }
                        if (!kindOk) kind = "string";
                        try {
                            JSONObject r = new JSONObject();
                            r.put("pkg", pkg);
                            r.put("mod", modName);
                            r.put("name", name);
                            r.put("key", key);
                            r.put("kind", kind);
                            r.put("value", unit.optString("value", ""));
                            JSONArray arr = prefByPkg.get(pkg);
                            if (arr == null) {
                                arr = new JSONArray();
                                prefByPkg.put(pkg, arr);
                            }
                            arr.put(r);
                        } catch (Throwable ignored) {}
                    }
                }
            }
        }
        // dedupe por mod + alvo + acao: mods diferentes no mesmo metodo empilham
        // (ex.: cloak + glass:nav no Activity.onResume); dentro do mesmo mod, repetido colapsa
        for (Map.Entry<String, JSONArray> e : hookByPkg.entrySet()) {
            Map<String, JSONObject> uniq = new LinkedHashMap<String, JSONObject>();
            JSONArray arr = e.getValue();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject r = arr.optJSONObject(i);
                if (r == null) continue;
                String params = r.optString("params", "");
                if (params.length() == 0) params = "*";
                String findKey = r.optString("find", "");
                String target = findKey.length() > 0
                        ? ("find:" + findKey)
                        : (r.optString("class", "") + "#" + r.optString("method", "") + "#" + params);
                String action = r.optString("before", "") + "|" + r.optString("after", "")
                        + "|" + r.optString("js", "") + "|" + r.optString("jsAfter", "");
                String key = r.optString("mod", "") + "@" + target + "@" + action;
                if (uniq.containsKey(key)) uniq.remove(key);
                uniq.put(key, r);
            }
            JSONArray clean = new JSONArray();
            for (JSONObject r : uniq.values()) clean.put(r);
            e.setValue(clean);
        }
        for (Map.Entry<String, JSONArray> e : prefByPkg.entrySet()) {
            Map<String, JSONObject> uniq = new LinkedHashMap<String, JSONObject>();
            JSONArray arr = e.getValue();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject r = arr.optJSONObject(i);
                if (r == null) continue;
                String key = r.optString("name", "") + "#" + r.optString("key", "");
                if (uniq.containsKey(key)) uniq.remove(key);
                uniq.put(key, r);
            }
            JSONArray clean = new JSONArray();
            for (JSONObject r : uniq.values()) clean.put(r);
            e.setValue(clean);
        }
        Set<String> pkgs = new TreeSet<String>();
        pkgs.addAll(hookByPkg.keySet());
        pkgs.addAll(prefByPkg.keySet());
        for (String pkg : pkgs) {
            try {
                JSONObject out = new JSONObject();
                out.put("version", 1);
                out.put("rules", hookByPkg.containsKey(pkg) ? hookByPkg.get(pkg) : new JSONArray());
                out.put("prefs", prefByPkg.containsKey(pkg) ? prefByPkg.get(pkg) : new JSONArray());
                String content = out.toString();
                synchronized (sCompiledCache) {
                    if (content.equals(sCompiledCache.get(pkg))) continue;
                }
                if (writeAppFile(pkg, content)) {
                    synchronized (sCompiledCache) { sCompiledCache.put(pkg, content); }
                }
            } catch (Throwable ignored) {}
        }
    }

    private static Set<String> activePkgs(JSONObject lib) {
        Set<String> out = new HashSet<String>();
        JSONArray patches = lib == null ? null : lib.optJSONArray("patches");
        if (patches == null) return out;
        for (int i = 0; i < patches.length(); i++) {
            JSONObject p = patches.optJSONObject(i);
            if (p == null || !p.optBoolean("enabled", true)) continue;
            String pkg = p.optString("pkg", "").trim();
            if (validPkg(pkg)) out.add(pkg);
        }
        return out;
    }

    private static Set<String> libPkgs(JSONObject lib) {
        Set<String> out = new HashSet<String>();
        JSONArray patches = lib == null ? null : lib.optJSONArray("patches");
        if (patches == null) return out;
        for (int i = 0; i < patches.length(); i++) {
            JSONObject p = patches.optJSONObject(i);
            if (p == null) continue;
            String pkg = p.optString("pkg", "").trim();
            if (validPkg(pkg)) out.add(pkg);
        }
        return out;
    }

    // write lib + recompile every pkg touched before or after the edit
    private static boolean commit(Activity a, JSONObject oldLib, JSONObject newLib) {
        if (!writeLib(newLib)) return false;
        Set<String> nowActive = activePkgs(newLib);
        for (String pkg : libPkgs(oldLib)) {
            if (!nowActive.contains(pkg)) writeEmpty(pkg);
        }
        compileAndWrite(newLib);
        return true;
    }

    private static int countActive(JSONObject lib, String pkg) {
        int n = 0;
        JSONArray patches = lib == null ? null : lib.optJSONArray("patches");
        if (patches == null) return 0;
        for (int i = 0; i < patches.length(); i++) {
            JSONObject p = patches.optJSONObject(i);
            if (p != null && p.optBoolean("enabled", true) && pkg.equals(p.optString("pkg", ""))) n++;
        }
        return n;
    }

    // force-recompile every app file from the library and make sure the target is
    // scoped + enabled in LSPosed (no reboot — target just needs a force-stop)
    static String applyPkg(Activity a, String pkg) {
        JSONObject out = new JSONObject();
        try {
            if (!validPkg(pkg)) { out.put("ok", false); out.put("error", "pacote inválido"); return out.toString(); }
            if (a != null) RootLink.init(a.getApplicationContext());
            JSONObject lib = readLib(a);
            synchronized (sCompiledCache) { sCompiledCache.remove(pkg); }
            compileAndWrite(lib);
            String so = scopePkg(pkg);
            boolean scopeOk = so.contains("SCOPE=1");
            String f = "/data/user/0/" + pkg + "/files/" + APP_FILE;
            Payload.Result chk = Payload.sh("test -s " + shq(f) + " && echo YES || echo NO", 8);
            boolean fileOk = chk.out != null && chk.out.indexOf("YES") >= 0;
            out.put("ok", scopeOk && fileOk);
            out.put("pkg", pkg);
            out.put("scope", scopeOk);
            out.put("file", fileOk);
            out.put("mods", countActive(lib, pkg));
            if (!out.optBoolean("ok")) out.put("detail", so.trim());
        } catch (Throwable t) {
            try { out.put("ok", false); out.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
        }
        return out.toString();
    }

    private static String appLabel(PackageManager pm, String pkg) {
        try {
            ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
            CharSequence cs = pm.getApplicationLabel(ai);
            if (cs != null && cs.length() > 0) return cs.toString();
        } catch (Throwable ignored) {}
        return pkg;
    }

    static String appIcon(PackageManager pm, String pkg) {
        synchronized (sIconCache) {
            if (sIconCache.containsKey(pkg)) return sIconCache.get(pkg);
        }
        String uri = "";
        try {
            Drawable d = pm.getApplicationIcon(pkg);
            Bitmap bmp = null;
            if (d instanceof BitmapDrawable) bmp = ((BitmapDrawable) d).getBitmap();
            if (bmp == null) {
                bmp = Bitmap.createBitmap(72, 72, Bitmap.Config.ARGB_8888);
                Canvas c = new Canvas(bmp);
                d.setBounds(0, 0, 72, 72);
                d.draw(c);
            } else if (bmp.getWidth() != 72 || bmp.getHeight() != 72) {
                bmp = Bitmap.createScaledBitmap(bmp, 72, 72, true);
            }
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            bmp.compress(Bitmap.CompressFormat.PNG, 100, bos);
            uri = "data:image/png;base64," + Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP);
        } catch (Throwable ignored) {}
        synchronized (sIconCache) {
            sIconCache.put(pkg, uri);
        }
        return uri;
    }

    static String list(Activity a) {
        try {
            JSONObject lib = readLib(a);
            JSONArray out = new JSONArray();
            PackageManager pm = a == null ? null : a.getPackageManager();
            JSONArray libPatches = lib.optJSONArray("patches") == null ? new JSONArray() : lib.optJSONArray("patches");
            Set<String> seenPkg = new HashSet<String>();
            for (int i = 0; i < libPatches.length(); i++) {
                JSONObject p = libPatches.optJSONObject(i);
                if (p == null) continue;
                JSONObject copy = new JSONObject(p.toString());
                String pkg = copy.optString("pkg", "");
                if (pm != null && validPkg(pkg)) {
                    copy.put("appLabel", appLabel(pm, pkg));
                    if (seenPkg.add(pkg)) {
                        String ic = appIcon(pm, pkg);
                        if (ic.length() > 0) copy.put("appIcon", ic);
                    } else {
                        copy.remove("appIcon");
                    }
                } else {
                    copy.put("appLabel", pkg);
                }
                out.put(copy);
            }
            JSONObject res = new JSONObject();
            res.put("ok", true);
            res.put("path", LIB);
            res.put("patches", out);
            return res.toString();
        } catch (Throwable t) {
            try {
                return new JSONObject().put("ok", false).put("error", String.valueOf(t)).toString();
            } catch (Throwable ignored) {
                return "{\"ok\":false,\"error\":\"mods list failed\"}";
            }
        }
    }

    private static JSONObject normalizeUnit(JSONObject in) throws Throwable {
        String type = in.optString("type", "").trim();
        if ("hook".equals(type)) {
            String cls = trim(in.optString("class", ""), 300);
            String method = trim(in.optString("method", ""), 200);
            String find = trim(in.optString("find", ""), 300);
            if (find.length() == 0 && (cls.length() == 0 || method.length() == 0)) {
                throw new IllegalArgumentException("hook precisa de classe e método (ou âncora find)");
            }
            JSONObject u = new JSONObject();
            u.put("type", "hook");
            u.put("class", cls);
            u.put("method", method);
            if (find.length() > 0) u.put("find", find);
            u.put("params", trim(in.optString("params", ""), 300));
            u.put("before", trim(in.optString("before", ""), 1200));
            u.put("after", trim(in.optString("after", ""), 1200));
            u.put("log", in.optBoolean("log", false));
            JSONObject args = normalizeArgs(in.optJSONObject("args"));
            if (args.length() > 0) u.put("args", args);
            return u;
        }
        if ("js".equals(type)) {
            String cls = trim(in.optString("class", ""), 300);
            String method = trim(in.optString("method", ""), 200);
            String find = trim(in.optString("find", ""), 300);
            String code = in.optString("code", "");
            if (find.length() == 0 && (cls.length() == 0 || method.length() == 0)) {
                throw new IllegalArgumentException("js precisa de classe e método (ou âncora find)");
            }
            if (code.trim().length() == 0) throw new IllegalArgumentException("js sem código");
            if (code.length() > 20000) code = code.substring(0, 20000);
            String phase = trim(in.optString("phase", "before"), 16);
            if (!"after".equals(phase)) phase = "before";
            JSONObject u = new JSONObject();
            u.put("type", "js");
            u.put("class", cls);
            u.put("method", method);
            if (find.length() > 0) u.put("find", find);
            u.put("params", trim(in.optString("params", ""), 300));
            u.put("phase", phase);
            u.put("code", code);
            return u;
        }
        if ("pref".equals(type)) {
            String name = trim(in.optString("name", ""), 120);
            String key = trim(in.optString("key", ""), 200);
            if (name.length() == 0) name = "*";
            if (key.length() == 0) throw new IllegalArgumentException("pref precisa da chave");
            if (!"*".equals(name) && !name.matches("[A-Za-z0-9_.-]+")) throw new IllegalArgumentException("nome de prefs inválido");
            String kind = trim(in.optString("kind", "string"), 16);
            boolean ok = false;
            for (String k : KINDS) if (k.equals(kind)) { ok = true; break; }
            if (!ok) kind = "string";
            JSONObject u = new JSONObject();
            u.put("type", "pref");
            u.put("name", name);
            u.put("key", key);
            u.put("kind", kind);
            u.put("value", trim(in.optString("value", ""), 4000));
            return u;
        }
        throw new IllegalArgumentException("tipo de unidade inválido: " + type);
    }

    // args de ação (ex.: parâmetros do vidro glass:nav): chaves simples, valores número/bool/string curta
    private static JSONObject normalizeArgs(JSONObject in) {
        JSONObject out = new JSONObject();
        if (in == null) return out;
        try {
            java.util.Iterator<String> it = in.keys();
            int n = 0;
            while (it.hasNext() && n < 24) {
                String k = trim(it.next(), 24);
                if (k.length() == 0 || !k.matches("[a-z][a-z0-9_]*")) continue;
                Object v = in.opt(k);
                if (v == null || v == JSONObject.NULL) continue;
                if (v instanceof Boolean) {
                    out.put(k, v);
                } else if (v instanceof Number) {
                    double d = ((Number) v).doubleValue();
                    if (Double.isNaN(d) || Double.isInfinite(d)) continue;
                    out.put(k, d);
                } else {
                    String sv = trim(String.valueOf(v), 80);
                    if (sv.length() > 0) out.put(k, sv);
                }
                n++;
            }
        } catch (Throwable ignored) {}
        return out;
    }

    static String restartApp(Activity a, String pkg) {
        try {
            pkg = pkg == null ? "" : pkg.trim();
            if (!validPkg(pkg)) return "{\"ok\":false,\"error\":\"pacote inválido\"}";
            String cmd = "am force-stop " + shq(pkg) + "; sleep 0.4; "
                    + "am start -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -p " + shq(pkg)
                    + " >/dev/null 2>&1 || monkey -p " + shq(pkg) + " -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1; echo OK";
            Payload.Result r = Payload.sh(cmd, 20);
            boolean ok = r.code == 0 && r.out != null && r.out.indexOf("OK") >= 0;
            JSONObject o = new JSONObject();
            o.put("ok", ok);
            o.put("pkg", pkg);
            if (!ok) o.put("error", r.out == null ? "falha" : trim(r.out, 200));
            return o.toString();
        } catch (Throwable t) {
            return "{\"ok\":false,\"error\":\"" + String.valueOf(t).replace("\"", "'") + "\"}";
        }
    }

    private static JSONObject normalizePatch(JSONObject in, String existingId) throws Throwable {
        JSONObject p = new JSONObject();
        String id = existingId != null && existingId.length() > 0 ? existingId : trim(in.optString("id", ""), 64);
        if (id.length() == 0) {
            id = "m" + Long.toString(System.currentTimeMillis(), 36) + Integer.toString(sRng.nextInt(1296), 36);
        }
        String name = trim(in.optString("name", ""), 80);
        if (name.length() == 0) throw new IllegalArgumentException("mod sem nome");
        String pkg = trim(in.optString("pkg", ""), 160);
        if (!validPkg(pkg)) throw new IllegalArgumentException("pacote do app alvo inválido: " + pkg);
        JSONArray unitsIn = in.optJSONArray("units");
        JSONArray units = new JSONArray();
        if (unitsIn != null) {
            Map<String, JSONObject> uniq = new LinkedHashMap<String, JSONObject>();
            for (int i = 0; i < unitsIn.length(); i++) {
                JSONObject u = unitsIn.optJSONObject(i);
                if (u == null) continue;
                JSONObject nu = normalizeUnit(u);
                String type = nu.optString("type", "");
                String key;
                if ("pref".equals(type)) key = "pref#" + nu.optString("name") + "#" + nu.optString("key");
                else {
                    String params = nu.optString("params", "");
                    if (params.length() == 0) params = "*";
                    key = type + "#" + nu.optString("class") + "#" + nu.optString("method") + "#" + params;
                }
                if (uniq.containsKey(key)) uniq.remove(key);
                uniq.put(key, nu);
            }
            for (JSONObject nu : uniq.values()) units.put(nu);
        }
        if (units.length() == 0) throw new IllegalArgumentException("mod sem unidades (adicione ao menos um hook ou pref)");
        long now = System.currentTimeMillis();
        p.put("id", id);
        p.put("name", name);
        p.put("desc", trim(in.optString("desc", ""), 600));
        p.put("pkg", pkg);
        p.put("enabled", in.optBoolean("enabled", true));
        String src = trim(in.optString("src", "flex"), 24);
        if (src.length() == 0) src = "flex";
        p.put("src", src);
        p.put("units", units);
        p.put("createdAt", in.optLong("createdAt", now));
        p.put("updatedAt", now);
        return p;
    }

    static String save(Activity a, String json) {
        try {
            if (a != null) RootLink.init(a.getApplicationContext());
            JSONObject in = new JSONObject(json == null ? "{}" : json);
            JSONObject oldLib = readLib(a);
            JSONObject beforeLib = new JSONObject(oldLib.toString());
            JSONArray oldPatches = oldLib.optJSONArray("patches");
            String id = in.optString("id", "").trim();
            boolean found = false;
            JSONObject existing = null;
            if (oldPatches != null && id.length() > 0) {
                for (int i = 0; i < oldPatches.length(); i++) {
                    JSONObject p = oldPatches.optJSONObject(i);
                    if (p != null && id.equals(p.optString("id", ""))) {
                        existing = p;
                        found = true;
                        break;
                    }
                }
            }
            JSONObject patch = normalizePatch(in, found ? id : "");
            if (!found) {
                // avoid id collisions on new mods
                if (oldPatches != null) {
                    for (int i = 0; i < oldPatches.length(); i++) {
                        JSONObject p = oldPatches.optJSONObject(i);
                        if (p != null && patch.optString("id").equals(p.optString("id"))) {
                            patch.put("id", "m" + Long.toString(System.currentTimeMillis(), 36)
                                    + Integer.toString(sRng.nextInt(46656), 36));
                            break;
                        }
                    }
                }
                oldLib.put("patches", append(oldPatches, patch));
            } else {
                // keep createdAt, replace entry
                JSONArray arr = new JSONArray();
                for (int i = 0; i < oldPatches.length(); i++) {
                    JSONObject p = oldPatches.optJSONObject(i);
                    if (p != null && id.equals(p.optString("id", ""))) arr.put(patch);
                    else if (p != null) arr.put(p);
                }
                oldLib.put("patches", arr);
            }
            JSONObject newLib = oldLib;
            // write lib, clear target files for apps that lost their last active mod, recompile actives
            if (!commit(a, beforeLib, newLib)) {
                return new JSONObject().put("ok", false)
                        .put("error", "sem root para salvar a biblioteca em " + LIB).toString();
            }
            JSONObject res = new JSONObject(list(a));
            res.put("savedId", patch.optString("id"));
            return res.toString();
        } catch (Throwable t) {
            try {
                return new JSONObject().put("ok", false).put("error", String.valueOf(t)).toString();
            } catch (Throwable ignored) {
                return "{\"ok\":false,\"error\":\"mods save failed\"}";
            }
        }
    }

    private static JSONArray append(JSONArray arr, JSONObject item) {
        JSONArray out = new JSONArray();
        if (arr != null) for (int i = 0; i < arr.length(); i++) {
            JSONObject p = arr.optJSONObject(i);
            if (p != null) out.put(p);
        }
        out.put(item);
        return out;
    }

    private static JSONObject findPatch(JSONObject lib, String id) {
        JSONArray patches = lib.optJSONArray("patches");
        if (patches == null || id == null) return null;
        for (int i = 0; i < patches.length(); i++) {
            JSONObject p = patches.optJSONObject(i);
            if (p != null && id.equals(p.optString("id", ""))) return p;
        }
        return null;
    }

    static String remove(Activity a, String id) {
        try {
            if (a != null) RootLink.init(a.getApplicationContext());
            JSONObject lib = readLib(a);
            JSONArray patches = lib.optJSONArray("patches");
            if (patches == null) return list(a);
            JSONObject gone = findPatch(lib, id);
            if (gone == null) return new JSONObject().put("ok", false).put("error", "mod não encontrado").toString();
            JSONArray keep = new JSONArray();
            for (int i = 0; i < patches.length(); i++) {
                JSONObject p = patches.optJSONObject(i);
                if (p != null && !id.equals(p.optString("id", ""))) keep.put(p);
            }
            lib.put("patches", keep);
            if (!writeLib(lib)) return new JSONObject().put("ok", false).put("error", "sem root para salvar a biblioteca").toString();
            // clear compiled file for this app if it has no other active patches
            String pkg = gone.optString("pkg", "");
            boolean stillUsed = false;
            for (int i = 0; i < keep.length(); i++) {
                JSONObject p = keep.optJSONObject(i);
                if (p != null && p.optBoolean("enabled", true) && pkg.equals(p.optString("pkg", ""))) {
                    stillUsed = true;
                    break;
                }
            }
            if (!stillUsed && validPkg(pkg)) writeEmpty(pkg);
            compileAndWrite(lib);
            JSONObject res = new JSONObject(list(a));
            res.put("deleted", id);
            return res.toString();
        } catch (Throwable t) {
            try {
                return new JSONObject().put("ok", false).put("error", String.valueOf(t)).toString();
            } catch (Throwable ignored) {
                return "{\"ok\":false,\"error\":\"mods delete failed\"}";
            }
        }
    }

    static String toggle(Activity a, String id, boolean enabled) {
        try {
            if (a != null) RootLink.init(a.getApplicationContext());
            JSONObject lib = readLib(a);
            JSONObject p = findPatch(lib, id);
            if (p == null) return new JSONObject().put("ok", false).put("error", "mod não encontrado").toString();
            p.put("enabled", enabled);
            p.put("updatedAt", System.currentTimeMillis());
            if (!writeLib(lib)) return new JSONObject().put("ok", false).put("error", "sem root para salvar a biblioteca").toString();
            String pkg = p.optString("pkg", "").trim();
            if (validPkg(pkg)) {
                if (countActive(lib, pkg) == 0) writeEmpty(pkg);
                compileAndWrite(lib);
                if (enabled && a != null) {
                    try {
                        RootLink.init(a.getApplicationContext());
                        scopePkg(pkg);
                    } catch (Throwable ignored) {}
                }
            }
            return list(a);
        } catch (Throwable t) {
            try {
                return new JSONObject().put("ok", false).put("error", String.valueOf(t)).toString();
            } catch (Throwable ignored) {
                return "{\"ok\":false,\"error\":\"mods toggle failed\"}";
            }
        }
    }

    static String export(Activity a, String id) {
        try {
            JSONObject lib = readLib(a);
            if (id == null || id.length() == 0) {
                JSONObject res = new JSONObject();
                res.put("ok", true);
                res.put("text", lib.toString(2));
                return res.toString();
            }
            JSONObject p = findPatch(lib, id);
            if (p == null) return new JSONObject().put("ok", false).put("error", "mod não encontrado").toString();
            JSONObject res = new JSONObject();
            res.put("ok", true);
            res.put("text", p.toString(2));
            return res.toString();
        } catch (Throwable t) {
            try {
                return new JSONObject().put("ok", false).put("error", String.valueOf(t)).toString();
            } catch (Throwable ignored) {
                return "{\"ok\":false,\"error\":\"mods export failed\"}";
            }
        }
    }

    static String importText(Activity a, String text) {
        try {
            if (a != null) RootLink.init(a.getApplicationContext());
            if (text == null || text.trim().length() == 0) {
                return new JSONObject().put("ok", false).put("error", "json vazio").toString();
            }
            JSONObject parsed = new JSONObject(text);
            List<JSONObject> incoming = new ArrayList<JSONObject>();
            JSONArray arr = parsed.optJSONArray("patches");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject p = arr.optJSONObject(i);
                    if (p != null) incoming.add(p);
                }
            } else {
                incoming.add(parsed);
            }
            if (incoming.isEmpty()) return new JSONObject().put("ok", false).put("error", "nenhum mod no json").toString();
            JSONObject lib = readLib(a);
            JSONArray patches = lib.optJSONArray("patches");
            Set<String> ids = new HashSet<String>();
            if (patches != null) for (int i = 0; i < patches.length(); i++) {
                JSONObject p = patches.optJSONObject(i);
                if (p != null) ids.add(p.optString("id", ""));
            }
            int added = 0;
            for (JSONObject src : incoming) {
                // import as new entry, never overwrite an existing id
                JSONObject in = new JSONObject(src.toString());
                in.remove("id");
                in.remove("appLabel");
                in.remove("appIcon");
                JSONObject patch = normalizePatch(in, "");
                String id = patch.optString("id", "");
                if (ids.contains(id)) {
                    id = "m" + Long.toString(System.currentTimeMillis(), 36)
                            + Integer.toString(sRng.nextInt(46656), 36);
                    patch.put("id", id);
                }
                ids.add(id);
                patches = append(patches, patch);
                added++;
            }
            lib.put("patches", patches);
            if (!writeLib(lib)) return new JSONObject().put("ok", false).put("error", "sem root para salvar a biblioteca").toString();
            compileAndWrite(lib);
            JSONObject res = new JSONObject(list(a));
            res.put("imported", added);
            return res.toString();
        } catch (Throwable t) {
            try {
                return new JSONObject().put("ok", false).put("error", String.valueOf(t)).toString();
            } catch (Throwable ignored) {
                return "{\"ok\":false,\"error\":\"mods import failed\"}";
            }
        }
    }
}
