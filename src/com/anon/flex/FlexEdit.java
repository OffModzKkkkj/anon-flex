// [MAHI68] FlexEdit — edit-mode gate, app snapshot + auto-restore for ANON Flex.
package com.anon.flex;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class FlexEdit {
    private static final String TOOL = "/data/adb/anon_phone/tools/appedit.sh";
    private static final long DB_SNAP_MAX = 128L * 1024 * 1024;

    private static volatile String sPkg = null;
    private static volatile String sSnap = null;
    private static volatile boolean sSelf = false;
    private static volatile long sSince = 0L;

    private FlexEdit() {}

    static String shq(String s) {
        if (s == null) s = "";
        return "'" + s.replace("'", "'\\''") + "'";
    }

    private static String err(String msg) {
        try {
            JSONObject o = new JSONObject();
            o.put("ok", false);
            o.put("error", msg == null || msg.length() == 0 ? "error" : msg);
            return o.toString();
        } catch (Throwable t) {
            return "{\"ok\":false,\"error\":\"error\"}";
        }
    }

    private static String okState(boolean extra) {
        return state();
    }

    // ---- state -------------------------------------------------------------

    static synchronized String state() {
        try {
            JSONObject o = new JSONObject();
            o.put("ok", true);
            boolean on = sPkg != null;
            o.put("editing", on);
            if (on) {
                o.put("pkg", sPkg);
                o.put("snapshot", sSnap == null ? "" : sSnap);
                o.put("mode", sSelf ? "self" : "root");
                o.put("since", sSince);
            }
            return o.toString();
        } catch (Throwable t) {
            return err(String.valueOf(t));
        }
    }

    static synchronized boolean editing(String pkg) {
        return sPkg != null && sPkg.equals(pkg);
    }

    // null = allowed; JSON error string = locked
    static String gate(Activity a, String pkg) {
        String cur = FlexBridge.targetPkg(a);
        String p = (pkg == null || pkg.trim().length() == 0) ? cur : pkg.trim();
        String s = sPkg;
        if (s != null && s.equals(p)) return null;
        try {
            JSONObject o = new JSONObject();
            o.put("ok", false);
            o.put("locked", true);
            o.put("error", "modo leitura — toque em editar app para liberar alterações em " + p);
            if (s != null) o.put("editing", s);
            return o.toString();
        } catch (Throwable t) {
            return "{\"ok\":false,\"locked\":true}";
        }
    }

    // ---- begin / finish / restore -----------------------------------------

    static synchronized String begin(Activity a, String pkg) {
        if (a == null) return err("no activity");
        String cur = FlexBridge.targetPkg(a);
        String p = pkg == null ? "" : pkg.trim();
        if (p.length() == 0) p = cur;
        if (!p.matches("[A-Za-z0-9_.]+")) return err("invalid package: " + p);
        if (sPkg != null) {
            if (sPkg.equals(p)) return state();
            return err("editando " + sPkg + " — conclua ou restaure antes");
        }
        boolean self = p.equals(cur);
        String snap;
        if (self) {
            snap = snapshotSelf(a);
            if (snap == null) return err("falha ao criar snapshot local do app");
        } else {
            Payload.Result r = Payload.sh("sh " + shq(TOOL) + " snap " + shq(p), 90);
            snap = parseSnap(r.out);
            if (r.code != 0 || snap.length() == 0) {
                return err("snapshot via root falhou: " + shortErr(r));
            }
        }
        sPkg = p;
        sSnap = snap;
        sSelf = self;
        sSince = System.currentTimeMillis();
        try {
            JSONObject o = new JSONObject(state());
            o.put("ok", true);
            o.put("began", true);
            return o.toString();
        } catch (Throwable t) {
            return state();
        }
    }

    static synchronized String finish(Activity a) {
        if (sPkg == null) return state();
        String pkg = sPkg;
        String snap = sSnap;
        boolean self = sSelf;
        if (self) {
            if (snap != null) deleteTree(new File(snap));
        } else {
            Payload.sh("sh " + shq(TOOL) + " discard " + shq(pkg) + " " + shq(snap), 30);
        }
        sPkg = null;
        sSnap = null;
        sSelf = false;
        sSince = 0L;
        try {
            JSONObject o = new JSONObject();
            o.put("ok", true);
            o.put("finished", true);
            o.put("pkg", pkg);
            o.put("editing", false);
            return o.toString();
        } catch (Throwable t) {
            return "{\"ok\":true,\"finished\":true}";
        }
    }

    static synchronized String restore(Activity a) {
        if (sPkg == null) {
            try {
                JSONObject o = new JSONObject(state());
                o.put("ok", true);
                o.put("restored", false);
                o.put("note", "nada para restaurar");
                return o.toString();
            } catch (Throwable t) {
                return "{\"ok\":true,\"restored\":false}";
            }
        }
        String pkg = sPkg;
        String snap = sSnap;
        boolean self = sSelf;
        String failMsg;
        if (self) {
            failMsg = restoreSelf(a, snap);
        } else {
            Payload.Result r = Payload.sh("sh " + shq(TOOL) + " restore " + shq(pkg) + " " + shq(snap), 120);
            failMsg = r.code == 0 ? null : ("root restore falhou: " + shortErr(r));
        }
        if (failMsg != null) return err(failMsg);
        sPkg = null;
        sSnap = null;
        sSelf = false;
        sSince = 0L;
        try {
            JSONObject o = new JSONObject();
            o.put("ok", true);
            o.put("restored", true);
            o.put("pkg", pkg);
            o.put("editing", false);
            return o.toString();
        } catch (Throwable t) {
            return "{\"ok\":true,\"restored\":true}";
        }
    }

    // ---- auto-restore on failed mutation -----------------------------------

    static boolean failed(String out) {
        if (out == null || out.trim().length() == 0) return true;
        try {
            JSONObject o = new JSONObject(out);
            if (o.has("error") && !o.isNull("error")) {
                String e = o.optString("error", "");
                if (e.length() > 0) return true;
            }
            if (o.has("ok")) return !o.optBoolean("ok", false);
            return false;
        } catch (Throwable t) {
            return true;
        }
    }

    static String afterMutation(Activity a, String pkg, String out) {
        if (!failed(out)) return out;
        String target = (pkg == null || pkg.trim().length() == 0)
                ? FlexBridge.targetPkg(a) : pkg.trim();
        boolean active = sPkg != null && sPkg.equals(target);
        try {
            JSONObject o;
            try {
                o = new JSONObject(out);
            } catch (Throwable t) {
                o = new JSONObject();
                if (out != null && out.length() > 0) o.put("raw", out);
                o.put("ok", false);
                o.put("error", out == null || out.length() == 0 ? "falha" : out);
            }
            if (active) {
                String rr = restore(a);
                boolean restored = false;
                try {
                    restored = new JSONObject(rr).optBoolean("restored", false);
                } catch (Throwable ignored) {}
                o.put("auto_restored", restored);
                if (restored) o.put("restored", true);
                else o.put("restore_error", rr);
            }
            return o.toString();
        } catch (Throwable t) {
            return out;
        }
    }

    private static String parseSnap(String out) {
        if (out == null) return "";
        String[] lines = out.split("\n");
        for (int i = lines.length - 1; i >= 0; i--) {
            String ln = lines[i].trim();
            if (ln.startsWith("SNAP ")) return ln.substring(5).trim();
        }
        return "";
    }

    private static String shortErr(Payload.Result r) {
        if (r == null) return "sem resposta";
        String s = (r.out == null ? "" : r.out.trim());
        if (s.length() == 0 && r.err != null) s = r.err.trim();
        if (s.length() == 0) s = "exit " + r.code;
        if (s.length() > 240) s = s.substring(0, 240);
        return s;
    }

    // ---- self snapshot (current process app) -------------------------------

    private static String snapshotSelf(Activity a) {
        try {
            Context c = a.getApplicationContext() != null ? a.getApplicationContext() : a;
            File dataDir = new File(c.getApplicationInfo().dataDir);
            File root = new File(c.getFilesDir(), "anon-edit");
            if (!root.isDirectory() && !root.mkdirs()) return null;
            String id = "s" + System.currentTimeMillis();
            File dir = new File(root, id);
            if (!dir.mkdirs()) return null;

            JSONArray prefs = new JSONArray();
            File prefsDir = new File(dataDir, "shared_prefs");
            File[] pfiles = prefsDir.listFiles();
            if (pfiles != null) {
                List<File> list = new ArrayList<File>();
                for (File f : pfiles) if (f != null && f.isFile()) list.add(f);
                Collections.sort(list, new java.util.Comparator<File>() {
                    public int compare(File x, File y) {
                        return x.getName().compareToIgnoreCase(y.getName());
                    }
                });
                for (File f : list) {
                    String fn = f.getName();
                    if (!fn.endsWith(".xml")) continue;
                    String name = fn.substring(0, fn.length() - 4);
                    if (!name.matches("[A-Za-z0-9_.-]+")) continue;
                    JSONObject po = new JSONObject();
                    po.put("name", name);
                    JSONArray ents = new JSONArray();
                    try {
                        SharedPreferences sp = c.getSharedPreferences(name, Context.MODE_PRIVATE);
                        Map<String, ?> all = sp.getAll();
                        List<String> keys = new ArrayList<String>(all.keySet());
                        Collections.sort(keys);
                        for (String k : keys) {
                            Object v = all.get(k);
                            JSONObject e = new JSONObject();
                            e.put("k", k);
                            if (v instanceof Boolean) {
                                e.put("t", "bool");
                                e.put("v", (Boolean) v);
                            } else if (v instanceof Integer) {
                                e.put("t", "int");
                                e.put("v", (Integer) v);
                            } else if (v instanceof Long) {
                                e.put("t", "long");
                                e.put("v", (Long) v);
                            } else if (v instanceof Float) {
                                e.put("t", "float");
                                e.put("v", (Float) v);
                            } else if (v instanceof Set) {
                                e.put("t", "set");
                                JSONArray sa = new JSONArray();
                                for (Object x : (Set<?>) v) sa.put(String.valueOf(x));
                                e.put("v", sa);
                            } else {
                                e.put("t", "string");
                                e.put("v", String.valueOf(v));
                            }
                            ents.put(e);
                        }
                    } catch (Throwable t) {
                        po.put("error", String.valueOf(t));
                    }
                    po.put("entries", ents);
                    prefs.put(po);
                }
            }
            writeText(new File(dir, "prefs.json"), prefs.toString());

            File dbs = new File(dataDir, "databases");
            JSONObject meta = new JSONObject();
            if (dbs.isDirectory()) {
                long total = dirSize(dbs);
                if (total <= DB_SNAP_MAX) copyDir(dbs, new File(dir, "databases"));
                else meta.put("databases_skipped", true);
            }
            writeText(new File(dir, "meta.json"), meta.toString());
            return dir.getAbsolutePath();
        } catch (Throwable t) {
            return null;
        }
    }

    // returns null on success, error text otherwise
    private static String restoreSelf(Activity a, String snapPath) {
        try {
            if (a == null) return "no activity";
            if (snapPath == null) return "snapshot ausente";
            Context c = a.getApplicationContext() != null ? a.getApplicationContext() : a;
            File dataDir = new File(c.getApplicationInfo().dataDir);
            File dir = new File(snapPath);
            if (!dir.isDirectory()) return "snapshot ausente: " + snapPath;
            JSONArray prefs = new JSONArray(readText(new File(dir, "prefs.json")));
            Set<String> names = new HashSet<String>();
            for (int i = 0; i < prefs.length(); i++) {
                JSONObject po = prefs.optJSONObject(i);
                if (po != null) names.add(po.optString("name"));
            }
            // clear prefs files created during the edit that are not in the snapshot
            File prefsDir = new File(dataDir, "shared_prefs");
            File[] cur = prefsDir.listFiles();
            if (cur != null) {
                for (File f : cur) {
                    if (f == null || !f.isFile()) continue;
                    String fn = f.getName();
                    if (!fn.endsWith(".xml")) continue;
                    String nm = fn.substring(0, fn.length() - 4);
                    if (names.contains(nm)) continue;
                    if (!nm.matches("[A-Za-z0-9_.-]+")) continue;
                    try {
                        SharedPreferences.Editor ed = c.getSharedPreferences(nm, Context.MODE_PRIVATE).edit();
                        ed.clear().commit();
                    } catch (Throwable ignored) {}
                    f.delete();
                }
            }
            // restore prefs values (also updates the in-process cache)
            for (int i = 0; i < prefs.length(); i++) {
                JSONObject po = prefs.optJSONObject(i);
                if (po == null) continue;
                String name = po.optString("name");
                if (!name.matches("[A-Za-z0-9_.-]+")) continue;
                SharedPreferences.Editor ed = c.getSharedPreferences(name, Context.MODE_PRIVATE).edit();
                ed.clear();
                JSONArray ents = po.optJSONArray("entries");
                if (ents != null) {
                    for (int j = 0; j < ents.length(); j++) {
                        JSONObject e = ents.optJSONObject(j);
                        if (e == null) continue;
                        String k = e.optString("k", "");
                        if (k.length() == 0) continue;
                        String t = e.optString("t", "string");
                        if ("bool".equals(t)) ed.putBoolean(k, e.optBoolean("v", false));
                        else if ("int".equals(t)) ed.putInt(k, e.optInt("v", 0));
                        else if ("long".equals(t)) ed.putLong(k, e.optLong("v", 0L));
                        else if ("float".equals(t)) ed.putFloat(k, (float) e.optDouble("v", 0d));
                        else if ("set".equals(t)) {
                            HashSet<String> set = new HashSet<String>();
                            JSONArray sa = e.optJSONArray("v");
                            if (sa != null) for (int s = 0; s < sa.length(); s++) set.add(sa.optString(s));
                            ed.putStringSet(k, set);
                        } else {
                            ed.putString(k, e.optString("v", ""));
                        }
                    }
                }
                ed.commit();
            }
            // restore databases
            File dbsSnap = new File(dir, "databases");
            if (dbsSnap.isDirectory()) {
                File dbsCur = new File(dataDir, "databases");
                deleteTree(dbsCur);
                copyDir(dbsSnap, dbsCur);
            }
            deleteTree(dir);
            return null;
        } catch (Throwable t) {
            return String.valueOf(t);
        }
    }

    // ---- file helpers ------------------------------------------------------

    private static void copyDir(File src, File dst) throws Exception {
        if (src == null || !src.isDirectory()) return;
        if (!dst.isDirectory() && !dst.mkdirs()) throw new Exception("mkdir " + dst);
        File[] cs = src.listFiles();
        if (cs == null) return;
        for (File ch : cs) {
            if (ch == null) continue;
            File to = new File(dst, ch.getName());
            if (ch.isDirectory()) copyDir(ch, to);
            else if (ch.isFile()) copyFile(ch, to);
        }
    }

    private static void copyFile(File src, File dst) throws Exception {
        FileInputStream in = new FileInputStream(src);
        try {
            FileOutputStream out = new FileOutputStream(dst);
            try {
                byte[] buf = new byte[32768];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                out.flush();
            } finally {
                out.close();
            }
        } finally {
            in.close();
        }
    }

    private static void deleteTree(File f) {
        try {
            if (f == null || !f.exists()) return;
            if (f.isDirectory()) {
                File[] cs = f.listFiles();
                if (cs != null) for (File c : cs) deleteTree(c);
            }
            f.delete();
        } catch (Throwable ignored) {}
    }

    private static long dirSize(File f) {
        try {
            if (f == null || !f.exists()) return 0L;
            if (f.isFile()) return f.length();
            long n = 0L;
            File[] cs = f.listFiles();
            if (cs != null) for (File c : cs) n += dirSize(c);
            return n;
        } catch (Throwable t) {
            return 0L;
        }
    }

    private static String readText(File f) {
        if (f == null || !f.isFile()) return "[]";
        FileInputStream in = null;
        try {
            in = new FileInputStream(f);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            return new String(bos.toByteArray(), "UTF-8");
        } catch (Throwable t) {
            return "[]";
        } finally {
            if (in != null) try { in.close(); } catch (Throwable ignored) {}
        }
    }

    private static void writeText(File f, String text) throws Exception {
        FileOutputStream out = new FileOutputStream(f);
        try {
            out.write((text == null ? "" : text).getBytes("UTF-8"));
            out.flush();
        } finally {
            out.close();
        }
    }
}
