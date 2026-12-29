// [MAHI68] SysSettings — SetEdit-style settings provider editor (system / secure / global) via root.
package com.anon.flex;

import android.app.Activity;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

final class SysSettings {
    private SysSettings() {}

    private static String shq(String s) {
        return "'" + (s == null ? "" : s.replace("'", "'\\''")) + "'";
    }

    private static String ns(String n) {
        if ("secure".equals(n) || "global".equals(n) || "system".equals(n)) return n;
        return "system";
    }

    private static String validKey(String k) {
        if (k == null) return null;
        k = k.trim();
        if (k.length() == 0 || k.length() > 200) return null;
        for (int i = 0; i < k.length(); i++) {
            char c = k.charAt(i);
            if (c <= 32 || c == '\'' || c == '"' || c == '\\' || c == ';' || c == '`' || c == '$') return null;
        }
        return k;
    }

    static JSONObject list(Activity a, String nsArg, String query) {
        JSONObject out = new JSONObject();
        try {
            String n = ns(nsArg);
            Payload.Result r = Payload.sh("settings list " + n + " 2>&1", 20);
            List<String[]> rows = new ArrayList<String[]>();
            String q = query == null ? "" : query.trim().toLowerCase(Locale.US);
            if (r.out != null) {
                String[] lines = r.out.split("\n");
                for (String line : lines) {
                    int eq = line.indexOf('=');
                    if (eq <= 0) continue;
                    String k = line.substring(0, eq);
                    String v = line.substring(eq + 1);
                    if (q.length() > 0 && !k.toLowerCase(Locale.US).contains(q) && !v.toLowerCase(Locale.US).contains(q)) continue;
                    rows.add(new String[]{k, v});
                }
            }
            Collections.sort(rows, new Comparator<String[]>() {
                public int compare(String[] x, String[] y) { return x[0].compareToIgnoreCase(y[0]); }
            });
            JSONArray arr = new JSONArray();
            for (int i = 0; i < rows.size() && i < 1200; i++) {
                JSONObject o = new JSONObject();
                o.put("key", rows.get(i)[0]);
                o.put("value", rows.get(i)[1]);
                arr.put(o);
            }
            out.put("ok", true);
            out.put("ns", n);
            out.put("total", rows.size());
            out.put("items", arr);
            out.put("truncated", rows.size() > arr.length());
            if (r.code != 0 || rows.isEmpty()) {
                if (r.err != null && r.err.trim().length() > 0) out.put("stderr", r.err.trim());
            }
            return out;
        } catch (Throwable t) {
            try { out.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return out;
        }
    }

    static JSONObject set(Activity a, String nsArg, String key, String value) {
        JSONObject out = new JSONObject();
        try {
            String n = ns(nsArg);
            String k = validKey(key);
            if (k == null) { out.put("error", "chave inválida"); return out; }
            String v = value == null ? "" : value;
            Payload.Result r = Payload.sh("settings put " + n + " " + shq(k) + " " + shq(v) + " 2>&1", 20);
            if (r.code != 0) {
                out.put("error", "settings put rc=" + r.code + " " + (r.out == null ? "" : r.out.trim()));
                return out;
            }
            out.put("ok", true);
            out.put("ns", n);
            out.put("key", k);
            out.put("value", v);
            return out;
        } catch (Throwable t) {
            try { out.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return out;
        }
    }

    static JSONObject del(Activity a, String nsArg, String key) {
        JSONObject out = new JSONObject();
        try {
            String n = ns(nsArg);
            String k = validKey(key);
            if (k == null) { out.put("error", "chave inválida"); return out; }
            Payload.Result r = Payload.sh("settings delete " + n + " " + shq(k) + " 2>&1", 20);
            if (r.code != 0) {
                out.put("error", "settings delete rc=" + r.code + " " + (r.out == null ? "" : r.out.trim()));
                return out;
            }
            out.put("ok", true);
            out.put("ns", n);
            out.put("key", k);
            return out;
        } catch (Throwable t) {
            try { out.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return out;
        }
    }
}
