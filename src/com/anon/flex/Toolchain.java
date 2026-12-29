// [MAHI68] Toolchain — on-device compile/decompile through the Termux JDK (javac, D8, smali/baksmali).
// The toolchain jars live in /data/adb/anon_toolchain (outside the payload dir, survives updates).
package com.anon.flex;

import android.app.Activity;
import android.util.Base64;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class Toolchain {
    private Toolchain() {}

    static final String TC = "/data/adb/anon_toolchain";
    static final String ENV = TC + "/env.sh";
    static final String LIB = TC + "/lib";
    static final String WORK = "/data/local/tmp/anon-tc";
    static final String OUT = "/sdcard/Download/anon-flex/tc";

    private static final int MAX_SRC = 300 * 1024;
    private static final long MAX_DEX_RETURN = 400 * 1024;

    private static final Pattern CLASS_DECL = Pattern.compile(
            "\\b(?:public\\s+)?(?:final\\s+)?class\\s+([A-Za-z_$][A-Za-z0-9_$]*)");
    private static final Pattern SMALI_CLASS = Pattern.compile(
            "\\.class\\s+[^\\n]*?(L[^;\\s]+;)");

    private static String shq(String s) {
        return "'" + (s == null ? "" : s.replace("'", "'\\''")) + "'";
    }

    private static String pre() {
        return "set +e; . " + ENV + " >/dev/null 2>&1; "
                + "CP=" + LIB + "/smali.jar:" + LIB + "/baksmali.jar:" + LIB + "/dexlib2.jar:"
                + LIB + "/util.jar:" + LIB + "/antlr.jar:" + LIB + "/guava.jar:" + LIB + "/jcommander.jar; ";
    }

    private static String outJson(boolean ok, String key, String value) {
        JSONObject o = new JSONObject();
        try {
            o.put("ok", ok);
            if (key != null) o.put(key, value);
        } catch (Throwable ignored) {}
        return o.toString();
    }

    private static String between(String s, String start, String end) {
        if (s == null) return "";
        int i = s.indexOf(start);
        if (i < 0) return "";
        i += start.length();
        int j = end == null ? -1 : s.indexOf(end, i);
        String r = j < 0 ? s.substring(i) : s.substring(i, j);
        return r;
    }

    static String status() {
        String cmd = "set +e; . " + ENV + " >/dev/null 2>&1; "
                + "echo JAVA=$(command -v java 2>/dev/null); "
                + "echo JVER=$(java -version 2>&1 | head -1); "
                + "echo JAVAC=$(command -v javac 2>/dev/null); "
                + "for j in smali baksmali dexlib2 util antlr guava jcommander r8 android; do "
                + " if [ -f " + LIB + "/$j.jar ]; then echo T_$j=1; else echo T_$j=0; fi; done; "
                + "echo WORK=$([ -d /data/local/tmp ] && echo yes || echo no)";
        Payload.Result r = Payload.sh(cmd, 15);
        JSONObject o = new JSONObject();
        try {
            o.put("ok", true);
            o.put("raw", r.out);
            o.put("env", new File(ENV).isFile());
            o.put("lib", new File(LIB).isDirectory());
            String[] lines = (r.out == null ? "" : r.out).split("\\n");
            for (String ln : lines) {
                int eq = ln.indexOf('=');
                if (eq <= 0) continue;
                o.put(ln.substring(0, eq).trim(), ln.substring(eq + 1).trim());
            }
            o.put("java", !o.optString("JAVA", "").isEmpty());
            o.put("javac", !o.optString("JAVAC", "").isEmpty());
            o.put("smali", "1".equals(o.optString("T_smali", "")) && "1".equals(o.optString("T_baksmali", "")));
            o.put("d8", "1".equals(o.optString("T_r8", "")) && "1".equals(o.optString("T_android", "")));
        } catch (Throwable t) {
            try { o.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
        }
        return o.toString();
    }

    // javac -> D8 -> classes.dex
    static String compileJava(String name, String src) {
        JSONObject o = new JSONObject();
        try {
            if (src == null || src.trim().length() == 0) return outJson(false, "error", "código vazio");
            if (src.length() > MAX_SRC) return outJson(false, "error", "código muito grande (max " + MAX_SRC + ")");
            String cls = name == null ? "" : name.trim().replaceAll("[^A-Za-z0-9_$]", "");
            Matcher m = CLASS_DECL.matcher(src);
            if (m.find()) {
                String found = m.group(1);
                if (cls.length() == 0) cls = found;
                // javac requires the file name match the public class; trust the declaration
                cls = found;
            }
            if (cls.length() == 0) return outJson(false, "error", "declara uma classe no código");
            String b64 = Base64.encodeToString(src.getBytes("UTF-8"), Base64.NO_WRAP);
            String stamp = Long.toString(System.currentTimeMillis(), 36);
            String saved = OUT + "/" + cls + "-" + stamp + ".dex";
            String cmd = pre()
                    + "rm -rf " + WORK + " && mkdir -p " + WORK + "/src " + WORK + "/cls " + WORK + "/out; "
                    + "printf '%s' '" + b64 + "' | base64 -d > " + WORK + "/src/" + cls + ".java; "
                    + "javac -nowarn -J-Xmx256m -d " + WORK + "/cls " + WORK + "/src/" + cls + ".java > " + WORK + "/javac.out 2>&1; JRC=$?; "
                    + "if [ $JRC -ne 0 ]; then echo __ERR__; echo JAVAC; tail -c 3000 " + WORK + "/javac.out; echo __END__; exit 0; fi; "
                    + "find " + WORK + "/cls -name '*.class' > " + WORK + "/cls.lst; "
                    + "java -Xmx256m -cp " + LIB + "/r8.jar com.android.tools.r8.D8 --release --lib " + LIB + "/android.jar --output " + WORK + "/out $(cat " + WORK + "/cls.lst) > " + WORK + "/d8.out 2>&1; DRC=$?; "
                    + "if [ $DRC -ne 0 ] || [ ! -f " + WORK + "/out/classes.dex ]; then echo __ERR__; echo D8; tail -c 3000 " + WORK + "/d8.out; echo __END__; exit 0; fi; "
                    + "chmod 644 " + WORK + "/out/classes.dex; "
                    + "mkdir -p " + OUT + " && cp " + WORK + "/out/classes.dex " + shq(saved) + " && chmod 644 " + shq(saved) + "; "
                    + "echo __OK__; "
                    + "echo SIZE=$(wc -c < " + WORK + "/out/classes.dex); "
                    + "echo SAVED=" + saved + "; "
                    + "echo __B64__; base64 " + WORK + "/out/classes.dex; echo __END__;";
            Payload.Result r = Payload.sh(cmd, 60);
            String out = r.out == null ? "" : r.out;
            if (out.contains("__ERR__")) {
                String msg = between(out, "__ERR__", "__END__").trim();
                try { o.put("ok", false); o.put("error", "falha no build"); o.put("log", msg); } catch (Throwable ignored) {}
                return o.toString();
            }
            if (!out.contains("__OK__")) {
                try { o.put("ok", false); o.put("error", "sem resposta do toolchain"); o.put("log", (out + "\n" + (r.err == null ? "" : r.err)).trim()); } catch (Throwable ignored) {}
                return o.toString();
            }
            long size = 0;
            String sz = between(out, "SIZE=", "\n").trim();
            try { size = Long.parseLong(sz); } catch (Throwable ignored) {}
            String b64out = between(out, "__B64__", "__END__").replaceAll("\\s+", "");
            o.put("ok", true);
            o.put("cls", cls);
            o.put("size", size);
            o.put("saved", saved);
            if (size > 0 && size <= MAX_DEX_RETURN) o.put("b64", b64out);
            return o.toString();
        } catch (Throwable t) {
            try { o.put("ok", false); o.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return o.toString();
        }
    }

    private static String smaliPath(String text) {
        Matcher m = SMALI_CLASS.matcher(text == null ? "" : text);
        if (!m.find()) return null;
        String desc = m.group(1);
        if (desc.length() < 3 || !desc.startsWith("L") || !desc.endsWith(";")) return null;
        String rel = desc.substring(1, desc.length() - 1);
        if (rel.contains("..") || rel.startsWith("/")) return null;
        return rel + ".smali";
    }

    // smali text -> classes.dex
    static String assembleSmali(String text) {
        JSONObject o = new JSONObject();
        try {
            if (text == null || text.trim().length() == 0) return outJson(false, "error", "smali vazio");
            if (text.length() > MAX_SRC) return outJson(false, "error", "smali muito grande");
            String rel = smaliPath(text);
            if (rel == null) return outJson(false, "error", "sem diretiva .class L...;");
            String b64 = Base64.encodeToString(text.getBytes("UTF-8"), Base64.NO_WRAP);
            String stamp = Long.toString(System.currentTimeMillis(), 36);
            String simple = rel.substring(rel.lastIndexOf('/') + 1, rel.length() - ".smali".length());
            String saved = OUT + "/" + simple + "-" + stamp + ".dex";
            String cmd = pre()
                    + "rm -rf " + WORK + " && mkdir -p " + WORK + "/sm/" + shq(rel.substring(0, Math.max(0, rel.lastIndexOf('/')))) + " " + WORK + "/out; "
                    + "printf '%s' '" + b64 + "' | base64 -d > " + WORK + "/sm/" + shq(rel) + "; "
                    + "java -Xmx256m -cp $CP org.jf.smali.Main a -o " + WORK + "/out/classes.dex " + WORK + "/sm > " + WORK + "/smali.out 2>&1; SRC=$?; "
                    + "if [ $SRC -ne 0 ] || [ ! -f " + WORK + "/out/classes.dex ]; then echo __ERR__; tail -c 3000 " + WORK + "/smali.out; echo __END__; exit 0; fi; "
                    + "chmod 644 " + WORK + "/out/classes.dex; "
                    + "mkdir -p " + OUT + " && cp " + WORK + "/out/classes.dex " + shq(saved) + " && chmod 644 " + shq(saved) + "; "
                    + "echo __OK__; echo SIZE=$(wc -c < " + WORK + "/out/classes.dex); echo SAVED=" + saved + "; "
                    + "echo __B64__; base64 " + WORK + "/out/classes.dex; echo __END__;";
            Payload.Result r = Payload.sh(cmd, 60);
            String out = r.out == null ? "" : r.out;
            if (out.contains("__ERR__")) {
                o.put("ok", false);
                o.put("error", "falha ao montar smali");
                o.put("log", between(out, "__ERR__", "__END__").trim());
                return o.toString();
            }
            if (!out.contains("__OK__")) {
                o.put("ok", false);
                o.put("error", "sem resposta do toolchain");
                o.put("log", (out + "\n" + (r.err == null ? "" : r.err)).trim());
                return o.toString();
            }
            long size = 0;
            try { size = Long.parseLong(between(out, "SIZE=", "\n").trim()); } catch (Throwable ignored) {}
            String b64out = between(out, "__B64__", "__END__").replaceAll("\\s+", "");
            o.put("ok", true);
            o.put("cls", simple);
            o.put("size", size);
            o.put("saved", saved);
            if (size > 0 && size <= MAX_DEX_RETURN) o.put("b64", b64out);
            return o.toString();
        } catch (Throwable t) {
            try { o.put("ok", false); o.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return o.toString();
        }
    }

    private static String validDex(String path) {
        String p = path == null ? "" : path.trim();
        if (p.length() == 0 || p.length() > 300 || p.contains("..")) return null;
        if (!(p.startsWith("/sdcard/") || p.startsWith("/data/local/tmp/") || p.startsWith("/data/adb/anon_phone/"))) return null;
        if (!p.endsWith(".dex")) return null;
        return p;
    }

    // baksmali dex -> list of class names
    static String disasmList(String path) {
        JSONObject o = new JSONObject();
        try {
            String p = validDex(path);
            if (p == null) return outJson(false, "error", "caminho de dex inválido");
            String cmd = pre()
                    + "rm -rf " + WORK + "/sm && mkdir -p " + WORK + "/sm; "
                    + "java -Xmx256m -cp $CP org.jf.baksmali.Main d " + shq(p) + " -o " + WORK + "/sm > " + WORK + "/bak.out 2>&1; RC=$?; "
                    + "if [ $RC -ne 0 ]; then echo __ERR__; tail -c 3000 " + WORK + "/bak.out; echo __END__; exit 0; fi; "
                    + "printf '%s' " + shq(p) + " > " + WORK + "/sm/.src; "
                    + "echo __OK__; cd " + WORK + "/sm && find . -name '*.smali' | sed 's#^\\./##; s#\\.smali$##' | head -800; echo __END__;";
            Payload.Result r = Payload.sh(cmd, 60);
            String out = r.out == null ? "" : r.out;
            if (out.contains("__ERR__")) {
                o.put("ok", false);
                o.put("error", "falha no baksmali");
                o.put("log", between(out, "__ERR__", "__END__").trim());
                return o.toString();
            }
            if (!out.contains("__OK__")) {
                o.put("ok", false);
                o.put("error", "baksmali sem resposta");
                o.put("log", (out + "\n" + (r.err == null ? "" : r.err)).trim());
                return o.toString();
            }
            String body = between(out, "__OK__", "__END__");
            String[] lines = body.split("\\n");
            org.json.JSONArray arr = new org.json.JSONArray();
            for (String ln : lines) {
                String c = ln.trim();
                if (c.length() == 0) continue;
                arr.put(c.replace('/', '.'));
            }
            o.put("ok", true);
            o.put("count", arr.length());
            o.put("classes", arr);
            return o.toString();
        } catch (Throwable t) {
            try { o.put("ok", false); o.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return o.toString();
        }
    }

    // baksmali dex -> smali text of one class (uses the cache from disasmList if same dex)
    static String disasmGet(String path, String cls) {
        JSONObject o = new JSONObject();
        try {
            String p = validDex(path);
            if (p == null) return outJson(false, "error", "caminho de dex inválido");
            String c = cls == null ? "" : cls.trim();
            if (c.length() == 0 || c.contains("..") || c.startsWith("/") || !c.matches("[A-Za-z0-9_$.]+")) {
                return outJson(false, "error", "classe inválida");
            }
            String rel = c.replace('.', '/') + ".smali";
            String cmd = pre()
                    + "if [ \"$(cat " + WORK + "/sm/.src 2>/dev/null)\" != " + shq(p) + " ]; then "
                    + " rm -rf " + WORK + "/sm && mkdir -p " + WORK + "/sm; "
                    + " java -Xmx256m -cp $CP org.jf.baksmali.Main d " + shq(p) + " -o " + WORK + "/sm > " + WORK + "/bak.out 2>&1 || { echo __ERR__; tail -c 3000 " + WORK + "/bak.out; echo __END__; exit 0; }; "
                    + " printf '%s' " + shq(p) + " > " + WORK + "/sm/.src; "
                    + "fi; "
                    + "F=" + WORK + "/sm/" + shq(rel) + "; "
                    + "if [ ! -f \"$F\" ]; then echo __ERR__; echo 'classe não encontrada: ' " + shq(c) + "; echo __END__; exit 0; fi; "
                    + "echo __OK__; head -c 240000 \"$F\"; echo; echo __END__;";
            Payload.Result r = Payload.sh(cmd, 60);
            String out = r.out == null ? "" : r.out;
            if (out.contains("__ERR__")) {
                o.put("ok", false);
                o.put("error", between(out, "__ERR__", "__END__").trim());
                return o.toString();
            }
            if (!out.contains("__OK__")) {
                o.put("ok", false);
                o.put("error", "baksmali sem resposta");
                o.put("log", (out + "\n" + (r.err == null ? "" : r.err)).trim());
                return o.toString();
            }
            o.put("ok", true);
            o.put("cls", c);
            o.put("smali", between(out, "__OK__", "__END__"));
            return o.toString();
        } catch (Throwable t) {
            try { o.put("ok", false); o.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return o.toString();
        }
    }

    // replace (or add) one class inside a work.apk dex: baksmali -> overwrite .smali -> smali assemble -> zip rewrite
    static String patchApkClass(Activity a, String pkg, String entry, String smaliText) {
        JSONObject o = new JSONObject();
        try {
            if (!ApkWork.validPkg(pkg)) return outJson(false, "error", "pacote inválido");
            if (entry == null || !entry.matches("classes[0-9]*\\.dex")) return outJson(false, "error", "dex inválido");
            if (smaliText == null || smaliText.trim().length() == 0) return outJson(false, "error", "smali vazio");
            String rel = smaliPath(smaliText);
            if (rel == null) return outJson(false, "error", "sem diretiva .class L...;");
            File wk = ApkWork.workFile(a, pkg);
            if (!wk.isFile()) return outJson(false, "error", "abra o APK primeiro");
            String b64 = Base64.encodeToString(smaliText.getBytes("UTF-8"), Base64.NO_WRAP);
            String cmd = pre()
                    + "rm -rf " + WORK + " && mkdir -p " + WORK + "/sm " + WORK + "/out; "
                    + "unzip -p " + shq(wk.getAbsolutePath()) + " " + shq(entry) + " > " + WORK + "/in.dex 2> " + WORK + "/unz.err; URC=$?; "
                    + "if [ $URC -ne 0 ] || [ ! -s " + WORK + "/in.dex ]; then echo __ERR__; echo 'falha ao extrair dex'; cat " + WORK + "/unz.err; echo __END__; exit 0; fi; "
                    + "java -Xmx256m -cp $CP org.jf.baksmali.Main d " + WORK + "/in.dex -o " + WORK + "/sm > " + WORK + "/bak.out 2>&1 || { echo __ERR__; tail -c 3000 " + WORK + "/bak.out; echo __END__; exit 0; }; "
                    + "mkdir -p " + WORK + "/sm/" + shq(rel.substring(0, Math.max(0, rel.lastIndexOf('/')))) + "; "
                    + "printf '%s' '" + b64 + "' | base64 -d > " + WORK + "/sm/" + shq(rel) + "; "
                    + "java -Xmx256m -cp $CP org.jf.smali.Main a -o " + WORK + "/out/classes.dex " + WORK + "/sm > " + WORK + "/smali.out 2>&1 || { echo __ERR__; tail -c 3000 " + WORK + "/smali.out; echo __END__; exit 0; }; "
                    + "if [ ! -f " + WORK + "/out/classes.dex ]; then echo __ERR__; echo 'sem dex de saída'; echo __END__; exit 0; fi; "
                    + "chmod 644 " + WORK + "/out/classes.dex; echo __OK__; echo SIZE=$(wc -c < " + WORK + "/out/classes.dex); echo __END__;";
            Payload.Result r = Payload.sh(cmd, 120);
            String out = r.out == null ? "" : r.out;
            if (out.contains("__ERR__")) {
                o.put("ok", false);
                o.put("error", "falha no patch do dex");
                o.put("log", between(out, "__ERR__", "__END__").trim());
                return o.toString();
            }
            if (!out.contains("__OK__")) {
                o.put("ok", false);
                o.put("error", "toolchain sem resposta");
                o.put("log", (out + "\n" + (r.err == null ? "" : r.err)).trim());
                return o.toString();
            }
            File dexFile = new File(WORK + "/out/classes.dex");
            if (!dexFile.isFile() || dexFile.length() == 0) return outJson(false, "error", "dex de saída ausente");
            byte[] dex = readAll(dexFile);
            ApkWork.rewriteZip(wk, wk, entry, dex, false, false);
            o.put("ok", true);
            o.put("entry", entry);
            o.put("cls", rel.substring(0, rel.length() - ".smali".length()).replace('/', '.'));
            o.put("size", dex.length);
            o.put("hint", "o apk está modificado; gere o build assinado na aba apk para instalar");
            return o.toString();
        } catch (Throwable t) {
            try { o.put("ok", false); o.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return o.toString();
        }
    }

    // copy a compiled dex into <target pkg>/files/flex-dyn/<name>.dex (readable by the LSPosed process)
    static String deployDex(String pkg, String name, String dexPath) {
        JSONObject o = new JSONObject();
        try {
            if (pkg == null || !pkg.matches("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+")) return outJson(false, "error", "pacote inválido");
            String nm = name == null ? "" : name.trim().replaceAll("[^A-Za-z0-9_$-]", "");
            if (nm.length() == 0) nm = "hook";
            String p = validDex(dexPath);
            if (p == null) return outJson(false, "error", "dex inválido (use um .dex em /sdcard, /data/local/tmp ou /data/adb/anon_phone)");
            String cmd = "set +e; S=" + shq(p) + "; [ -f \"$S\" ] || { echo ERR=dex_ausente; exit 0; }; "
                    + "D=/data/user/0/" + pkg + "; [ -d \"$D\" ] || { echo ERR=sem_app; exit 0; }; "
                    + "u=$(stat -c %u \"$D\" 2>/dev/null); ctx=$(ls -Zd \"$D\" 2>/dev/null | awk '{print $1}'); "
                    + "F=\"$D/files/flex-dyn\"; "
                    + "if [ ! -d \"$F\" ]; then mkdir -p \"$F\" && chown \"$u:$u\" \"$F\" && chmod 700 \"$F\" && { [ -z \"$ctx\" ] || chcon \"$ctx\" \"$F\" 2>/dev/null; }; fi; "
                    + "cp \"$S\" \"$F/.tmp.dex\" && chown \"$u:$u\" \"$F/.tmp.dex\" && chmod 600 \"$F/.tmp.dex\" && { [ -z \"$ctx\" ] || chcon \"$ctx\" \"$F/.tmp.dex\" 2>/dev/null; }; "
                    + "mv \"$F/.tmp.dex\" \"$F/" + nm + ".dex\" && echo OK=1; echo DIR=$F";
            Payload.Result r = Payload.sh(cmd, 20);
            String out = r.out == null ? "" : r.out;
            if (out.indexOf("OK=1") < 0) {
                o.put("ok", false);
                o.put("error", "deploy falhou: " + out.replaceAll("(?s).*ERR=([^\\n]+).*", "$1").trim());
                o.put("log", out.trim());
                return o.toString();
            }
            o.put("ok", true);
            o.put("pkg", pkg);
            o.put("name", nm);
            o.put("path", "/data/user/0/" + pkg + "/files/flex-dyn/" + nm + ".dex");
            o.put("hint", "use before/after: call:<classe>#<metodo> no mod; reinicie o app alvo");
            return o.toString();
        } catch (Throwable t) {
            try { o.put("ok", false); o.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return o.toString();
        }
    }

    static String dynList(String pkg) {
        JSONObject o = new JSONObject();
        try {
            if (pkg == null || !pkg.matches("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+")) return outJson(false, "error", "pacote inválido");
            String cmd = "F=/data/user/0/" + pkg + "/files/flex-dyn; [ -d \"$F\" ] && ls -l \"$F\" 2>/dev/null | grep '\\.dex$' || true";
            Payload.Result r = Payload.sh(cmd, 10);
            o.put("ok", true);
            o.put("pkg", pkg);
            o.put("dir", "/data/user/0/" + pkg + "/files/flex-dyn");
            o.put("raw", r.out == null ? "" : r.out.trim());
            org.json.JSONArray arr = new org.json.JSONArray();
            String out = r.out == null ? "" : r.out;
            for (String ln : out.split("\\n")) {
                String t = ln.trim();
                if (t.length() == 0) continue;
                int sp = t.lastIndexOf(' ');
                String f = sp >= 0 ? t.substring(sp + 1) : t;
                if (f.endsWith(".dex")) arr.put(f);
            }
            o.put("files", arr);
            return o.toString();
        } catch (Throwable t) {
            try { o.put("ok", false); o.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return o.toString();
        }
    }

    static String dynRemove(String pkg, String name) {
        JSONObject o = new JSONObject();
        try {
            if (pkg == null || !pkg.matches("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+")) return outJson(false, "error", "pacote inválido");
            String nm = name == null ? "" : name.trim().replaceAll("[^A-Za-z0-9_$-]", "");
            String fn = nm.endsWith(".dex") ? nm : nm + ".dex";
            if (nm.length() == 0) return outJson(false, "error", "nome inválido");
            Payload.Result r = Payload.sh("rm -f " + shq("/data/user/0/" + pkg + "/files/flex-dyn/" + fn) + " && echo OK=1", 10);
            o.put("ok", r.out != null && r.out.indexOf("OK=1") >= 0);
            o.put("pkg", pkg);
            o.put("name", fn);
            return o.toString();
        } catch (Throwable t) {
            try { o.put("ok", false); o.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return o.toString();
        }
    }

    private static byte[] readAll(File f) throws Exception {
        FileInputStream in = new FileInputStream(f);
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            return bos.toByteArray();
        } finally {
            try { in.close(); } catch (Throwable ignored) {}
        }
    }
}
