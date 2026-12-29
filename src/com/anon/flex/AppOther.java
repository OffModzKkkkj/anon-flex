// [MAHI68] AppOther — root-backed reader for any installed app's data (tree + file bytes).
package com.anon.flex;

import android.app.Activity;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

final class AppOther {
    private static final String TOOL = "/data/adb/anon_phone/tools/appedit.sh";
    private static final int MAX_READ = 262144;

    private AppOther() {}

    private static String err(String msg) {
        try {
            return new JSONObject().put("ok", false).put("error", msg == null ? "error" : msg).toString();
        } catch (Throwable t) {
            return "{\"ok\":false,\"error\":\"error\"}";
        }
    }

    private static boolean validPkg(String pkg) {
        return pkg != null && pkg.matches("[A-Za-z0-9_.]+");
    }

    private static String cleanRel(String rel) {
        String r = rel == null ? "" : rel.trim();
        if (r.startsWith("/")) r = r.substring(1);
        if (r.length() > 0) {
            String[] parts = r.split("/");
            for (String p : parts) {
                if ("..".equals(p)) return null;
            }
        }
        for (int i = 0; i < r.length(); i++) {
            char ch = r.charAt(i);
            if (ch == '\n' || ch == '\r' || ch == 0) return null;
        }
        return r;
    }

    private static String errLine(Payload.Result r) {
        String s = r == null ? "" : r.out;
        if (s != null) {
            String[] lines = s.split("\n");
            for (String ln : lines) {
                String t = ln.trim();
                if (t.startsWith("ERR ")) return t.substring(4).trim();
            }
        }
        if (r != null && r.err != null && r.err.trim().length() > 0) {
            String e = r.err.trim();
            return e.length() > 240 ? e.substring(0, 240) : e;
        }
        if (r != null && r.out != null && r.out.trim().length() > 0) {
            String o = r.out.trim();
            return o.length() > 240 ? o.substring(0, 240) : o;
        }
        return "root command failed (exit " + (r == null ? -1 : r.code) + ")";
    }

    static String tree(Activity a, String pkg, String rel) {
        if (!validPkg(pkg)) return err("invalid package");
        String r = cleanRel(rel);
        if (r == null) return err("invalid path");
        Payload.Result p = Payload.sh("sh " + FlexEdit.shq(TOOL) + " tree " + FlexEdit.shq(pkg) + " " + FlexEdit.shq(r), 30);
        try {
            JSONObject out = new JSONObject();
            JSONArray entries = new JSONArray();
            String root = "";
            boolean truncated = false;
            String errMsg = null;
            String text = p.out == null ? "" : p.out;
            String[] lines = text.split("\n");
            for (String ln : lines) {
                if (ln.startsWith("OK ")) {
                    root = ln.substring(3).trim();
                } else if (ln.startsWith("END ")) {
                    String[] pp = ln.trim().split(" ");
                    if (pp.length >= 3) truncated = "1".equals(pp[2]);
                } else if (ln.startsWith("ERR ")) {
                    errMsg = ln.substring(4).trim();
                } else if (ln.indexOf('\t') > 0) {
                    String[] f = ln.split("\t", 3);
                    if (f.length < 3) continue;
                    String rp = f[2];
                    int slash = rp.lastIndexOf('/');
                    JSONObject e = new JSONObject();
                    e.put("name", slash >= 0 ? rp.substring(slash + 1) : rp);
                    e.put("path", rp);
                    e.put("dir", "d".equals(f[0]));
                    long sz = 0L;
                    try { sz = Long.parseLong(f[1].trim()); } catch (Throwable ignored) {}
                    e.put("size", sz);
                    entries.put(e);
                }
            }
            if (p.code != 0 || errMsg != null) return err(errMsg != null ? errMsg : errLine(p));
            out.put("ok", true);
            out.put("pkg", pkg);
            out.put("path", r);
            out.put("root", root);
            out.put("entries", entries);
            out.put("truncated", truncated);
            return out.toString();
        } catch (Throwable t) {
            return err(String.valueOf(t));
        }
    }

    static String read(Activity a, String pkg, String rel, int max) {
        if (!validPkg(pkg)) return err("invalid package");
        String r = cleanRel(rel);
        if (r == null) return err("invalid path");
        if (r.length() == 0) return err("file path required");
        int cap = max < 256 ? 256 : (max > MAX_READ ? MAX_READ : max);
        Payload.Result p = Payload.sh("sh " + FlexEdit.shq(TOOL) + " read " + FlexEdit.shq(pkg) + " "
                + FlexEdit.shq(r) + " " + cap, 30);
        try {
            String text = p.out == null ? "" : p.out;
            String[] lines = text.split("\n");
            long size = 0L;
            int trunc = 0;
            String errMsg = null;
            StringBuilder b64 = new StringBuilder();
            int start = -1;
            for (int i = 0; i < lines.length; i++) {
                String ln = lines[i].trim();
                if (ln.startsWith("OK ")) {
                    String[] pp = ln.split(" ");
                    if (pp.length >= 3) {
                        try { size = Long.parseLong(pp[1]); } catch (Throwable ignored) {}
                        trunc = "1".equals(pp[2]) ? 1 : 0;
                    }
                    start = i + 1;
                    break;
                }
                if (ln.startsWith("ERR ")) {
                    errMsg = ln.substring(4).trim();
                    break;
                }
            }
            if (p.code != 0 || errMsg != null || start < 0) {
                return err(errMsg != null ? errMsg : errLine(p));
            }
            for (int i = start; i < lines.length; i++) {
                String ln = lines[i].trim();
                if (ln.length() > 0) b64.append(ln);
            }
            byte[] data;
            try {
                data = Base64.decode(b64.toString(), Base64.DEFAULT);
            } catch (Throwable t) {
                return err("bad base64 from device: " + t);
            }
            int n = data.length;
            boolean sqlite = n >= 16 && data[0] == 'S' && data[1] == 'Q' && data[2] == 'L' && data[3] == 'i'
                    && data[4] == 't' && data[5] == 'e' && data[6] == ' ' && data[7] == 'f'
                    && data[8] == 'o' && data[9] == 'r' && data[10] == 'm' && data[11] == 'a'
                    && data[12] == 't' && data[13] == ' ' && data[14] == '3' && data[15] == 0;
            int zeros = 0;
            boolean bin = false;
            for (int i = 0; i < n; i++) {
                if (data[i] == 0) {
                    zeros++;
                    if (zeros > n / 100 + 2) { bin = true; break; }
                }
            }
            JSONObject out = new JSONObject();
            out.put("ok", true);
            out.put("pkg", pkg);
            out.put("path", r);
            out.put("size", size);
            out.put("truncated", trunc == 1);
            out.put("bin", bin);
            out.put("sqlite", sqlite);
            if (bin) {
                int m = Math.min(n, 4096);
                StringBuilder sb = new StringBuilder(m * 3);
                for (int i = 0; i < m; i += 16) {
                    sb.append(String.format("%06x  ", i));
                    for (int j = 0; j < 16 && i + j < m; j++) {
                        sb.append(String.format("%02x ", data[i + j] & 0xff));
                    }
                    sb.append('\n');
                }
                out.put("text", sb.toString());
            } else {
                out.put("text", new String(data, 0, n, "UTF-8"));
            }
            return out.toString();
        } catch (Throwable t) {
            return err(String.valueOf(t));
        }
    }
}
