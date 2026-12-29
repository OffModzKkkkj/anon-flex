// [MAHI68] Ksu — aba anon-ksu: módulo KernelSU, complementos (bootguard/knative/selftest) e gerenciador de módulos.
package com.anon.flex;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class Ksu {
    private Ksu() {}

    static final String MOD = "/data/adb/modules/anon_phone";
    static final String DIR = "/data/adb/anon_phone";

    private static final String CMD =
        "M=" + MOD + "; D=" + DIR + "; "
            + "echo @@PROP; cat \"$M/module.prop\" 2>/dev/null; "
            + "echo @@FLAGS; [ -f \"$M/disable\" ] && echo disable; [ -f \"$M/remove\" ] && echo remove; "
            + "[ -d \"/data/adb/modules_update/anon_phone\" ] && echo staged; "
            + "echo @@DIR; [ -d \"$D\" ] && echo dir_yes || echo dir_no; "
            + "n=0; for x in tools anon ios webroot zygisk; do [ -L \"$D/$x\" ] && [ \"$(readlink \"$D/$x\" 2>/dev/null)\" = \"$M/$x\" ] && n=$((n+1)); done; echo lnk=$n/5; "
            + "echo @@COMPS; ls -1 \"$M\" 2>/dev/null; "
            + "echo @@OTHERS; for p in /data/adb/modules/*/module.prop; do "
            + "[ -f \"$p\" ] || continue; id=$(basename \"$(dirname \"$p\")\"); [ \"$id\" = anon_phone ] && continue; "
            + "nm=$(sed -n 's/^name=//p' \"$p\" 2>/dev/null | head -1); en=1; [ -f \"$(dirname \"$p\")/disable\" ] && en=0; "
            + "echo \"$id|$nm|$en\"; done; "
            + "echo @@COUNTS; "
            + "echo patches=$(grep -o '\"name\":' \"$D/patches.json\" 2>/dev/null | wc -l); "
            + "echo targets=$(ls -1 \"$D/bridge/targets\" 2>/dev/null | wc -l); "
            + "echo @@DATA; df -k /data 2>/dev/null | tail -1";

    private static JSONObject parsekv(String raw) {
        JSONObject o = new JSONObject();
        try {
            for (String ln : raw.split("\r?\n")) {
                ln = ln.trim();
                if (ln.length() == 0) continue;
                int eq = ln.indexOf('=');
                if (eq > 0) o.put(ln.substring(0, eq).trim(), ln.substring(eq + 1).trim());
            }
        } catch (Throwable ignored) {}
        return o;
    }

    static String status() {
        JSONObject o = new JSONObject();
        try {
            Payload.Result r = Payload.sh(CMD, 20);
            String raw = r.out == null ? "" : r.out;
            JSONObject mod = new JSONObject();
            JSONObject counts = new JSONObject();
            JSONArray comps = new JSONArray();
            JSONArray others = new JSONArray();
            String sec = "";
            String lnk = "0/5";
            for (String ln : raw.split("\r?\n")) {
                ln = ln.trim();
                if (ln.length() == 0) continue;
                if (ln.startsWith("@@")) { sec = ln.substring(2); continue; }
                try {
                    if ("PROP".equals(sec)) {
                        int eq = ln.indexOf('=');
                        if (eq > 0) mod.put(ln.substring(0, eq).trim(), ln.substring(eq + 1).trim());
                    } else if ("FLAGS".equals(sec)) {
                        if ("disable".equals(ln)) mod.put("disabled", true);
                        else if ("remove".equals(ln)) mod.put("removed", true);
                        else if ("staged".equals(ln)) mod.put("staged", true);
                    } else if ("DIR".equals(sec)) {
                        if ("dir_yes".equals(ln)) o.put("dir", true);
                        else if (ln.startsWith("lnk=")) lnk = ln.substring(4);
                    } else if ("COMPS".equals(sec)) {
                        if (!ln.startsWith(".") && !comps.toString().contains("\"" + ln + "\"")) comps.put(ln);
                    } else if ("OTHERS".equals(sec)) {
                        String[] p = ln.split("\\|", 3);
                        if (p.length >= 1 && p[0].length() > 0) {
                            JSONObject m = new JSONObject();
                            m.put("id", p[0]);
                            m.put("name", p.length > 1 && p[1].length() > 0 ? p[1] : p[0]);
                            m.put("enabled", p.length > 2 ? !"0".equals(p[2]) : true);
                            others.put(m);
                        }
                    } else if ("COUNTS".equals(sec)) {
                        int eq = ln.indexOf('=');
                        if (eq > 0) counts.put(ln.substring(0, eq).trim(), ln.substring(eq + 1).trim());
                    } else if ("DATA".equals(sec)) {
                        String[] f = ln.split("\\s+");
                        if (f.length >= 4) {
                            try {
                                long total = Long.parseLong(f[1]), free = Long.parseLong(f[3]);
                                o.put("data_total_kb", total);
                                o.put("data_free_kb", free);
                            } catch (Throwable ignored) {}
                        }
                    }
                } catch (Throwable ignored) {}
            }
            o.put("ok", true);
            o.put("linked", lnk.startsWith("5/"));
            o.put("links", lnk);
            o.put("module", mod);
            o.put("comps", comps);
            o.put("others", others);
            o.put("counts", counts);
            for (String k : new String[]{"disabled", "removed", "staged"}) if (!mod.has(k)) mod.put(k, false);
            if (!o.has("dir")) o.put("dir", false);
            return o.toString();
        } catch (Throwable t) {
            try { o.put("ok", false); o.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return o.toString();
        }
    }

    static String sync() {
        try {
            String cmd = "M=" + MOD + "; D=" + DIR + "; "
                + "mkdir -p \"$D\"; "
                + "for d in tools anon ios webroot zygisk; do "
                + "  [ -d \"$M/$d\" ] || continue; "
                + "  if [ ! -L \"$D/$d\" ] || [ \"$(readlink \"$D/$d\" 2>/dev/null)\" != \"$M/$d\" ]; then "
                + "    rm -rf \"$D/$d\"; ln -s \"$M/$d\" \"$D/$d\"; "
                + "  fi; done; "
                + "for f in module.prop post-fs-data.sh service.sh action.sh; do "
                + "  [ -f \"$M/$f\" ] && cp -f \"$M/$f\" \"$D/$f\"; done; "
                + "echo SYNC=ok";
            Payload.sh(cmd, 20);
            JSONObject st = new JSONObject(status());
            st.put("synced", true);
            return st.toString();
        } catch (Throwable t) {
            try { JSONObject o = new JSONObject(); o.put("ok", false); o.put("error", String.valueOf(t)); return o.toString(); }
            catch (Throwable ignored) { return "{\"ok\":false}"; }
        }
    }

    // ---- gerenciador de módulos KernelSU ------------------------------------
    static String mods() {
        JSONObject o = new JSONObject();
        try {
            String cmd = "M=/data/adb/modules; U=/data/adb/modules_update; "
                + "for d in \"$M\"/*; do [ -d \"$d\" ] || continue; id=$(basename \"$d\"); p=\"$d/module.prop\"; "
                + "nm=$(sed -n 's/^name=//p' \"$p\" 2>/dev/null | head -1); vr=$(sed -n 's/^version=//p' \"$p\" 2>/dev/null | head -1); "
                + "au=$(sed -n 's/^author=//p' \"$p\" 2>/dev/null | head -1); "
                + "[ -f \"$d/disable\" ] && en=0 || en=1; [ -f \"$d/remove\" ] && rm=1 || rm=0; "
                + "[ -f \"$d/skip_mount\" ] && sk=1 || sk=0; [ -d \"$U/$id\" ] && st=1 || st=0; "
                + "echo \"M|$id|$en|$rm|$sk|$st|$nm|$vr|$au\"; done; "
                + "for d in \"$U\"/*; do [ -d \"$d\" ] || continue; id=$(basename \"$d\"); [ -d \"$M/$id\" ] && continue; "
                + "nm=$(sed -n 's/^name=//p' \"$d/module.prop\" 2>/dev/null | head -1); "
                + "echo \"U|$id|0|0|0|1|$nm||\"; done; "
                + "df -k /data 2>/dev/null | tail -1";
            Payload.Result r = Payload.sh(cmd, 20);
            JSONArray arr = new JSONArray();
            String raw = r.out == null ? "" : r.out;
            for (String ln : raw.split("\r?\n")) {
                ln = ln.trim();
                if (ln.length() == 0) continue;
                if (!ln.contains("|")) {
                    String[] f = ln.split("\\s+");
                    if (f.length >= 4) {
                        try {
                            o.put("data_total_kb", Long.parseLong(f[1]));
                            o.put("data_free_kb", Long.parseLong(f[3]));
                        } catch (Throwable ignored) {}
                    }
                    continue;
                }
                String[] p = ln.split("\\|", 9);
                if (p.length < 7) continue;
                JSONObject m = new JSONObject();
                m.put("src", p[0]);
                m.put("id", p[1]);
                m.put("enabled", "1".equals(p[2]));
                m.put("remove", "1".equals(p[3]));
                m.put("skip_mount", "1".equals(p[4]));
                m.put("staged", "1".equals(p[5]));
                m.put("name", p[6].length() > 0 ? p[6] : p[1]);
                m.put("version", p.length > 7 ? p[7] : "");
                m.put("author", p.length > 8 ? p[8] : "");
                m.put("anon", "anon_phone".equals(p[1]));
                arr.put(m);
            }
            o.put("ok", true);
            o.put("mods", arr);
            return o.toString();
        } catch (Throwable t) {
            try { o.put("ok", false); o.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return o.toString();
        }
    }

    private static boolean validId(String id) {
        return id != null && id.matches("[A-Za-z0-9._-]{1,80}") && !id.equals(".") && !id.equals("..");
    }

    static String modAction(String id, String action) {
        JSONObject o = new JSONObject();
        try {
            String a = action == null ? "" : action.trim();
            if (!a.matches("enable|disable|remove|delete|info")) {
                o.put("ok", false); o.put("error", "ação inválida: " + a); return o.toString();
            }
            if (!validId(id)) {
                o.put("ok", false); o.put("error", "id inválido"); return o.toString();
            }
            if ("delete".equals(a) && "anon_phone".equals(id)) {
                o.put("ok", false); o.put("error", "anon_phone é o módulo do próprio Flex — não apaga"); return o.toString();
            }
            String cmd = "sh " + MOD + "/tools/modules.sh " + a + " " + id + " 2>&1";
            Payload.Result r = Payload.sh(cmd, 30);
            String out = ((r.out == null ? "" : r.out) + (r.err == null ? "" : r.err)).trim();
            o.put("ok", r.code == 0);
            o.put("action", a);
            o.put("id", id);
            o.put("out", out);
            if (r.code != 0 && out.length() == 0) o.put("error", "modules.sh saiu com código " + r.code);
            return o.toString();
        } catch (Throwable t) {
            try { o.put("ok", false); o.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return o.toString();
        }
    }

    static String installZip(String path) {
        JSONObject o = new JSONObject();
        try {
            String p = path == null ? "" : path.trim();
            if (!p.matches("/[A-Za-z0-9._/-]+\\.zip") || p.contains("..")) {
                o.put("ok", false); o.put("error", "caminho .zip inválido (use absoluto, sem ..)"); return o.toString();
            }
            Payload.Result r = Payload.sh("sh " + MOD + "/tools/modules.sh install '" + p + "' 2>&1", 60);
            String out = ((r.out == null ? "" : r.out) + (r.err == null ? "" : r.err)).trim();
            o.put("ok", r.code == 0);
            o.put("out", out);
            if (r.code != 0 && out.length() == 0) o.put("error", "install saiu com código " + r.code);
            return o.toString();
        } catch (Throwable t) {
            try { o.put("ok", false); o.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return o.toString();
        }
    }

    // ---- complementos: bootguard, knative, selftest -------------------------

    static String bootguard(String action) {
        JSONObject o = new JSONObject();
        try {
            String a = action == null ? "" : action.trim();
            String arg = "reset".equals(a) ? ("reset " + MOD) : "status";
            Payload.Result r = Payload.sh("sh " + DIR + "/tools/bootguard.sh " + arg + " 2>&1", 15);
            String raw = r.out == null ? "" : r.out.trim();
            o.put("ok", r.code == 0);
            o.put("raw", raw);
            Matcher m = Pattern.compile("count=(\\d+)").matcher(raw);
            if (m.find()) o.put("count", Integer.parseInt(m.group(1)));
            m = Pattern.compile("threshold=(\\d+)").matcher(raw);
            if (m.find()) o.put("threshold", Integer.parseInt(m.group(1)));
            m = Pattern.compile("safe_mode=(\\w+)").matcher(raw);
            if (m.find()) o.put("safe_mode", "yes".equals(m.group(1)));
            m = Pattern.compile("boot_id=(\\S+)").matcher(raw);
            if (m.find()) o.put("boot_id", m.group(1));
            m = Pattern.compile("last_confirmed=(.*)$", Pattern.MULTILINE).matcher(raw);
            if (m.find()) o.put("last_confirmed", m.group(1).trim());
            return o.toString();
        } catch (Throwable t) {
            try { o.put("ok", false); o.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return o.toString();
        }
    }

    static String knative() {
        try {
            Payload.Result r = Payload.sh("sh " + DIR + "/tools/knative.sh status 2>&1", 15);
            String out = r.out == null ? "" : r.out.trim();
            int a = out.indexOf('{'), b = out.lastIndexOf('}');
            if (a >= 0 && b > a) return out.substring(a, b + 1);
            JSONObject o = new JSONObject();
            o.put("ok", false);
            o.put("error", out.length() > 0 ? out : "knative sem saída");
            return o.toString();
        } catch (Throwable t) {
            try { JSONObject o = new JSONObject(); o.put("ok", false); o.put("error", String.valueOf(t)); return o.toString(); }
            catch (Throwable ignored) { return "{\"ok\":false}"; }
        }
    }

    static String selftest(String mode) {
        JSONObject o = new JSONObject();
        try {
            String md = mode == null ? "" : mode.trim();
            if (!md.matches("|quick|full|model")) md = "quick";
            Payload.Result r = Payload.sh("sh " + MOD + "/tools/selftest.sh " + (md.length() > 0 ? md : "") + " 2>&1", 90);
            String raw = r.out == null ? "" : r.out;
            JSONArray fails = new JSONArray();
            int pass = 0, fail = 0;
            for (String ln : raw.split("\r?\n")) {
                ln = ln.trim();
                if (ln.startsWith("PASS|")) pass++;
                else if (ln.startsWith("FAIL|")) {
                    fail++;
                    String[] p = ln.split("\\|", 4);
                    if (fails.length() < 40) fails.put((p.length > 1 ? p[1] : "?") + ": " + (p.length > 2 ? p[2] : "") +
                        (p.length > 3 && p[3].length() > 0 ? " — " + p[3] : ""));
                } else if (ln.startsWith("SUMMARY|")) {
                    String[] p = ln.split("\\|");
                    if (p.length >= 3) {
                        try { pass = Integer.parseInt(p[1]); fail = Integer.parseInt(p[2]); } catch (Throwable ignored) {}
                    }
                }
            }
            o.put("ok", r.code == 0 || pass > 0);
            o.put("mode", md.length() > 0 ? md : "quick");
            o.put("pass", pass);
            o.put("fail", fail);
            o.put("fails", fails);
            return o.toString();
        } catch (Throwable t) {
            try { o.put("ok", false); o.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return o.toString();
        }
    }
}
