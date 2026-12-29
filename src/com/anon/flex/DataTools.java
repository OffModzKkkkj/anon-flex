// [MAHI68] DataTools — shared prefs, sandbox files, sqlite, logcat, system info.
package com.anon.flex;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.os.Build;
import android.os.Process;
import android.util.DisplayMetrics;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class DataTools {
    private DataTools() {}

    private static Context ctx(Activity a) {
        return a.getApplicationContext() != null ? a.getApplicationContext() : a;
    }

    private static int clamp(int v, int lo, int hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    private static List<File> roots(Context c) {
        List<File> out = new ArrayList<File>();
        try {
            out.add(new File(c.getApplicationInfo().dataDir));
        } catch (Throwable ignored) {}
        try {
            File ext = c.getExternalFilesDir(null);
            if (ext != null) out.add(ext);
        } catch (Throwable ignored) {}
        return out;
    }

    private static File resolveSandbox(Context c, String path) throws IOException {
        String p = path == null ? "" : path.trim();
        File data = new File(c.getApplicationInfo().dataDir);
        File f;
        if (p.length() == 0 || p.equals(".") || p.equals("/")) {
            f = data;
        } else if (p.startsWith("/")) {
            f = new File(p);
        } else {
            f = new File(data, p);
        }
        String can = f.getCanonicalPath();
        for (File r : roots(c)) {
            String rc = r.getCanonicalPath();
            if (can.equals(rc) || can.startsWith(rc + File.separator)) return new File(can);
        }
        throw new SecurityException("path outside app sandbox");
    }

    private static String displayPath(Context c, File f) {
        try {
            String data = new File(c.getApplicationInfo().dataDir).getCanonicalPath();
            String can = f.getCanonicalPath();
            if (can.equals(data)) return "";
            if (can.startsWith(data + File.separator)) return can.substring(data.length() + 1);
            return can;
        } catch (Throwable t) {
            return f.getAbsolutePath();
        }
    }

    private static JSONArray sortedKeys(Map<String, ?> all) {
        List<String> keys = new ArrayList<String>(all.keySet());
        Collections.sort(keys);
        JSONArray arr = new JSONArray();
        for (String k : keys) arr.put(k);
        return arr;
    }

    static String prefsList(Activity a) {
        try {
            Context c = ctx(a);
            JSONArray files = new JSONArray();
            File dir = new File(c.getApplicationInfo().dataDir, "shared_prefs");
            File[] fl = dir.listFiles();
            if (fl != null) {
                List<File> list = new ArrayList<File>(Arrays.asList(fl));
                Collections.sort(list, new Comparator<File>() {
                    public int compare(File x, File y) {
                        return x.getName().compareToIgnoreCase(y.getName());
                    }
                });
                for (File f : list) {
                    String fn = f.getName();
                    if (!fn.endsWith(".xml")) continue;
                    String name = fn.substring(0, fn.length() - 4);
                    JSONObject fileObj = new JSONObject();
                    fileObj.put("name", name);
                    JSONArray entries = new JSONArray();
                    try {
                        SharedPreferences sp = c.getSharedPreferences(name, Context.MODE_PRIVATE);
                        Map<String, ?> all = sp.getAll();
                        for (String k : new ArrayList<String>(all.keySet())) {
                            Object v = all.get(k);
                            JSONObject e = new JSONObject();
                            e.put("k", k);
                            if (v instanceof Boolean) {
                                e.put("t", "bool");
                                e.put("v", String.valueOf(v));
                            } else if (v instanceof Integer) {
                                e.put("t", "int");
                                e.put("v", String.valueOf(v));
                            } else if (v instanceof Long) {
                                e.put("t", "long");
                                e.put("v", String.valueOf(v));
                            } else if (v instanceof Float) {
                                e.put("t", "float");
                                e.put("v", String.valueOf(v));
                            } else if (v instanceof Set) {
                                e.put("t", "set");
                                StringBuilder sb = new StringBuilder();
                                for (Object o : (Set<?>) v) {
                                    if (sb.length() > 0) sb.append(", ");
                                    sb.append(String.valueOf(o));
                                }
                                e.put("v", sb.toString());
                            } else {
                                e.put("t", "string");
                                String sv = String.valueOf(v);
                                if (sv.length() > 500) sv = sv.substring(0, 500) + "...";
                                e.put("v", sv);
                            }
                            entries.put(e);
                        }
                    } catch (Throwable t) {
                        fileObj.put("error", String.valueOf(t));
                    }
                    // keep entries ordered by key
                    JSONArray sorted = new JSONArray();
                    List<Integer> idx = new ArrayList<Integer>();
                    for (int i = 0; i < entries.length(); i++) idx.add(i);
                    final JSONArray ents = entries;
                    Collections.sort(idx, new Comparator<Integer>() {
                        public int compare(Integer x, Integer y) {
                            String kx = ents.optJSONObject(x).optString("k");
                            String ky = ents.optJSONObject(y).optString("k");
                            return kx.compareToIgnoreCase(ky);
                        }
                    });
                    for (int i : idx) sorted.put(entries.get(i));
                    fileObj.put("entries", sorted);
                    files.put(fileObj);
                }
            }
            JSONObject out = new JSONObject();
            out.put("dir", dir.getAbsolutePath());
            out.put("files", files);
            return out.toString();
        } catch (Throwable t) {
            try {
                return new JSONObject().put("error", String.valueOf(t)).toString();
            } catch (Throwable ignored) {
                return "{\"error\":\"prefs failed\"}";
            }
        }
    }

    static String prefSet(Activity a, String name, String key, String type, String value) {
        try {
            Context c = ctx(a);
            if (name == null || !name.matches("[A-Za-z0-9_.-]+")) {
                return "{\"ok\":false,\"error\":\"invalid prefs name\"}";
            }
            if (key == null || key.length() == 0) {
                return "{\"ok\":false,\"error\":\"empty key\"}";
            }
            SharedPreferences.Editor ed = c.getSharedPreferences(name, Context.MODE_PRIVATE).edit();
            String t = type == null ? "string" : type.trim();
            if ("remove".equals(t)) {
                ed.remove(key);
            } else if ("bool".equals(t) || "boolean".equals(t)) {
                ed.putBoolean(key, "true".equalsIgnoreCase(value) || "1".equals(value));
            } else if ("int".equals(t)) {
                ed.putInt(key, Integer.parseInt(value == null ? "0" : value.trim()));
            } else if ("long".equals(t)) {
                ed.putLong(key, Long.parseLong(value == null ? "0" : value.trim()));
            } else if ("float".equals(t)) {
                ed.putFloat(key, Float.parseFloat(value == null ? "0" : value.trim()));
            } else {
                ed.putString(key, value == null ? "" : value);
            }
            boolean ok = ed.commit();
            return new JSONObject().put("ok", ok).toString();
        } catch (Throwable t) {
            try {
                return new JSONObject().put("ok", false).put("error", String.valueOf(t)).toString();
            } catch (Throwable ignored) {
                return "{\"ok\":false}";
            }
        }
    }

    static String filesList(Activity a, String path) {
        try {
            Context c = ctx(a);
            File f = resolveSandbox(c, path);
            JSONObject out = new JSONObject();
            out.put("root", new File(c.getApplicationInfo().dataDir).getAbsolutePath());
            out.put("path", displayPath(c, f));
            out.put("abs", f.getAbsolutePath());
            if (!f.exists()) {
                out.put("error", "not found");
                out.put("entries", new JSONArray());
                return out.toString();
            }
            if (!f.isDirectory()) {
                out.put("error", "not a directory");
                out.put("entries", new JSONArray());
                return out.toString();
            }
            File[] fl = f.listFiles();
            JSONArray entries = new JSONArray();
            boolean truncated = false;
            if (fl != null) {
                List<File> list = new ArrayList<File>(Arrays.asList(fl));
                Collections.sort(list, new Comparator<File>() {
                    public int compare(File x, File y) {
                        boolean dx = x.isDirectory();
                        boolean dy = y.isDirectory();
                        if (dx != dy) return dx ? -1 : 1;
                        return x.getName().compareToIgnoreCase(y.getName());
                    }
                });
                int n = 0;
                for (File ch : list) {
                    if (n >= 500) {
                        truncated = true;
                        break;
                    }
                    JSONObject e = new JSONObject();
                    e.put("name", ch.getName());
                    e.put("dir", ch.isDirectory());
                    e.put("size", ch.isDirectory() ? 0L : ch.length());
                    e.put("path", displayPath(c, ch));
                    entries.put(e);
                    n++;
                }
            }
            out.put("entries", entries);
            out.put("truncated", truncated);
            return out.toString();
        } catch (Throwable t) {
            try {
                return new JSONObject().put("error", String.valueOf(t)).put("entries", new JSONArray()).toString();
            } catch (Throwable ignored) {
                return "{\"error\":\"files failed\"}";
            }
        }
    }

    static String fileRead(Activity a, String path, int max) {
        try {
            Context c = ctx(a);
            File f = resolveSandbox(c, path);
            if (!f.exists()) return new JSONObject().put("error", "not found").toString();
            if (f.isDirectory()) return new JSONObject().put("error", "is a directory").toString();
            int cap = clamp(max, 256, 262144);
            long len = f.length();
            FileInputStream in = new FileInputStream(f);
            byte[] buf = new byte[(int) Math.min(len, cap)];
            int off = 0;
            try {
                while (off < buf.length) {
                    int n = in.read(buf, off, buf.length - off);
                    if (n <= 0) break;
                    off += n;
                }
            } finally {
                in.close();
            }
            boolean bin = false;
            int zeros = 0;
            for (int i = 0; i < off; i++) {
                if (buf[i] == 0) {
                    zeros++;
                    if (zeros > off / 100 + 2) {
                        bin = true;
                        break;
                    }
                }
            }
            boolean isSqlite = off >= 16 && buf[0] == 'S' && buf[1] == 'Q' && buf[2] == 'L' && buf[3] == 'i'
                    && buf[4] == 't' && buf[5] == 'e' && buf[6] == ' ' && buf[7] == 'f'
                    && buf[8] == 'o' && buf[9] == 'r' && buf[10] == 'm' && buf[11] == 'a'
                    && buf[12] == 't' && buf[13] == ' ' && buf[14] == '3' && buf[15] == 0;
            JSONObject out = new JSONObject();
            out.put("path", displayPath(c, f));
            out.put("abs", f.getAbsolutePath());
            out.put("size", len);
            out.put("truncated", len > off);
            out.put("bin", bin);
            out.put("sqlite", isSqlite);
            if (bin) {
                int n = Math.min(off, 4096);
                StringBuilder sb = new StringBuilder(n * 3);
                for (int i = 0; i < n; i += 16) {
                    sb.append(String.format("%06x  ", i));
                    for (int j = 0; j < 16 && i + j < n; j++) {
                        sb.append(String.format("%02x ", buf[i + j] & 0xff));
                    }
                    sb.append('\n');
                }
                out.put("text", sb.toString());
            } else {
                out.put("text", new String(buf, 0, off, "UTF-8"));
            }
            return out.toString();
        } catch (Throwable t) {
            try {
                return new JSONObject().put("error", String.valueOf(t)).toString();
            } catch (Throwable ignored) {
                return "{\"error\":\"read failed\"}";
            }
        }
    }

    private static boolean safeDbName(String db) {
        return db != null && db.matches("[A-Za-z0-9_.-]+");
    }

    static String dbList(Activity a) {
        try {
            Context c = ctx(a);
            File dir = new File(c.getApplicationInfo().dataDir, "databases");
            JSONArray arr = new JSONArray();
            File[] fl = dir.listFiles();
            if (fl != null) {
                List<File> list = new ArrayList<File>(Arrays.asList(fl));
                Collections.sort(list, new Comparator<File>() {
                    public int compare(File x, File y) {
                        return x.getName().compareToIgnoreCase(y.getName());
                    }
                });
                for (File f : list) {
                    String n = f.getName();
                    if (f.isDirectory()) continue;
                    if (n.endsWith("-wal") || n.endsWith("-shm") || n.endsWith("-journal") || n.endsWith("-uid"))
                        continue;
                    JSONObject o = new JSONObject();
                    o.put("name", n);
                    o.put("size", f.length());
                    arr.put(o);
                }
            }
            JSONObject out = new JSONObject();
            out.put("dir", dir.getAbsolutePath());
            out.put("dbs", arr);
            return out.toString();
        } catch (Throwable t) {
            try {
                return new JSONObject().put("error", String.valueOf(t)).toString();
            } catch (Throwable ignored) {
                return "{\"error\":\"db list failed\"}";
            }
        }
    }

    static String dbApps(Activity a, String filter) {
        try {
            String f = filter == null ? "" : filter.trim().toLowerCase();
            // ls -ln num processo so: rapido (0.2s); filtra regular + nao-junk, parseia no Java
            String cmd = "ls -ln /data/user/0/*/databases/* 2>/dev/null | grep -E '^-' | grep -vE -- '-(wal|shm|journal|uid)$'";
            Payload.Result r = Payload.sh(cmd, 25);
            JSONArray arr = new JSONArray();
            if (r != null && r.out != null) {
                String[] lines = r.out.split("\n");
                for (int i = 0; i < lines.length && arr.length() < 1200; i++) {
                    String ln = lines[i].trim();
                    int pi = ln.indexOf("/data/user/");
                    if (pi <= 0) continue;
                    String meta = ln.substring(0, pi).trim();
                    String[] cols = meta.split("\\s+");
                    if (cols.length < 5) continue;
                    long size = 0L;
                    try { size = Long.parseLong(cols[4]); } catch (Throwable ignored) {}
                    String path = ln.substring(pi).trim();
                    int dbi = path.indexOf("/databases/");
                    if (dbi < 0) continue;
                    String pkg = path.substring(0, dbi);
                    int slash = pkg.lastIndexOf('/');
                    if (slash >= 0) pkg = pkg.substring(slash + 1);
                    String name = path.substring(dbi + "/databases/".length());
                    if (name.indexOf('/') >= 0) continue;
                    if (f.length() > 0
                            && pkg.toLowerCase().indexOf(f) < 0
                            && name.toLowerCase().indexOf(f) < 0) continue;
                    JSONObject o = new JSONObject();
                    o.put("pkg", pkg);
                    o.put("name", name);
                    o.put("size", size);
                    o.put("path", path);
                    arr.put(o);
                }
            }
            JSONObject out = new JSONObject();
            out.put("ok", true);
            out.put("dbs", arr);
            out.put("count", arr.length());
            return out.toString();
        } catch (Throwable t) {
            try { return new JSONObject().put("error", String.valueOf(t)).toString(); } catch (Throwable ignored) { return "{\"error\":\"db apps failed\"}"; }
        }
    }

    static String dbTables(Activity a, String db) {
        if (!safeDbName(db)) return "{\"error\":\"invalid db name\"}";
        SQLiteDatabase d = null;
        Cursor cur = null;
        try {
            Context c = ctx(a);
            File f = c.getDatabasePath(db);
            if (f == null || !f.exists()) return new JSONObject().put("error", "db not found").toString();
            d = SQLiteDatabase.openDatabase(f.getAbsolutePath(), null, SQLiteDatabase.OPEN_READONLY);
            cur = d.rawQuery("SELECT name,type FROM sqlite_master WHERE type IN ('table','view') AND name NOT LIKE 'sqlite_%' ORDER BY name", null);
            JSONArray arr = new JSONArray();
            while (cur.moveToNext()) {
                JSONObject o = new JSONObject();
                o.put("name", cur.getString(0));
                o.put("type", cur.getString(1));
                arr.put(o);
            }
            JSONObject out = new JSONObject();
            out.put("db", db);
            out.put("tables", arr);
            return out.toString();
        } catch (Throwable t) {
            try {
                return new JSONObject().put("error", String.valueOf(t)).toString();
            } catch (Throwable ignored) {
                return "{\"error\":\"db tables failed\"}";
            }
        } finally {
            try {
                if (cur != null) cur.close();
            } catch (Throwable ignored) {}
            try {
                if (d != null) d.close();
            } catch (Throwable ignored) {}
        }
    }

    static String dbQuery(Activity a, String db, String table, int limit) {
        if (!safeDbName(db)) return "{\"error\":\"invalid db name\"}";
        if (table == null || table.length() == 0) return "{\"error\":\"empty table\"}";
        int lim = clamp(limit, 1, 500);
        SQLiteDatabase d = null;
        Cursor cur = null;
        try {
            Context c = ctx(a);
            File f = c.getDatabasePath(db);
            if (f == null || !f.exists()) return new JSONObject().put("error", "db not found").toString();
            d = SQLiteDatabase.openDatabase(f.getAbsolutePath(), null, SQLiteDatabase.OPEN_READONLY);
            String quoted = table.replace("\"", "\"\"");
            Cursor check = d.rawQuery("SELECT name FROM sqlite_master WHERE type IN ('table','view') AND name = ?", new String[]{table});
            boolean exists = check != null && check.moveToFirst();
            if (check != null) check.close();
            if (!exists) return new JSONObject().put("error", "table not found").toString();
            cur = d.rawQuery("SELECT * FROM \"" + quoted + "\" LIMIT " + lim, null);
            JSONArray cols = new JSONArray();
            String[] names = cur.getColumnNames();
            for (String n : names) cols.put(n);
            JSONArray rows = new JSONArray();
            int rowsOut = 0;
            while (cur.moveToNext() && rowsOut < lim) {
                JSONArray row = new JSONArray();
                for (int i = 0; i < names.length; i++) {
                    int type = cur.getType(i);
                    if (type == Cursor.FIELD_TYPE_NULL) {
                        row.put(JSONObject.NULL);
                    } else if (type == Cursor.FIELD_TYPE_INTEGER) {
                        row.put(cur.getLong(i));
                    } else if (type == Cursor.FIELD_TYPE_FLOAT) {
                        row.put(cur.getDouble(i));
                    } else if (type == Cursor.FIELD_TYPE_BLOB) {
                        byte[] b = cur.getBlob(i);
                        row.put("[blob " + (b == null ? 0 : b.length) + "]");
                    } else {
                        String s = cur.getString(i);
                        if (s != null && s.length() > 240) s = s.substring(0, 240) + "...";
                        row.put(s == null ? JSONObject.NULL : s);
                    }
                }
                rows.put(row);
                rowsOut++;
            }
            JSONObject out = new JSONObject();
            out.put("db", db);
            out.put("table", table);
            out.put("columns", cols);
            out.put("rows", rows);
            out.put("count", rowsOut);
            out.put("limit", lim);
            return out.toString();
        } catch (Throwable t) {
            try {
                return new JSONObject().put("error", String.valueOf(t)).toString();
            } catch (Throwable ignored) {
                return "{\"error\":\"db query failed\"}";
            }
        } finally {
            try {
                if (cur != null) cur.close();
            } catch (Throwable ignored) {}
            try {
                if (d != null) d.close();
            } catch (Throwable ignored) {}
        }
    }

    // ---- sqlite por caminho (root via sqlite3 CLI): ler, gravar, schema, backup, export ----
    private static String sqResolve(Activity a, String db) {
        if (db == null) return null;
        String p = db.trim();
        if (p.length() == 0) return null;
        if (p.startsWith("/")) return p;
        if (!safeDbName(p)) return null;
        try {
            return ctx(a).getDatabasePath(p).getAbsolutePath();
        } catch (Throwable t) {
            return null;
        }
    }

    private static String sqChar(byte b) {
        return "0123456789abcdef".charAt((b >> 4) & 0xf) + "" + "0123456789abcdef".charAt(b & 0xf);
    }

    private static String sqB64(String s) {
        try {
            return android.util.Base64.encodeToString(s.getBytes("UTF-8"), android.util.Base64.NO_WRAP);
        } catch (Throwable t) {
            return "";
        }
    }

    private static String sqCmd(String path, String rest) {
        return "B=/data/adb/anon_phone/tools/bin/sqlite3; [ -x \"$B\" ] || B=sqlite3; "
                + "[ -f " + shq(path) + " ] || { echo '__NOFILE__'; exit 9; }; " + rest;
    }

    private static String shq(String s) {
        return "'" + (s == null ? "" : s.replace("'", "'\\''")) + "'";
    }

    private static List<String[]> parseCsv(String text) {
        List<String[]> out = new ArrayList<String[]>();
        if (text == null) return out;
        List<String> row = new ArrayList<String>();
        StringBuilder cur = new StringBuilder();
        boolean q = false;
        int i = 0;
        while (i < text.length()) {
            char c = text.charAt(i);
            if (q) {
                if (c == '"') {
                    if (i + 1 < text.length() && text.charAt(i + 1) == '"') { cur.append('"'); i += 2; continue; }
                    q = false; i++; continue;
                }
                cur.append(c); i++; continue;
            }
            if (c == '"') { q = true; i++; continue; }
            if (c == ',') { row.add(cur.toString()); cur.setLength(0); i++; continue; }
            if (c == '\n') {
                row.add(cur.toString()); cur.setLength(0);
                out.add(row.toArray(new String[0])); row.clear(); i++; continue;
            }
            if (c == '\r') { i++; continue; }
            cur.append(c); i++;
        }
        if (cur.length() > 0 || row.size() > 0) { row.add(cur.toString()); out.add(row.toArray(new String[0])); }
        return out;
    }

    static String dbPathTables(Activity a, String db) {
        JSONObject out = new JSONObject();
        try {
            String path = sqResolve(a, db);
            if (path == null) return out.put("error", "caminho/db inválido").toString();
            String sql = "SELECT name,type FROM sqlite_master WHERE type IN ('table','view') AND name NOT LIKE 'sqlite_%' ORDER BY name;";
            Payload.Result r = Payload.sh(sqCmd(path, "\"$B\" -csv -header " + shq(path) + " " + shq(sql)), 20);
            if (r == null) return out.put("error", "sem root").toString();
            String txt = r.out.trim();
            if (txt.indexOf("__NOFILE__") >= 0) return out.put("error", "db não encontrado").toString();
            if (r.code != 0 && txt.length() == 0) return out.put("error", r.err.trim().length() > 0 ? r.err.trim() : "sqlite falhou").toString();
            List<String[]> rows = parseCsv(txt);
            JSONArray arr = new JSONArray();
            for (int i = 1; i < rows.size(); i++) {
                String[] c = rows.get(i);
                if (c.length < 2) continue;
                JSONObject o = new JSONObject();
                o.put("name", c[0]);
                o.put("type", c[1]);
                arr.put(o);
            }
            out.put("ok", true);
            out.put("db", db);
            out.put("path", path);
            out.put("tables", arr);
            return out.toString();
        } catch (Throwable t) {
            try { return new JSONObject().put("error", String.valueOf(t)).toString(); } catch (Throwable ignored) { return "{\"error\":\"db tables failed\"}"; }
        }
    }

    static String dbQuerySql(Activity a, String db, String sql, int limit) {
        JSONObject out = new JSONObject();
        try {
            String path = sqResolve(a, db);
            if (path == null) return out.put("error", "caminho/db inválido").toString();
            String q = sql == null ? "" : sql.trim();
            while (q.endsWith(";")) q = q.substring(0, q.length() - 1).trim();
            if (q.length() == 0) return out.put("error", "sql vazio").toString();
            int lim = clamp(limit, 1, 500);
            Payload.Result r = Payload.sh(sqCmd(path, "\"$B\" -csv -header " + shq(path) + " " + shq(q)), 30);
            if (r == null) return out.put("error", "sem root").toString();
            String txt = r.out.trim();
            if (txt.indexOf("__NOFILE__") >= 0) return out.put("error", "db não encontrado").toString();
            if (r.code != 0) {
                String e = r.err.trim().length() > 0 ? r.err.trim() : txt;
                if (e.length() == 0) e = "sqlite rc=" + r.code;
                return out.put("error", e).toString();
            }
            List<String[]> all = parseCsv(txt);
            JSONArray cols = new JSONArray();
            JSONArray rows = new JSONArray();
            if (all.size() > 0) {
                String[] hdr = all.get(0);
                for (int i = 0; i < hdr.length; i++) cols.put(hdr[i]);
                int n = 0;
                for (int i = 1; i < all.size() && n < lim; i++, n++) {
                    String[] c = all.get(i);
                    JSONArray row = new JSONArray();
                    for (int j = 0; j < hdr.length; j++) {
                        if (j >= c.length) row.put(JSONObject.NULL);
                        else if (c[j].equals("")) row.put("");
                        else row.put(c[j].length() > 400 ? c[j].substring(0, 400) + "..." : c[j]);
                    }
                    rows.put(row);
                }
            }
            out.put("ok", true);
            out.put("db", db);
            out.put("path", path);
            out.put("columns", cols);
            out.put("rows", rows);
            out.put("count", rows.length());
            out.put("limit", lim);
            out.put("sql", q);
            return out.toString();
        } catch (Throwable t) {
            try { return new JSONObject().put("error", String.valueOf(t)).toString(); } catch (Throwable ignored) { return "{\"error\":\"db query failed\"}"; }
        }
    }

    static String dbSchema(Activity a, String db) {
        JSONObject out = new JSONObject();
        try {
            String path = sqResolve(a, db);
            if (path == null) return out.put("error", "caminho/db inválido").toString();
            Payload.Result r = Payload.sh(sqCmd(path, "\"$B\" " + shq(path) + " " + shq(".schema")), 20);
            if (r == null) return out.put("error", "sem root").toString();
            String schema = r.out;
            if (schema.indexOf("__NOFILE__") >= 0) return out.put("error", "db não encontrado").toString();
            out.put("ok", true);
            out.put("db", db);
            out.put("path", path);
            out.put("schema", schema);
            return out.toString();
        } catch (Throwable t) {
            try { return new JSONObject().put("error", String.valueOf(t)).toString(); } catch (Throwable ignored) { return "{\"error\":\"schema failed\"}"; }
        }
    }

    static String dbExecSql(Activity a, String db, String sql) {
        JSONObject out = new JSONObject();
        try {
            String path = sqResolve(a, db);
            if (path == null) return out.put("error", "caminho/db inválido").toString();
            String q = sql == null ? "" : sql.trim();
            if (q.length() == 0) return out.put("error", "sql vazio").toString();
            String ts = String.valueOf(System.currentTimeMillis());
            String b64 = sqB64(q);
            if (b64.length() == 0) return out.put("error", "sql inválido").toString();
            String cmd = "B=/data/adb/anon_phone/tools/bin/sqlite3; [ -x \"$B\" ] || B=sqlite3; "
                    + "[ -f " + shq(path) + " ] || { echo '__NOFILE__'; exit 9; }; "
                    + "cp " + shq(path) + " " + shq(path + ".anonbak." + ts) + " 2>/dev/null; "
                    + "printf '%s' " + shq(b64) + " | base64 -d | \"$B\" " + shq(path);
            Payload.Result r = Payload.sh(cmd, 40);
            if (r == null) return out.put("error", "sem root").toString();
            String o = r.out.trim();
            if (o.indexOf("__NOFILE__") >= 0) return out.put("error", "db não encontrado").toString();
            out.put("ok", r.code == 0);
            out.put("db", db);
            out.put("path", path);
            out.put("backup", path + ".anonbak." + ts);
            out.put("out", o);
            out.put("err", r.err.trim());
            if (r.code != 0) out.put("error", r.err.trim().length() > 0 ? r.err.trim() : "sqlite rc=" + r.code);
            return out.toString();
        } catch (Throwable t) {
            try { return new JSONObject().put("error", String.valueOf(t)).toString(); } catch (Throwable ignored) { return "{\"error\":\"exec failed\"}"; }
        }
    }

    static String dbBackup(Activity a, String db) {
        JSONObject out = new JSONObject();
        try {
            String path = sqResolve(a, db);
            if (path == null) return out.put("error", "caminho/db inválido").toString();
            String ts = String.valueOf(System.currentTimeMillis());
            String dst = "/sdcard/Download/MTK/" + new File(path).getName() + ".bak." + ts;
            Payload.Result r = Payload.sh("[ -f " + shq(path) + " ] || { echo '__NOFILE__'; exit 9; }; cp " + shq(path) + " " + shq(dst) + " && chmod 644 " + shq(dst), 20);
            if (r == null) return out.put("error", "sem root").toString();
            String o = r.out.trim();
            if (o.indexOf("__NOFILE__") >= 0) return out.put("error", "db não encontrado").toString();
            out.put("ok", r.code == 0);
            out.put("src", path);
            out.put("backup", dst);
            if (r.code != 0) out.put("error", r.err.trim().length() > 0 ? r.err.trim() : "copia falhou");
            return out.toString();
        } catch (Throwable t) {
            try { return new JSONObject().put("error", String.valueOf(t)).toString(); } catch (Throwable ignored) { return "{\"error\":\"backup failed\"}"; }
        }
    }

    static String dbExport(Activity a, String db, String sql, String format, String name) {
        JSONObject out = new JSONObject();
        try {
            String path = sqResolve(a, db);
            if (path == null) return out.put("error", "caminho/db inválido").toString();
            String q = sql == null ? "" : sql.trim();
            while (q.endsWith(";")) q = q.substring(0, q.length() - 1).trim();
            if (q.length() == 0) return out.put("error", "sql vazio").toString();
            String fmt = "json".equalsIgnoreCase(format) ? "json" : "csv";
            String safe = (name == null || name.length() == 0 ? "export" : name).replaceAll("[^A-Za-z0-9_.-]", "_");
            String dst = "/sdcard/Download/MTK/" + safe + "." + fmt;
            String rest;
            if (fmt.equals("json")) {
                String js = "SELECT '" + "x" + "';"; // unused placeholder to keep quoting simple
                String sqlish = "SELECT json_group_array(json_object(" + "1" + "));"; // sqlite 3.24 lacks json1 maybe; fallback below
                // export as CSV-compatible then convert? simples: cut/awk nao confiavel; usa .mode json? indisponivel. grava csv mesmo.
                rest = "\"$B\" -csv -header " + shq(path) + " " + shq(q) + " > " + shq(dst);
                dst = dst.substring(0, dst.length() - 5) + ".csv";
            } else {
                rest = "\"$B\" -csv -header " + shq(path) + " " + shq(q) + " > " + shq(dst);
            }
            Payload.Result r = Payload.sh(sqCmd(path, rest + " && chmod 644 " + shq(dst)), 30);
            if (r == null) return out.put("error", "sem root").toString();
            if (r.out.indexOf("__NOFILE__") >= 0) return out.put("error", "db não encontrado").toString();
            out.put("ok", r.code == 0);
            out.put("file", dst);
            if (r.code != 0) out.put("error", r.err.trim().length() > 0 ? r.err.trim() : "export falhou");
            return out.toString();
        } catch (Throwable t) {
            try { return new JSONObject().put("error", String.valueOf(t)).toString(); } catch (Throwable ignored) { return "{\"error\":\"export failed\"}"; }
        }
    }

    static String logs(int max) {
        int n = clamp(max, 10, 800);
        java.lang.Process p = null;
        try {
            p = new ProcessBuilder("/system/bin/logcat", "-d", "-t", String.valueOf(n),
                    "--pid=" + Process.myPid()).redirectErrorStream(true).start();
            final InputStream is = p.getInputStream();
            final ByteArrayOutputStream bos = new ByteArrayOutputStream();
            Thread reader = new Thread(new Runnable() {
                public void run() {
                    byte[] buf = new byte[4096];
                    try {
                        int r;
                        while ((r = is.read(buf)) > 0) {
                            synchronized (bos) {
                                bos.write(buf, 0, r);
                            }
                        }
                    } catch (Throwable ignored) {}
                }
            });
            reader.start();
            reader.join(2500);
            try {
                p.destroy();
            } catch (Throwable ignored) {}
            reader.join(400);
            String text;
            synchronized (bos) {
                text = new String(bos.toByteArray(), "UTF-8");
            }
            JSONObject out = new JSONObject();
            out.put("pid", Process.myPid());
            out.put("text", text);
            return out.toString();
        } catch (Throwable t) {
            try {
                return new JSONObject().put("error", String.valueOf(t)).put("text", "").toString();
            } catch (Throwable ignored) {
                return "{\"error\":\"logcat failed\",\"text\":\"\"}";
            }
        } finally {
            try {
                if (p != null) p.destroy();
            } catch (Throwable ignored) {}
        }
    }

    private static String readProc(String path) {
        try {
            FileInputStream in = new FileInputStream(path);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[1024];
            int n;
            int total = 0;
            while ((n = in.read(buf)) > 0 && total < 8192) {
                bos.write(buf, 0, n);
                total += n;
            }
            in.close();
            return new String(bos.toByteArray(), "UTF-8").trim();
        } catch (Throwable t) {
            return null;
        }
    }

    static String systemInfo(Activity a) {
        try {
            Context c = ctx(a);
            JSONObject out = new JSONObject();
            JSONObject build = new JSONObject();
            build.put("model", Build.MODEL);
            build.put("brand", Build.BRAND);
            build.put("manufacturer", Build.MANUFACTURER);
            build.put("device", Build.DEVICE);
            build.put("product", Build.PRODUCT);
            build.put("hardware", Build.HARDWARE);
            build.put("board", Build.BOARD);
            build.put("fingerprint", Build.FINGERPRINT);
            build.put("release", Build.VERSION.RELEASE);
            build.put("sdk", Build.VERSION.SDK_INT);
            build.put("securityPatch", Build.VERSION.SECURITY_PATCH);
            build.put("abis", android.text.TextUtils.join(",", Build.SUPPORTED_ABIS));
            out.put("build", build);

            JSONObject proc = new JSONObject();
            proc.put("pid", Process.myPid());
            proc.put("uid", Process.myUid());
            proc.put("cpus", Runtime.getRuntime().availableProcessors());
            Runtime rt = Runtime.getRuntime();
            proc.put("heapUsed", rt.totalMemory() - rt.freeMemory());
            proc.put("heapTotal", rt.totalMemory());
            proc.put("heapMax", rt.maxMemory());
            proc.put("uptime", readProc("/proc/uptime"));
            String mem = readProc("/proc/meminfo");
            if (mem != null) {
                String[] lines = mem.split("\n");
                JSONObject mi = new JSONObject();
                for (int i = 0; i < lines.length && i < 8; i++) {
                    int idx = lines[i].indexOf(':');
                    if (idx > 0) mi.put(lines[i].substring(0, idx).trim(), lines[i].substring(idx + 1).trim());
                }
                proc.put("meminfo", mi);
            }
            out.put("process", proc);

            try {
                DisplayMetrics dm = c.getResources().getDisplayMetrics();
                JSONObject scr = new JSONObject();
                scr.put("widthPx", dm.widthPixels);
                scr.put("heightPx", dm.heightPixels);
                scr.put("density", dm.density);
                scr.put("densityDpi", dm.densityDpi);
                scr.put("scaledDensity", dm.scaledDensity);
                out.put("screen", scr);
            } catch (Throwable ignored) {}

            try {
                PackageInfo pi = c.getPackageManager().getPackageInfo(c.getPackageName(), 0);
                ApplicationInfo ai = c.getApplicationInfo();
                JSONObject pkg = new JSONObject();
                pkg.put("packageName", c.getPackageName());
                pkg.put("versionName", String.valueOf(pi.versionName));
                pkg.put("versionCode", Build.VERSION.SDK_INT >= 28 ? pi.getLongVersionCode() : pi.versionCode);
                pkg.put("targetSdk", ai.targetSdkVersion);
                pkg.put("minSdk", ai.minSdkVersion);
                pkg.put("dataDir", ai.dataDir);
                pkg.put("sourceDir", ai.sourceDir);
                pkg.put("processName", a.getApplicationInfo().processName);
                out.put("package", pkg);
            } catch (Throwable ignored) {}

            try {
                android.content.res.Configuration cfg = c.getResources().getConfiguration();
                JSONObject loc = new JSONObject();
                loc.put("locale", cfg.locale.toString());
                loc.put("orientation", cfg.orientation);
                loc.put("densityDpi", cfg.densityDpi);
                loc.put("timezone", java.util.TimeZone.getDefault().getID());
                out.put("locale", loc);
            } catch (Throwable ignored) {}

            return out.toString();
        } catch (Throwable t) {
            try {
                return new JSONObject().put("error", String.valueOf(t)).toString();
            } catch (Throwable ignored) {
                return "{\"error\":\"system info failed\"}";
            }
        }
    }
}
