// [MAHI68] AppScope — which installed apps are in ANON Flex's LSPosed scope and which have KernelSU root.
package com.anon.flex;

import android.app.Activity;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.TreeSet;

final class AppScope {
    private AppScope() {}

    private static final String ALLOWLIST = "/data/adb/ksu/.allowlist";
    private static final String LSP_DB = "/data/adb/lspd/config/modules_config.db";
    private static final String SQLITE = "/data/adb/anon_phone/tools/bin/sqlite3";

    private static boolean validPkg(String p) {
        return p != null && p.length() > 1 && p.length() < 160
                && p.matches("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+");
    }

    private static volatile long sCacheTime = 0L;
    private static volatile String sCache = null;

    static void invalidate() {
        sCacheTime = 0L;
        sCache = null;
    }

    private static JSONArray lines(String text) {
        TreeSet<String> set = new TreeSet<String>();
        if (text != null) {
            String[] parts = text.split("[\\r\\n]+");
            for (String p : parts) {
                String s = p.trim();
                if (validPkg(s)) set.add(s);
            }
        }
        JSONArray arr = new JSONArray();
        for (String s : set) arr.put(s);
        return arr;
    }

    static String list(Activity a) {
        long now = System.currentTimeMillis();
        String cached = sCache;
        if (cached != null && now - sCacheTime < 4000L) return cached;
        JSONObject out = new JSONObject();
        try {
            boolean lspOs = new java.io.File("/data/adb/lspd").isDirectory();
            boolean ksuOs = new java.io.File("/data/adb/ksu").isDirectory();
            // single su spawn: both lists separated by markers
            String cmd = "strings " + ALLOWLIST + " 2>/dev/null | grep -E '^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+$' | sort -u; "
                    + "echo '--ANON-LSP--'; "
                    + "SQL=" + SQLITE + "; [ -x \"$SQL\" ] || SQL=sqlite3; "
                    + "[ -f " + LSP_DB + " ] && $SQL " + LSP_DB
                    + " \"select app_pkg_name from scope where module_pkg_name='com.anon.flex' order by app_pkg_name;\" 2>/dev/null";
            Payload.Result r = Payload.sh(cmd, 15);
            String text = r != null && r.out != null ? r.out : "";
            int cut = text.indexOf("--ANON-LSP--");
            String rootText = cut >= 0 ? text.substring(0, cut) : text;
            String lspText = cut >= 0 ? text.substring(cut + 12) : "";
            JSONArray root = lines(rootText);
            JSONArray lsp = lines(lspText);
            out.put("ok", true);
            out.put("root", root);
            out.put("lsposed", lsp);
            out.put("ksuPresent", ksuOs);
            out.put("lspPresent", lspOs);
            String res = out.toString();
            sCache = res;
            sCacheTime = System.currentTimeMillis();
            return res;
        } catch (Throwable t) {
            try {
                out.put("error", String.valueOf(t));
            } catch (Throwable ignored) {}
            return out.toString();
        }
    }
}
