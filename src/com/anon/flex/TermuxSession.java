// [MAHI68] TermuxSession — sessões PTY persistentes no userland do Termux (bash -i via script).
// cada sessão tem buffer próprio (base/next) para a UI fazer polling incremental sem perder bytes.
package com.anon.flex;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

final class TermuxSession {
    private TermuxSession() {}

    private static final String BASH = Termux.PREFIX + "/bin/bash";
    private static final String SCRIPT = Termux.PREFIX + "/bin/script";
    private static final String KALI_DIR = "/data/adb/anon_kali";
    private static final String KALI_PROOT = KALI_DIR + "/bin/proot";
    private static final String KALI_ROOTFS = KALI_DIR + "/rootfs";
    private static final int MAX_BUF = 220 * 1024;
    private static final int TRIM_TO = 140 * 1024;
    private static final int MAX_READ = 96 * 1024;
    private static final int MAX_ALIVE = 8;

    private static final Map<String, Sess> ALL = new LinkedHashMap<String, Sess>();
    private static int sSeq = 0;

    private static final class Sess {
        String id;
        String mode;
        String title;
        int cols;
        int rows;
        long created;
        long last;
        Process proc;
        Writer in;
        final StringBuilder buf = new StringBuilder();
        int base = 0;
        int total = 0;
        boolean alive = false;
        int exit = Integer.MIN_VALUE;
    }

    private static String q(String s) {
        return "'" + (s == null ? "" : s.replace("'", "'\\''")) + "'";
    }

    private static int clamp(int v, int lo, int hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    private static String pidPath(Sess s) {
        return Termux.HOME + "/.anon_flex_sess_" + s.id + ".pid";
    }

    private static String scriptPath(Sess s) {
        return Termux.HOME + "/.anon_flex_sess_" + s.id + ".sh";
    }

    private static String ttyPath(Sess s) {
        return Termux.HOME + "/.anon_flex_sess_" + s.id + ".tty";
    }

    // sessoes kali: proot no rootfs ja instalado em /data/adb/anon_kali (o mesmo do kali.sh)
    private static String kaliScriptBody(Sess s) {
        String inner = "echo $$ > " + pidPath(s) + " 2>/dev/null; "
                + "tty > " + ttyPath(s) + " 2>/dev/null; "
                + "stty rows " + s.rows + " cols " + s.cols + " 2>/dev/null; "
                + "exec env LD_LIBRARY_PATH="
                + q(KALI_DIR + "/lib:" + Termux.PREFIX + "/lib:/data/data/com.mtklab/files/usr/lib") + " "
                + q(KALI_PROOT) + " -0 -r " + q(KALI_ROOTFS)
                + " -b /dev -b /proc -b /sys -b /dev/urandom"
                + " -b /sdcard:/sdcard -b /data/local/tmp:/tmp"
                + " -w /root"
                + " /usr/bin/env -i HOME=/root USER=root TERM=$TERM LANG=C.UTF-8"
                + " PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin"
                + " /bin/bash -l";
        return "export TERM=xterm-256color\n"
                + "export COLORTERM=truecolor\n"
                + "export LANG=C.UTF-8\n"
                + "exec " + q(SCRIPT) + " -q -c " + q(inner) + " /dev/null\n";
    }

    private static String scriptBody(Sess s) {
        if ("kali".equals(s.mode)) return kaliScriptBody(s);
        String inner = "echo $$ > " + pidPath(s) + " 2>/dev/null; "
                + "tty > " + ttyPath(s) + " 2>/dev/null; "
                + "stty rows " + s.rows + " cols " + s.cols + " 2>/dev/null; "
                + "exec bash -i";
        return "export PREFIX=" + q(Termux.PREFIX) + "\n"
                + "export HOME=" + q(Termux.HOME) + "\n"
                + "export PATH=$PREFIX/bin:/data/adb/ksu/bin:/system/bin:/system/xbin\n"
                + "export TMPDIR=$PREFIX/tmp\n"
                + "export TERM=xterm-256color\n"
                + "export COLORTERM=truecolor\n"
                + "export LANG=C.UTF-8\n"
                + "export LD_LIBRARY_PATH=$PREFIX/lib\n"
                + "if [ \"$(id -u)\" != \"0\" ]; then export LD_PRELOAD=$PREFIX/lib/libtermux-exec.so; fi\n"
                + "export SHELL=$PREFIX/bin/bash\n"
                + "cd \"$HOME\" 2>/dev/null || true\n"
                + "exec " + q(SCRIPT) + " -q -c " + q(inner) + " /dev/null\n";
    }

    private static boolean writeScript(Sess s) {
        try {
            String b64 = android.util.Base64.encodeToString(
                    scriptBody(s).getBytes(StandardCharsets.UTF_8), android.util.Base64.NO_WRAP);
            String path = scriptPath(s);
            String cmd = "mkdir -p " + q(Termux.HOME) + " 2>/dev/null; "
                    + "printf '%s' " + q(b64) + " | base64 -d > " + q(path)
                    + " && chmod 755 " + q(path)
                    + " && chown 10305:10305 " + q(path) + " 2>/dev/null; true";
            Payload.Result r = Payload.sh(cmd, 10);
            return r.code == 0;
        } catch (Throwable t) {
            return false;
        }
    }

    private static String termuxUid() {
        try {
            Payload.Result r = Payload.sh("stat -c %u " + q(Termux.HOME) + " 2>/dev/null", 5);
            if (r.out != null && r.out.trim().matches("[0-9]+")) return r.out.trim();
        } catch (Throwable ignored) {}
        return "10305";
    }

    static String start(String mode, int cols, int rows, String title) {
        JSONObject o = new JSONObject();
        try {
            cols = clamp(cols, 20, 200);
            rows = clamp(rows, 6, 90);
            String mm = mode == null ? "" : mode.trim();
            String m = "root".equalsIgnoreCase(mm) ? "root" : ("kali".equalsIgnoreCase(mm) ? "kali" : "termux");
            if (!Termux.installedCached()) {
                o.put("ok", false);
                o.put("error", "termux nao instalado");
                return o.toString();
            }
            if ("kali".equals(m)) {
                Payload.Result kr = Payload.sh("[ -x " + q(KALI_PROOT) + " ] && [ -e " + q(KALI_ROOTFS + "/bin/bash") + " ] && echo ok", 5);
                if (kr.out == null || kr.out.indexOf("ok") < 0) {
                    o.put("ok", false);
                    o.put("error", "kali nao instalado (instale na aba build)");
                    return o.toString();
                }
            }
            synchronized (ALL) {
                int alive = 0;
                for (Sess s0 : ALL.values()) if (s0.alive) alive++;
                if (alive >= MAX_ALIVE) {
                    o.put("ok", false);
                    o.put("error", "limite de " + MAX_ALIVE + " sessoes ativas");
                    return o.toString();
                }
                Sess old = null;
                for (Sess s0 : ALL.values()) { if (!s0.alive) old = s0; break; }
                if (old != null && ALL.size() > 16) ALL.remove(old.id);
                String id = "s" + (++sSeq);
                final Sess s = new Sess();
                s.id = id;
                s.mode = m;
                s.title = title == null || title.trim().length() == 0 ? ("kali".equals(m) ? "kali" : "bash") : title.trim();
                s.cols = cols;
                s.rows = rows;
                s.created = System.currentTimeMillis();
                s.last = s.created;
                ALL.put(id, s);
                if (!writeScript(s)) {
                    ALL.remove(id);
                    o.put("ok", false);
                    o.put("error", "nao consegui escrever o script da sessao");
                    return o.toString();
                }
                String inner = "exec " + BASH + " " + scriptPath(s);
                String shellCmd = "root".equals(m)
                        ? inner
                        : "exec su " + termuxUid() + " -g " + termuxUid() + " -G 3003 -c " + q(inner);
                ProcessBuilder pb = new ProcessBuilder("su", "-c", shellCmd);
                pb.redirectErrorStream(true);
                final Process p = pb.start();
                s.proc = p;
                s.in = new OutputStreamWriter(p.getOutputStream(), StandardCharsets.UTF_8);
                s.alive = true;
                Thread rd = new Thread(new Runnable() {
                    public void run() {
                        InputStreamReader r = null;
                        int rc = -1;
                        try {
                            r = new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8);
                            char[] c = new char[4096];
                            int n;
                            while ((n = r.read(c)) > 0) {
                                synchronized (s) {
                                    s.buf.append(c, 0, n);
                                    s.total += n;
                                    s.last = System.currentTimeMillis();
                                    if (s.buf.length() > MAX_BUF) {
                                        int cut = s.buf.length() - TRIM_TO;
                                        s.buf.delete(0, cut);
                                        s.base += cut;
                                    }
                                }
                            }
                        } catch (Throwable ignored) {
                        } finally {
                            try { if (r != null) r.close(); } catch (Throwable ignored) {}
                            try { rc = p.waitFor(); } catch (Throwable ignored) {}
                            synchronized (s) {
                                s.alive = false;
                                s.exit = rc;
                                if (s.proc == p) { s.proc = null; s.in = null; }
                                String note = "\r\n[processo encerrado" + (rc >= 0 ? " rc=" + rc : "") + "]\r\n";
                                s.buf.append(note);
                                s.total += note.length();
                                s.last = System.currentTimeMillis();
                            }
                        }
                    }
                }, "anon-termux-sess-" + id);
                rd.setDaemon(true);
                rd.start();
                o.put("ok", true);
                o.put("id", id);
                o.put("mode", m);
                o.put("cols", cols);
                o.put("rows", rows);
                o.put("title", s.title);
                return o.toString();
            }
        } catch (Throwable t) {
            try { o.put("ok", false); o.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return o.toString();
        }
    }

    static String send(String id, String data) {
        JSONObject o = new JSONObject();
        try {
            Sess s;
            synchronized (ALL) { s = ALL.get(id == null ? "" : id.trim()); }
            if (s == null) { o.put("ok", false); o.put("error", "sessao nao encontrada"); return o.toString(); }
            synchronized (s) {
                if (!s.alive || s.in == null) { o.put("ok", false); o.put("error", "sessao encerrada"); return o.toString(); }
                if (data == null) data = "";
                if (data.length() > 16000) data = data.substring(0, 16000);
                s.in.write(data);
                s.in.flush();
                s.last = System.currentTimeMillis();
            }
            o.put("ok", true);
            return o.toString();
        } catch (Throwable t) {
            try { o.put("ok", false); o.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return o.toString();
        }
    }

    static String read(String id, long since) {
        JSONObject o = new JSONObject();
        try {
            Sess s;
            synchronized (ALL) { s = ALL.get(id == null ? "" : id.trim()); }
            if (s == null) { o.put("ok", false); o.put("error", "sessao nao encontrada"); return o.toString(); }
            synchronized (s) {
                int len = s.buf.length();
                int from = (int) (since - s.base);
                boolean dropped = false;
                if (from < 0) { from = 0; dropped = true; }
                if (from > len) from = len;
                if (len - from > MAX_READ) { from = len - MAX_READ; dropped = true; }
                o.put("ok", true);
                o.put("data", s.buf.substring(from));
                o.put("base", s.base);
                o.put("next", s.base + len);
                o.put("dropped", dropped);
                o.put("alive", s.alive);
                o.put("exit", s.exit);
                return o.toString();
            }
        } catch (Throwable t) {
            try { o.put("ok", false); o.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return o.toString();
        }
    }

    static String resize(String id, int cols, int rows) {
        JSONObject o = new JSONObject();
        try {
            cols = clamp(cols, 20, 220);
            rows = clamp(rows, 6, 100);
            Sess s;
            synchronized (ALL) { s = ALL.get(id == null ? "" : id.trim()); }
            if (s == null) { o.put("ok", false); o.put("error", "sessao nao encontrada"); return o.toString(); }
            synchronized (s) {
                if (!s.alive) { o.put("ok", false); o.put("error", "sessao encerrada"); return o.toString(); }
                s.cols = cols;
                s.rows = rows;
            }
            String tp = ttyPath(s);
            String cmd = "T=$(cat " + q(tp) + " 2>/dev/null); "
                    + "if [ -n \"$T\" ] && [ -c \"$T\" ]; then "
                    + "stty -F \"$T\" rows " + rows + " cols " + cols + " 2>/dev/null && echo ok; fi";
            Payload.Result r = Payload.sh(cmd, 5);
            boolean applied = r.out != null && r.out.indexOf("ok") >= 0;
            o.put("ok", true);
            o.put("applied", applied);
            o.put("cols", cols);
            o.put("rows", rows);
            return o.toString();
        } catch (Throwable t) {
            try { o.put("ok", false); o.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return o.toString();
        }
    }

    static String list() {
        JSONObject o = new JSONObject();
        try {
            JSONArray arr = new JSONArray();
            synchronized (ALL) {
                List<Sess> copy = new ArrayList<Sess>(ALL.values());
                for (Sess s : copy) {
                    synchronized (s) {
                        JSONObject j = new JSONObject();
                        j.put("id", s.id);
                        j.put("mode", s.mode);
                        j.put("title", s.title);
                        j.put("cols", s.cols);
                        j.put("rows", s.rows);
                        j.put("alive", s.alive);
                        j.put("created", s.created);
                        j.put("last", s.last);
                        j.put("base", s.base);
                        j.put("next", s.base + s.buf.length());
                        arr.put(j);
                    }
                }
            }
            o.put("ok", true);
            o.put("sessions", arr);
            return o.toString();
        } catch (Throwable t) {
            try { o.put("ok", false); o.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return o.toString();
        }
    }

    static String stop(String id) {
        JSONObject o = new JSONObject();
        try {
            Sess s;
            synchronized (ALL) { s = ALL.remove(id == null ? "" : id.trim()); }
            if (s == null) { o.put("ok", true); o.put("removed", false); return o.toString(); }
            Process p;
            Writer w;
            String pid = pidPath(s), script = scriptPath(s), ttyf = ttyPath(s);
            synchronized (s) {
                p = s.proc;
                w = s.in;
                s.proc = null;
                s.in = null;
                s.alive = false;
            }
            if (w != null) { try { w.write("exit\r"); w.flush(); } catch (Throwable ignored) {} }
            if (p != null) {
                try { if (!p.waitFor(250, TimeUnit.MILLISECONDS)) p.destroy(); } catch (Throwable ignored) {}
                try { if (!p.waitFor(250, TimeUnit.MILLISECONDS)) p.destroyForcibly(); } catch (Throwable ignored) {}
            }
            try {
                Payload.sh("P=" + q(pid) + "; [ -f \"$P\" ] && kill $(cat \"$P\") 2>/dev/null; rm -f " + q(pid) + " " + q(script) + " " + q(ttyf) + " 2>/dev/null; true", 5);
            } catch (Throwable ignored) {}
            o.put("ok", true);
            o.put("removed", true);
            return o.toString();
        } catch (Throwable t) {
            try { o.put("ok", false); o.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return o.toString();
        }
    }

    static String stopAll() {
        JSONObject o = new JSONObject();
        try {
            List<String> ids = new ArrayList<String>();
            synchronized (ALL) { ids.addAll(ALL.keySet()); }
            for (int i = 0; i < ids.size(); i++) stop(ids.get(i));
            o.put("ok", true);
            o.put("stopped", ids.size());
            return o.toString();
        } catch (Throwable t) {
            try { o.put("ok", false); o.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return o.toString();
        }
    }

    static String testResize(String mode) {
        JSONObject o = new JSONObject();
        String id = null;
        try {
            String sr = start(mode == null || mode.trim().length() == 0 ? "termux" : mode.trim(), 80, 24, "resizetest");
            JSONObject so = new JSONObject(sr);
            if (!so.optBoolean("ok", false)) return sr;
            id = so.optString("id", "");
            Thread.sleep(1600);
            resize(id, 100, 30);
            Thread.sleep(500);
            send(id, "stty size; echo MARK2\r");
            Thread.sleep(1500);
            JSONObject ro = new JSONObject(read(id, 0));
            String data = ro.optString("data", "");
            o.put("ok", true);
            o.put("id", id);
            o.put("applied", data.indexOf("30 100") >= 0);
            o.put("data", data);
            stop(id);
            return o.toString();
        } catch (Throwable t) {
            if (id != null) try { stop(id); } catch (Throwable ignored) {}
            try { o.put("ok", false); o.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return o.toString();
        }
    }

    // ciclo completo para teste headless via CLI
    static String testCycle(String mode) {
        JSONObject o = new JSONObject();
        String id = null;
        try {
            String sr = start(mode, 80, 24, "test");
            JSONObject so = new JSONObject(sr);
            if (!so.optBoolean("ok", false)) return sr;
            id = so.optString("id", "");
            Thread.sleep(1800);
            send(id, "echo SESS_OK; tty; python3 -V; node -v; echo PREFIX=$PREFIX; echo UID=$(id -u)\r");
            Thread.sleep(3200);
            JSONObject ro = new JSONObject(read(id, 0));
            o.put("ok", true);
            o.put("id", id);
            o.put("mode", so.optString("mode", mode));
            o.put("alive", ro.optBoolean("alive", false));
            o.put("data", ro.optString("data", ""));
            stop(id);
            return o.toString();
        } catch (Throwable t) {
            if (id != null) try { stop(id); } catch (Throwable ignored) {}
            try { o.put("ok", false); o.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return o.toString();
        }
    }
}
