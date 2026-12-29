// [MAHI68] Status — device / root / LSPosed diagnostics for the Sobre screen.
package com.anon.flex;

import android.app.Activity;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.os.Build;
import android.os.Process;
import android.util.DisplayMetrics;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.LinkedHashMap;
import java.util.Map;

final class Status {
    private Status() {}

    private static String shq(String s) {
        return "'" + (s == null ? "" : s.replace("'", "'\\''")) + "'";
    }

    private static String collect(Activity a) {
        String script =
                "P=/data/adb/anon_phone; B=$P/tools/bin; "
              + "export PATH=$B:/data/adb/ksu/bin:/system/bin:/system/xbin:$PATH; "
              + "echo uid=$(id -u 2>/dev/null); "
              + "[ -d /data/adb/ksu ] && echo ksu=1 || echo ksu=0; "
              + "KV=$(ksud -V 2>/dev/null | head -1); [ -n \"$KV\" ] && echo ksuver=$KV; "
              + "[ -d /data/adb/magisk ] && echo magisk=1 || echo magisk=0; "
              + "LP=$(pidof lspd 2>/dev/null | head -1); [ -n \"$LP\" ] && echo lspd_pid=$LP; "
              + "[ -d /data/adb/lspd ] && echo lspd_dir=1 || echo lspd_dir=0; "
              + "L=$(ls -t /data/adb/lspd/log/verbose_*.log 2>/dev/null | head -1); "
              + "[ -n \"$L\" ] && LV=$(grep -m1 -o 'version [0-9.]* ([0-9]*)' \"$L\" 2>/dev/null); [ -n \"$LV\" ] && echo lspdver=$LV; "
              + "if [ -n \"$L\" ]; then if tail -120 \"$L\" 2>/dev/null | grep -q 'system service is not ready'; then echo lspd_bridge=0; else echo lspd_bridge=1; fi; fi; "
              + "DB=/data/adb/lspd/config/modules_config.db; "
              + "if [ -f \"$DB\" ] && [ -x \"$B/sqlite3\" ]; then "
              +   "ME=$($B/sqlite3 -readonly \"$DB\" \"select enabled from modules_state where module_pkg_name='com.anon.flex' and user_id=0;\" 2>/dev/null | head -1); [ -n \"$ME\" ] && echo module_enabled=$ME; "
              +   "SC=$($B/sqlite3 -readonly \"$DB\" \"select count(*) from scope where module_pkg_name='com.anon.flex';\" 2>/dev/null | head -1); [ -n \"$SC\" ] && echo scope_count=$SC; "
              +   "SL=$($B/sqlite3 -readonly \"$DB\" \"select group_concat(app_pkg_name,',') from scope where module_pkg_name='com.anon.flex';\" 2>/dev/null | head -1); [ -n \"$SL\" ] && echo scopes=$SL; "
              + "fi; "
              + "PV=$(cat $P/.apk_payload 2>/dev/null | head -1); [ -n \"$PV\" ] && echo payload=$PV; "
              + "RP=$(cat /data/local/tmp/anon-rootd.pid 2>/dev/null | head -1); echo rootd_pid=$RP; "
              + "[ -n \"$RP\" ] && kill -0 \"$RP\" 2>/dev/null && echo rootd_alive=1 || echo rootd_alive=0; "
              + "if [ -f $P/patches.json ] && [ -x \"$B/jq\" ]; then MC=$($B/jq '.patches|length' $P/patches.json 2>/dev/null | head -1); [ -n \"$MC\" ] && echo mods=$MC; fi; "
              + "if [ -f $P/tools/ai.sh ]; then echo ai_tool=1; else echo ai_tool=0; fi; "
              + "echo time=$(date +%s 2>/dev/null)";
            // note: script quotes are safe, no user data embedded
        Payload.Result r = Payload.sh(script, 20);
        Map<String, String> kv = new LinkedHashMap<String, String>();
        if (r.out != null) {
            String[] lines = r.out.split("\n");
            for (String line : lines) {
                int i = line.indexOf('=');
                if (i <= 0) continue;
                String k = line.substring(0, i).trim();
                String v = line.substring(i + 1).trim();
                if (k.length() > 0) kv.put(k, v);
            }
        }
        kv.put("_rc", String.valueOf(r.code));
        kv.put("_err", r.err == null ? "" : r.err);
        return new JSONObject(kv).toString();
    }

    static String about(Activity a, String mode, String hostPkg) {
        try {
            Context c = a.getApplicationContext();
            JSONObject out = new JSONObject();

            JSONObject dev = new JSONObject();
            dev.put("model", Build.MODEL);
            dev.put("brand", Build.BRAND);
            dev.put("manufacturer", Build.MANUFACTURER);
            dev.put("device", Build.DEVICE);
            dev.put("hardware", Build.HARDWARE);
            dev.put("release", Build.VERSION.RELEASE);
            dev.put("sdk", Build.VERSION.SDK_INT);
            dev.put("securityPatch", Build.VERSION.SECURITY_PATCH);
            String abi = "";
            if (Build.SUPPORTED_ABIS != null && Build.SUPPORTED_ABIS.length > 0) abi = Build.SUPPORTED_ABIS[0];
            dev.put("abi", abi);
            out.put("device", dev);

            JSONObject app = new JSONObject();
            app.put("pkg", c.getPackageName());
            try {
                PackageInfo pi = c.getPackageManager().getPackageInfo(c.getPackageName(), 0);
                app.put("versionName", String.valueOf(pi.versionName));
                app.put("versionCode", Build.VERSION.SDK_INT >= 28 ? pi.getLongVersionCode() : pi.versionCode);
                ApplicationInfo ai = c.getApplicationInfo();
                app.put("targetSdk", ai.targetSdkVersion);
                app.put("minSdk", ai.minSdkVersion);
            } catch (Throwable ignored) {}
            app.put("mode", mode == null ? "standalone" : mode);
            app.put("host", hostPkg == null ? "" : hostPkg);
            app.put("pid", Process.myPid());
            app.put("uid", Process.myUid());
            app.put("processName", c.getApplicationInfo().processName);
            out.put("app", app);

            try {
                DisplayMetrics dm = c.getResources().getDisplayMetrics();
                JSONObject scr = new JSONObject();
                scr.put("w", dm.widthPixels);
                scr.put("h", dm.heightPixels);
                scr.put("dpi", dm.densityDpi);
                out.put("screen", scr);
            } catch (Throwable ignored) {}

            out.put("rooted", false);
            try {
                if (a != null) RootLink.init(c);
                JSONObject kv = new JSONObject(collect(a));
                int uid = 0;
                try { uid = Integer.parseInt(kv.optString("uid", "-1")); } catch (Throwable ignored) {}

                JSONObject root = new JSONObject();
                root.put("uid", uid);
                root.put("rooted", uid == 0);
                root.put("kernelSu", "1".equals(kv.optString("ksu", "0")));
                root.put("ksuVersion", kv.optString("ksuver", ""));
                root.put("magisk", "1".equals(kv.optString("magisk", "0")));
                root.put("rootd", "1".equals(kv.optString("rootd_alive", "0")));
                root.put("rootdPid", kv.optString("rootd_pid", ""));
                root.put("payload", kv.optString("payload", ""));
                root.put("aiTool", "1".equals(kv.optString("ai_tool", "0")));
                root.put("rc", kv.optInt("_rc", -1));
                String err = kv.optString("_err", "");
                if (err.length() > 240) err = err.substring(0, 240);
                if (err.length() > 0) root.put("error", err);
                out.put("root", root);
                out.put("rooted", uid == 0);

                JSONObject lsp = new JSONObject();
                boolean running = kv.optString("lspd_pid", "").length() > 0;
                lsp.put("installed", "1".equals(kv.optString("lspd_dir", "0")) || running);
                lsp.put("running", running);
                lsp.put("pid", kv.optString("lspd_pid", ""));
                lsp.put("version", kv.optString("lspdver", ""));
                String me = kv.optString("module_enabled", "");
                lsp.put("moduleEnabled", "1".equals(me));
                int sc = 0;
                try { sc = Integer.parseInt(kv.optString("scope_count", "0")); } catch (Throwable ignored) {}
                lsp.put("scopeCount", sc);
                JSONArray scopes = new JSONArray();
                String sl = kv.optString("scopes", "");
                if (sl.length() > 0) {
                    String[] parts = sl.split(",");
                    for (String p : parts) if (p.trim().length() > 0) scopes.put(p.trim());
                }
                lsp.put("scopes", scopes);
                boolean bridge = "1".equals(kv.optString("lspd_bridge", "1"));
                lsp.put("bridge", bridge);
                lsp.put("active", running && "1".equals(me) && sc > 0);
                out.put("lsposed", lsp);

                JSONObject stats = new JSONObject();
                stats.put("mods", kv.optInt("mods", 0));
                stats.put("rules", JsonHooks.size());
                stats.put("scopeCount", sc);
                stats.put("checkedAt", kv.optLong("time", System.currentTimeMillis() / 1000L));
                out.put("stats", stats);
            } catch (Throwable t) {
                out.put("statusError", String.valueOf(t));
            }
            out.put("ok", true);
            return out.toString();
        } catch (Throwable t) {
            try {
                return new JSONObject().put("ok", false).put("error", String.valueOf(t)).toString();
            } catch (Throwable ignored) {
                return "{\"ok\":false,\"error\":\"about failed\"}";
            }
        }
    }
}
