// [MAHI68] Termux — terminal embutido rodando no userland real do Termux (prefix, home, pacotes).
// modo "termux": executa com o UID do Termux (pkg/apt funcionam); modo "root": UID 0.
package com.anon.flex;

import android.app.Activity;
import android.os.SystemClock;

import org.json.JSONArray;
import org.json.JSONObject;

final class Termux {
    private Termux() {}

    static final String PREFIX = "/data/data/com.termux/files/usr";
    static final String HOME = "/data/data/com.termux/files/home";
    private static final String ROOT_STATE = "/data/adb/anon_phone";
    private static final String BASH = PREFIX + "/bin/bash";

    private static String q(String s) {
        return "'" + (s == null ? "" : s.replace("'", "'\\''")) + "'";
    }

    private static String ter(String s) {
        return s == null ? "" : s.trim();
    }

    private static boolean installed() {
        try {
            Payload.Result r = Payload.sh("[ -x " + q(BASH) + " ] && echo 1 || echo 0", 8);
            return r.out != null && r.out.trim().contains("1");
        } catch (Throwable t) { return false; }
    }

    static String info() {
        JSONObject o = new JSONObject();
        try {
            String script =
                    "P=" + q(PREFIX) + "; H=" + q(HOME) + "; "
                    + "[ -x " + q(BASH) + " ] && echo termux=1 || echo termux=0; "
                    + "echo bins=$(ls $P/bin 2>/dev/null | wc -l | tr -d ' '); "
                    + "echo uid=$(stat -c %u $H 2>/dev/null); "
                    + "echo version=$(dumpsys package com.termux 2>/dev/null | grep -m1 versionName= | cut -d= -f2); "
                    + "C=$(cat $H/.anon_flex_cwd 2>/dev/null); [ -n \"$C\" ] && echo cwd=$C; "
                    + "for x in pkg apt python3 node git clang java javac gradle ssh vim nano curl wget; do [ -x $P/bin/$x ] && echo tool_$x=1; done; "
                    + "echo checking=1";
            Payload.Result r = Payload.sh(script, 15);
            JSONArray tools = new JSONArray();
            boolean isTermux = false;
            JSONObject v = new JSONObject();
            if (r.out != null) {
                String[] lines = r.out.split("\\n");
                for (int i = 0; i < lines.length; i++) {
                    String ln = lines[i].trim();
                    int eq = ln.indexOf('=');
                    if (eq <= 0) continue;
                    String k = ln.substring(0, eq), val = ln.substring(eq + 1);
                    if ("termux".equals(k)) isTermux = "1".equals(val);
                    else if ("bins".equals(k)) { try { o.put("bins", Integer.parseInt(val)); } catch (Throwable ignored) {} }
                    else if ("uid".equals(k)) o.put("uid", val);
                    else if ("version".equals(k)) o.put("version", val);
                    else if ("cwd".equals(k)) o.put("cwd", val);
                    else if (k.startsWith("tool_")) tools.put(k.substring(5));
                    else if (ln.equals("checking=1")) v.put("end", true);
                }
            }
            o.put("ok", true);
            o.put("installed", isTermux);
            sInstalled = isTermux ? 1 : 0;
            o.put("prefix", PREFIX);
            o.put("home", HOME);
            o.put("tools", tools);
            if (!isTermux) o.put("error", "termux nao encontrado em " + PREFIX);
            return o.toString();
        } catch (Throwable t) {
            try { o.put("ok", false); o.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return o.toString();
        }
    }

    static String open() {
        JSONObject o = new JSONObject();
        try {
            Payload.Result r = Payload.sh("am start -n com.termux/.HomeActivity 2>&1", 10);
            o.put("ok", r.code == 0);
            o.put("out", r.out == null ? "" : r.out.trim());
            if (r.err != null && r.err.trim().length() > 0) o.put("err", r.err.trim());
        } catch (Throwable t) {
            try { o.put("ok", false); o.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
        }
        return o.toString();
    }

    static String run(Activity a, String cmd, String mode) {
        JSONObject o = new JSONObject();
        long t0 = SystemClock.elapsedRealtime();
        try {
            String raw = ter(cmd);
            if (raw.length() == 0) { o.put("ok", false); o.put("error", "comando vazio"); return o.toString(); }
            if (raw.length() > 8000) raw = raw.substring(0, 8000);
            if (!installed()) { o.put("ok", false); o.put("error", "termux nao instalado"); return o.toString(); }
            boolean root = "root".equalsIgnoreCase(ter(mode));
            String cwdFile = root ? ROOT_STATE + "/termux.root.cwd" : HOME + "/.anon_flex_cwd";
            String envFile = root ? ROOT_STATE + "/termux.root.env" : HOME + "/.anon_flex_env";

            String envSetup = "export PREFIX=" + q(PREFIX)
                    + " HOME=" + q(HOME)
                    + " PATH=" + q(PREFIX + "/bin:/data/adb/ksu/bin:/system/bin:/system/xbin")
                    + " TMPDIR=" + q(PREFIX + "/tmp")
                    + " TERM=xterm-256color COLORTERM=truecolor LANG=C.UTF-8"
                    + " LD_LIBRARY_PATH=" + q(PREFIX + "/lib");
            if (!root) envSetup += " LD_PRELOAD=" + q(PREFIX + "/lib/libtermux-exec.so");
            envSetup += "; ";

            boolean envAdd = raw.startsWith("export ") || raw.startsWith("unset ");
            String envPre = envAdd ? ("printf '%s\\n' " + q(raw) + " >> " + q(envFile) + " 2>/dev/null; ") : "";
            String script = ". " + q(envFile) + " 2>/dev/null; "
                    + "cd \"$(cat " + q(cwdFile) + " 2>/dev/null)\" 2>/dev/null || cd " + q(HOME) + "; "
                    + envPre
                    + raw + "\n"
                    + "__anon_rc=$?; pwd > " + q(cwdFile) + " 2>/dev/null; exit $__anon_rc";
            String inner = envSetup + "exec " + q(BASH) + " -c " + q(script);
            String uid = "10305";
            try {
                Payload.Result ur = Payload.sh("stat -c %u " + q(HOME) + " 2>/dev/null", 5);
                if (ur.out != null && ur.out.trim().matches("[0-9]+")) uid = ur.out.trim();
            } catch (Throwable ignored) {}
            String full = root ? inner : ("su " + uid + " -g " + uid + " -G 3003 -c " + q(inner));
            Payload.Result r = Payload.sh(full, 180);
            String cwd = HOME;
            try {
                Payload.Result cr = Payload.sh("cat " + q(cwdFile) + " 2>/dev/null", 5);
                if (cr.out != null && cr.out.trim().length() > 0) cwd = cr.out.trim();
            } catch (Throwable ignored) {}
            o.put("ok", true);
            o.put("code", r.code);
            o.put("out", r.out == null ? "" : r.out);
            o.put("err", r.err == null ? "" : r.err);
            o.put("cwd", cwd);
            o.put("mode", root ? "root" : "termux");
            o.put("ms", SystemClock.elapsedRealtime() - t0);
            if (envAdd) o.put("note", "salvo no ambiente das próximas execuções");
            return o.toString();
        } catch (Throwable t) {
            try { o.put("ok", false); o.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return o.toString();
        }
    }

    // ---- cache de instalação + pacotes + catálogo de ferramentas do HOME ----

    private static volatile int sInstalled = -1;

    static boolean installedCached() {
        if (sInstalled < 0) sInstalled = installed() ? 1 : 0;
        return sInstalled == 1;
    }

    static String pkgs() {
        JSONObject o = new JSONObject();
        try {
            String script = "P=" + q(PREFIX) + "; H=" + q(HOME) + "; "
                    + "export PREFIX=$P HOME=$H PATH=$P/bin:/system/bin LD_LIBRARY_PATH=$P/lib; "
                    + "if command -v dpkg-query >/dev/null 2>&1; then "
                    + "dpkg-query -W -f='${Package}\\t${Version}\\n' 2>/dev/null; "
                    + "else pkg list-installed 2>/dev/null; fi";
            Payload.Result r = Payload.sh(script, 25);
            JSONArray arr = new JSONArray();
            if (r.out != null) {
                String[] lines = r.out.split("\\n");
                for (int i = 0; i < lines.length && arr.length() < 3000; i++) {
                    String ln = lines[i].trim();
                    if (ln.length() == 0) continue;
                    String name = "", ver = "";
                    int tab = ln.indexOf('\t');
                    if (tab > 0) {
                        name = ln.substring(0, tab).trim();
                        ver = ln.substring(tab + 1).trim();
                    } else {
                        int sp = ln.indexOf(' ');
                        String first = sp > 0 ? ln.substring(0, sp) : ln;
                        int slash = first.indexOf('/');
                        name = slash > 0 ? first.substring(0, slash) : first;
                        ver = sp > 0 ? ln.substring(sp + 1).trim() : "";
                    }
                    if (name.length() == 0) continue;
                    JSONObject j = new JSONObject();
                    j.put("name", name);
                    j.put("version", ver);
                    arr.put(j);
                }
            }
            o.put("ok", true);
            o.put("count", arr.length());
            o.put("pkgs", arr);
            return o.toString();
        } catch (Throwable t) {
            try { o.put("ok", false); o.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return o.toString();
        }
    }

    static String tools() {
        JSONObject o = new JSONObject();
        try {
            String H = q(HOME);
            String sh = "H=" + H + "\n"
                    + "[ -d \"$H\" ] || exit 0\n"
                    + "for d in \"$H\"/*; do\n"
                    + "  [ -d \"$d\" ] || continue\n"
                    + "  n=$(basename \"$d\")\n"
                    + "  case \"$n\" in node_modules|.git|.cache|.local|.config|.anon*|bin|storage|tmp) continue;; esac\n"
                    + "  entry=\"\"\n"
                    + "  for c in \"$d/$n\" \"$d/$n.sh\" \"$d/run.sh\" \"$d/start.sh\" \"$d/MainMenu.py\" \"$d/main.py\" \"$d/instahack.sh\"; do\n"
                    + "    [ -f \"$c\" ] && { entry=\"$c\"; break; }\n"
                    + "  done\n"
                    + "  if [ -z \"$entry\" ]; then entry=$(find \"$d\" -maxdepth 2 -type f \\( -name '*.sh' -o -name '*.py' -o -perm -u+x \\) 2>/dev/null | head -1); fi\n"
                    + "  readme=\"\"\n"
                    + "  for rm in README.md README readme.md README.txt README.MD; do\n"
                    + "    [ -f \"$d/$rm\" ] && { readme=\"$d/$rm\"; break; }\n"
                    + "  done\n"
                    + "  desc=\"\"\n"
                    + "  if [ -n \"$readme\" ]; then desc=$(grep -m1 -v '^[[:space:]]*$' \"$readme\" 2>/dev/null | tr -d '\\r' | tr '\\n|' '  ' | cut -c1-120); fi\n"
                    + "  echo \"TOOL|$n|$d|$entry|$readme|$desc|dir\"\n"
                    + "done\n"
                    + "for f in \"$H\"/*; do\n"
                    + "  [ -f \"$f\" ] || continue\n"
                    + "  case \"$f\" in *.sh|*.py) ;; *) [ -x \"$f\" ] || continue;; esac\n"
                    + "  n=$(basename \"$f\")\n"
                    + "  echo \"TOOL|$n|$H|$f|||file\"\n"
                    + "done\n";
            Payload.Result r = Payload.sh(sh, 25);
            JSONArray arr = new JSONArray();
            java.util.HashSet<String> seen = new java.util.HashSet<String>();
            if (r.out != null) {
                String[] lines = r.out.split("\\n");
                for (int i = 0; i < lines.length && arr.length() < 80; i++) {
                    String ln = lines[i].trim();
                    if (!ln.startsWith("TOOL|")) continue;
                    String[] p = ln.split("\\|", -1);
                    if (p.length < 7) continue;
                    String name = p[1], path = p[2], entry = p[3], readme = p[4], desc = p[5], kind = p[6];
                    String k = path + "|" + entry;
                    if (!seen.add(k)) continue;
                    JSONObject j = new JSONObject();
                    j.put("name", name);
                    j.put("path", path);
                    j.put("entry", entry);
                    j.put("readme", readme);
                    j.put("desc", desc);
                    j.put("kind", kind);
                    arr.put(j);
                }
            }
            o.put("ok", true);
            o.put("count", arr.length());
            o.put("tools", arr);
            return o.toString();
        } catch (Throwable t) {
            try { o.put("ok", false); o.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return o.toString();
        }
    }

    static String toolRead(String path) {
        JSONObject o = new JSONObject();
        try {
            String p = path == null ? "" : path.trim();
            boolean safe = p.length() > 0 && p.length() < 400 && !p.contains("..");
            if (safe) {
                for (int i = 0; i < p.length(); i++) {
                    char c = p.charAt(i);
                    if (c < 0x20 || c == 0x7f) { safe = false; break; }
                }
            }
            if (safe && !(p.startsWith(HOME + "/") || p.startsWith(PREFIX + "/")
                    || p.startsWith(ROOT_STATE + "/") || p.startsWith("/sdcard/Download/MTK/"))) {
                safe = false;
            }
            if (!safe) {
                o.put("ok", false);
                o.put("error", "caminho fora das areas permitidas");
                return o.toString();
            }
            Payload.Result r = Payload.sh("head -c 8000 -- " + q(p) + " 2>/dev/null", 8);
            o.put("ok", true);
            o.put("path", p);
            o.put("text", r.out == null ? "" : r.out);
            return o.toString();
        } catch (Throwable t) {
            try { o.put("ok", false); o.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return o.toString();
        }
    }
}
