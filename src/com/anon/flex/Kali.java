// [MAHI68] Kali — Kali Linux (proot) automático + exec direto no Termux via root.
package com.anon.flex;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;

final class Kali {
    private Kali() {}

    static final String DIR = "/data/adb/anon_kali";
    static final String SH = "/data/adb/anon_phone/tools/kali.sh";
    private static final String TERMUX_P = "/data/data/com.termux/files/usr";
    private static final String TERMUX_H = "/data/data/com.termux/files/home";

    private static String q(String s) {
        return "'" + (s == null ? "" : s.replace("'", "'\\''")) + "'";
    }

    private static String script() {
        return "sh " + q(SH);
    }

    private static JSONObject runJson(String cmd, int timeoutSec) {
        JSONObject o = new JSONObject();
        try {
            Payload.Result r = Payload.sh(cmd, timeoutSec);
            o.put("ok", r.code == 0);
            o.put("code", r.code);
            o.put("out", r.out);
            o.put("err", r.err);
        } catch (Throwable t) {
            try { o.put("ok", false); o.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
        }
        return o;
    }

    static String status() {
        JSONObject o = new JSONObject();
        try {
            Payload.Result r = Payload.sh(script() + " status", 20);
            String out = r.out == null ? "" : r.out;
            o.put("ok", true);
            o.put("state", "none");
            o.put("rootfs", false);
            int logIdx = out.indexOf("--- log ---");
            String head = logIdx >= 0 ? out.substring(0, logIdx) : out;
            for (String ln : head.split("\\n")) {
                int eq = ln.indexOf('=');
                if (eq <= 0) continue;
                String k = ln.substring(0, eq).trim();
                String v = ln.substring(eq + 1).trim();
                if ("STATE".equals(k)) o.put("state", v);
                else if ("ROOTFS".equals(k)) o.put("rootfs", "1".equals(v));
                else if ("PROOT".equals(k)) o.put("proot", v.length() > 0);
                else if ("SIZE_MB".equals(k)) {
                    try { o.put("sizeMb", Long.parseLong(v)); } catch (Throwable ignored) {}
                } else if ("PRESET".equals(k)) o.put("preset", v);
                else if ("DIR".equals(k)) o.put("dir", v);
            }
            if (logIdx >= 0) o.put("log", out.substring(logIdx + 9).trim());
            if (r.err != null && r.err.trim().length() > 0) o.put("err", r.err.trim());
        } catch (Throwable t) {
            try { o.put("ok", false); o.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
        }
        return o.toString();
    }

    static String install() {
        return runJson(script() + " install", 20).toString();
    }

    static String exec(String cmd) {
        String c = cmd == null ? "" : cmd.trim();
        if (c.length() == 0) return "{\"ok\":false,\"error\":\"comando vazio\"}";
        return runJson(script() + " exec " + q(c), 90).toString();
    }

    static String preset(String name) {
        String n = name == null ? "" : name.trim();
        if (!n.matches("base|recon|web|vuln")) return "{\"ok\":false,\"error\":\"preset inválido (base|recon|web|vuln)\"}";
        return runJson(script() + " preset " + n, 240).toString();
    }

    static String remove() {
        return runJson(script() + " remove", 30).toString();
    }

    // run a command with Termux's own userland (java, python3, node, clang, gradle, git…)
    static String termux(String cmd) {
        JSONObject o = new JSONObject();
        try {
            String c = cmd == null ? "" : cmd.trim();
            if (c.length() == 0) { o.put("ok", false); o.put("error", "comando vazio"); return o.toString(); }
            String full = "cd " + q(TERMUX_H) + " 2>/dev/null; "
                    + "export PREFIX=" + q(TERMUX_P) + " HOME=" + q(TERMUX_H)
                    + " LD_LIBRARY_PATH=" + q(TERMUX_P + "/lib")
                    + " PATH=" + q(TERMUX_P + "/bin:/data/adb/ksu/bin:/system/bin:/system/xbin")
                    + " TMPDIR=/data/local/tmp TERM=xterm-256color; "
                    + c;
            Payload.Result r = Payload.sh(full, 60);
            o.put("ok", r.code == 0);
            o.put("code", r.code);
            o.put("out", r.out);
            o.put("err", r.err);
        } catch (Throwable t) {
            try { o.put("ok", false); o.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
        }
        return o.toString();
    }

    // ---- generic downloader (background curl, state in /data/adb/anon_phone/dl) ----

    static String dlStart(String url, String name) {
        JSONObject o = new JSONObject();
        try {
            String u = url == null ? "" : url.trim();
            if (!u.startsWith("http://") && !u.startsWith("https://")) {
                o.put("ok", false); o.put("error", "url precisa http(s)"); return o.toString();
            }
            String n = name == null ? "" : name.trim().replaceAll("[^A-Za-z0-9._-]", "");
            String cmd = "sh /data/adb/anon_phone/tools/dl.sh start " + q(u) + (n.length() > 0 ? " " + q(n) : "");
            Payload.Result r = Payload.sh(cmd, 15);
            o.put("ok", r.code == 0);
            o.put("out", r.out);
            if (r.err != null && r.err.trim().length() > 0) o.put("err", r.err.trim());
        } catch (Throwable t) {
            try { o.put("ok", false); o.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
        }
        return o.toString();
    }

    static String dlStatus() {
        JSONObject o = new JSONObject();
        try {
            Payload.Result r = Payload.sh("sh /data/adb/anon_phone/tools/dl.sh status", 15);
            String out = r.out == null ? "" : r.out;
            String st = "none";
            int li = out.indexOf("--- log ---");
            String head = li >= 0 ? out.substring(0, li) : out;
            for (String ln : head.split("\\n")) {
                String t = ln.trim();
                if (t.startsWith("STATE=")) st = t.substring(6).trim();
            }
            o.put("ok", true);
            o.put("state", st);
            if (li >= 0) o.put("log", out.substring(li + 9).trim());
        } catch (Throwable t) {
            try { o.put("ok", false); o.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
        }
        return o.toString();
    }

    static String presets() {
        JSONArray a = new JSONArray();
        try {
            String[][] list = {
                {"recon", "nmap, dnsutils, netcat, whois, curl, iproute2"},
                {"web", "whatweb, dirb, sqlmap, nmap, netcat"},
                {"vuln", "git, build-essential, python3, pip, jq"},
                {"base", "curl, wget, dnsutils, net-tools"}
            };
            for (String[] p : list) {
                JSONObject o = new JSONObject();
                o.put("name", p[0]);
                o.put("pkgs", p[1]);
                a.put(o);
            }
        } catch (Throwable ignored) {}
        return a.toString();
    }
}
