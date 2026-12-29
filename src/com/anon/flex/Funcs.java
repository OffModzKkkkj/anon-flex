// [MAHI68] Funcs — biblioteca unificada de funções liga/desliga por app.
// uma varredura de exploits vira presets: hook (mod), knative, escopo LSPosed,
// apkfunc e comandos prontos (am/content/run-as/curl). ligar aplica; fazer executa.
// lib (root): /data/adb/anon_phone/funcoes.json
package com.anon.flex;

import android.app.Activity;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

final class Funcs {
    private Funcs() {}

    static final String LIB = "/data/adb/anon_phone/funcoes.json";
    private static final String SQLITE = "/data/adb/anon_phone/tools/bin/sqlite3";

    private static String shq(String s) {
        return "'" + (s == null ? "" : s.replace("'", "'\\''")) + "'";
    }

    private static String trim(String s, int max) {
        if (s == null) return "";
        s = s.trim();
        return s.length() > max ? s.substring(0, max) : s;
    }

    private static String readDirect(File f) {
        if (f == null || !f.isFile() || !f.canRead() || f.length() > 2097152L) return null;
        FileInputStream in = null;
        try {
            in = new FileInputStream(f);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            return new String(bos.toByteArray(), "UTF-8");
        } catch (Throwable t) {
            return null;
        } finally {
            if (in != null) try { in.close(); } catch (Throwable ignored) {}
        }
    }

    static JSONObject readLib(Activity a) {
        String text = readDirect(new File(LIB));
        if (text == null || text.trim().length() == 0) {
            try {
                if (a != null) RootLink.init(a.getApplicationContext());
                Payload.Result r = Payload.sh("cat " + shq(LIB) + " 2>/dev/null", 10);
                if (r.code == 0 && r.out != null && r.out.trim().length() > 0) text = r.out;
            } catch (Throwable ignored) {}
        }
        JSONObject o = new JSONObject();
        try {
            if (text != null && text.trim().startsWith("{")) o = new JSONObject(text);
            if (o.optJSONArray("funcs") == null) o.put("funcs", new JSONArray());
            if (!o.has("version")) o.put("version", 1);
        } catch (Throwable t) {
            try { o = new JSONObject().put("version", 1).put("funcs", new JSONArray()); } catch (Throwable ignored) {}
        }
        return o;
    }

    static boolean writeLib(JSONObject lib) {
        try {
            String b64 = Base64.encodeToString(lib.toString().getBytes("UTF-8"), Base64.NO_WRAP);
            String cmd = "mkdir -p /data/adb/anon_phone && printf '%s' " + shq(b64)
                    + " | base64 -d > /data/adb/anon_phone/.funcoes.tmp && chmod 600 /data/adb/anon_phone/.funcoes.tmp"
                    + " && mv /data/adb/anon_phone/.funcoes.tmp " + LIB + " && echo OK";
            Payload.Result r = Payload.sh(cmd, 20);
            return r.code == 0 && r.out != null && r.out.indexOf("OK") >= 0;
        } catch (Throwable t) {
            return false;
        }
    }

    static String list(Activity a) {
        JSONObject out = readLib(a);
        try {
            out.put("ok", true);
            out.put("path", LIB);
        } catch (Throwable ignored) {}
        return out.toString();
    }

    private static JSONObject find(JSONArray arr, String id) {
        if (arr == null || id == null) return null;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject f = arr.optJSONObject(i);
            if (f != null && id.equals(f.optString("id", ""))) return f;
        }
        return null;
    }

    private static boolean contains(JSONArray arr, String s) {
        if (arr == null || s == null) return false;
        for (int i = 0; i < arr.length(); i++) if (s.equals(arr.optString(i, ""))) return true;
        return false;
    }

    private static String modId(String fnId) {
        return "fnmod_" + fnId;
    }

    private static String sigOf(JSONObject f) {
        return f.optString("sig", f.optString("kind", "") + "|" + f.optString("name", ""));
    }

    private static boolean looksExec(String cmd) {
        if (cmd == null) return false;
        String c = cmd.trim().toLowerCase(Locale.US);
        String[] pre = {"am ", "run-as ", "content ", "curl ", "pm ", "sh ", "ls ", "cat ", "id", "tar ",
                "stat ", "getprop", "strings ", "dumpsys ", "cmd "};
        for (String p : pre) if (c.startsWith(p)) return true;
        return false;
    }

    private static String sevFor(String kind) {
        if ("hook".equals(kind) || "cmd".equals(kind)) return "alta";
        if ("knative".equals(kind)) return "média";
        return "info";
    }

    private static JSONObject mkFunc(String pkg, String kind, String sig, String name, String desc,
                                     String sev, String cmd, JSONArray units, JSONObject prev) throws Throwable {
        JSONObject f = new JSONObject();
        String id = prev != null && prev.optString("id", "").length() > 0
                ? prev.optString("id")
                : "fn_" + Integer.toHexString((pkg + "|" + sig).hashCode());
        f.put("id", id);
        f.put("pkg", pkg);
        f.put("kind", kind);
        f.put("sig", sig);
        f.put("name", trim(name, 120));
        f.put("desc", trim(desc, 500));
        f.put("sev", sev == null ? sevFor(kind) : sev);
        f.put("source", "scan");
        f.put("enabled", prev != null && prev.optBoolean("enabled", false));
        JSONObject spec = new JSONObject();
        if (cmd != null && cmd.length() > 0) spec.put("cmd", trim(cmd, 600));
        if (units != null && units.length() > 0) spec.put("units", units);
        f.put("spec", spec);
        long now = System.currentTimeMillis();
        f.put("createdAt", prev != null ? prev.optLong("createdAt", now) : now);
        f.put("updatedAt", now);
        return f;
    }

    private static JSONArray hookUnit(String cls, String method, String value) throws Throwable {
        JSONArray units = new JSONArray();
        JSONObject u = new JSONObject();
        u.put("type", "hook");
        u.put("class", cls);
        u.put("method", method);
        u.put("params", "*");
        u.put("before", "return:" + value);
        u.put("after", "");
        u.put("log", true);
        units.put(u);
        return units;
    }

    static String scan(Activity a, String pkg) {
        JSONObject out = new JSONObject();
        try {
            if (!ApkWork.validPkg(pkg)) { out.put("ok", false); out.put("error", "pacote inválido"); return out.toString(); }
            if (a != null) RootLink.init(a.getApplicationContext());

            if (!ApkWork.workFile(a, pkg).isFile()) {
                JSONObject op = new JSONObject(ApkWork.open(a, pkg));
                if (!op.optBoolean("ok", false)) {
                    out.put("ok", false);
                    out.put("error", "abrir apk: " + op.optString("error", "falhou"));
                    return out.toString();
                }
            }

            JSONObject forge = new JSONObject(ApkForge.autoTest(a, pkg));
            if (!forge.optBoolean("ok", false) && forge.has("error")) {
                out.put("ok", false);
                out.put("error", forge.optString("error"));
                return out.toString();
            }
            JSONObject plan = new JSONObject(Agent.plan(a, pkg));
            JSONObject scope = new JSONObject(AppScope.list(a));
            boolean inScope = contains(scope.optJSONArray("lsposed"), pkg);

            String knativePkgs = "";
            try {
                Payload.Result kr = Payload.sh("cat /data/adb/anon_phone/knative.cfg 2>/dev/null", 8);
                knativePkgs = kr.out == null ? "" : kr.out;
            } catch (Throwable ignored) {}
            boolean nativeOn = false;
            for (String ln : knativePkgs.split("[\\r\\n]+")) if (pkg.equals(ln.trim())) nativeOn = true;

            JSONObject lib = readLib(a);
            JSONArray all = lib.optJSONArray("funcs");
            if (all == null) { all = new JSONArray(); lib.put("funcs", all); }
            Map<String, JSONObject> prevBySig = new LinkedHashMap<String, JSONObject>();
            Map<String, JSONObject> aiKeep = new LinkedHashMap<String, JSONObject>();
            JSONArray keep = new JSONArray();
            for (int i = 0; i < all.length(); i++) {
                JSONObject f = all.optJSONObject(i);
                if (f == null) continue;
                if (!pkg.equals(f.optString("pkg", ""))) { keep.put(f); continue; }
                String fs = sigOf(f);
                if ("ia".equals(f.optString("source", ""))) {
                    // AI presets survive a deterministic rescan
                    if (!aiKeep.containsKey(fs)) aiKeep.put(fs, f);
                } else {
                    JSONObject prev = prevBySig.get(fs);
                    if (prev == null) prevBySig.put(fs, f);
                    else if (f.optBoolean("enabled", false) && !prev.optBoolean("enabled", false)) {
                        try { prev.put("enabled", true); } catch (Throwable ignored) {}
                    }
                }
            }

            JSONArray fresh = new JSONArray();
            Set<String> sigs = new HashSet<String>();
            JSONObject man = forge.optJSONObject("profile") == null ? forge.optJSONObject("manifest") : null;
            JSONArray vectors = forge.optJSONArray("vectors");
            JSONArray tests = forge.optJSONArray("tests");
            JSONArray cands = plan.optJSONArray("candidates");

            // ---- 1) manifest-derived apkfunc presets ----
            try {
                JSONObject auditMan = null;
                String mf = "";
                // profile test carries debuggable/cleartext state in tests; read from tests
                boolean dbgTrue = false;
                if (tests != null) {
                    for (int i = 0; i < tests.length(); i++) {
                        JSONObject t = tests.optJSONObject(i);
                        if (t != null && "debuggable".equals(t.optString("id", "")) && "vuln".equals(t.optString("status", ""))) dbgTrue = true;
                    }
                }
                if (!dbgTrue) {
                    String sig = "apkfunc|debuggable";
                    JSONArray units = new JSONArray();
                    JSONObject u = new JSONObject();
                    u.put("type", "manifest");
                    u.put("elem", "application");
                    u.put("attr", "android:debuggable");
                    u.put("value", "true");
                    units.put(u);
                    if (sigs.add(sig)) fresh.put(mkFunc(pkg, "apkfunc", sig, "ativar debuggable (apk rebuild)",
                            "aplica android:debuggable=true no work.apk — depois de build+instalar libera debugger e run-as",
                            "alta", null, units, prevBySig.get(sig)));
                }
            } catch (Throwable ignored) {}

            // ---- 2) hook presets from agent candidates ----
            if (cands != null) {
                int n = 0;
                for (int i = 0; i < cands.length() && n < 16; i++) {
                    JSONObject c = cands.optJSONObject(i);
                    if (c == null) continue;
                    String cls = c.optString("class", "");
                    String method = c.optString("method", "");
                    String value = c.optString("value", "true");
                    String ck = c.optString("kind", "lock");
                    if (cls.length() == 0 || method.length() == 0) continue;
                    String shortCls = cls;
                    int dot = cls.lastIndexOf('.');
                    if (dot >= 0) shortCls = cls.substring(dot + 1);
                    String sig = "hook|" + cls + "#" + method;
                    if (!sigs.add(sig)) continue;
                    String desc = "lock".equals(ck)
                            ? "força retorno " + value + " em " + cls + "." + method + " — libera trava premium/licença quando o app chamar"
                            : "força retorno " + value + " em " + cls + "." + method + " — esconde root/assinatura/hook do app";
                    JSONArray units = hookUnit(cls, method, value);
                    fresh.put(mkFunc(pkg, "hook", sig, "hook " + shortCls + "." + method + " → " + value,
                            desc, "lock".equals(ck) ? "alta" : "média", null, units, prevBySig.get(sig)));
                    n++;
                }
            }

            // ---- 3) vectors (live probes, secrets, deep links, network) ----
            Set<String> seenNames = new HashSet<String>();
            if (vectors != null) {
                for (int i = 0; i < vectors.length(); i++) {
                    JSONObject v = vectors.optJSONObject(i);
                    if (v == null) continue;
                    String vk = v.optString("kind", "");
                    String title = v.optString("title", "");
                    String why = v.optString("why", "");
                    String cmd = v.optString("cmd", "").trim();
                    String sev = v.optString("sev", "info");
                    if (title.length() == 0) continue;
                    if ("hook".equals(vk) || "lock".equals(vk) || "api".equals(vk)) continue; // hooks came from agent
                    String kind;
                    String sig;
                    String name;
                    String desc;
                    JSONArray units = null;
                    if ("bypass".equals(vk) || cmd.contains("knative.sh on")) {
                        kind = "knative";
                        sig = "knative|hide";
                        name = "esconder root/lsposed (camada nativa)";
                        desc = why.length() > 0 ? why : "liga o knative no app para esconder /data/adb, su, magisk, lsposed, frida do File.exists";
                        cmd = null;
                    } else if ("cmd".equals(vk) && looksExec(cmd)) {
                        kind = "cmd";
                        sig = "cmd|" + title;
                        name = title;
                        desc = why;
                    } else {
                        kind = "info";
                        sig = "info|" + title;
                        name = title;
                        desc = why + (cmd.length() > 0 ? " · " + cmd : "");
                        cmd = null;
                    }
                    if (!seenNames.add(kind + "|" + name)) continue;
                    if (!sigs.add(sig)) continue;
                    fresh.put(mkFunc(pkg, kind, sig, name, desc,
                            "bypass".equals(vk) ? "média" : sev, cmd, units, prevBySig.get(sig)));
                }
            }

            // ---- 4) scope preset ----
            try {
                String sig = "scope|lsposed";
                JSONObject prev = prevBySig.get(sig);
                JSONObject f = mkFunc(pkg, "scope", sig, "adicionar ao escopo LSPosed",
                        "registra o app no escopo do ANON Flex e compila flex-mods.json — habilita mods, hooks e tela injetada",
                        "info", null, null, prev);
                if (prev == null) f.put("enabled", inScope);
                if (sigs.add(sig)) fresh.put(f);
            } catch (Throwable ignored) {}

            // ---- 5) native preset (always available as toggle) ----
            try {
                String sig = "knative|hide";
                if (!sigs.contains(sig) && looksHasRootChecks(forge)) {
                    JSONObject prev = prevBySig.get(sig);
                    JSONObject f = mkFunc(pkg, "knative", sig, "esconder root/lsposed (camada nativa)",
                            "liga o knative no app para esconder /data/adb, su, magisk, lsposed, frida do File.exists",
                            "média", null, null, prev);
                    if (prev == null) f.put("enabled", nativeOn);
                    sigs.add(sig);
                    fresh.put(f);
                }
            } catch (Throwable ignored) {}

            // re-attach AI presets whose signature the scan did not regenerate
            for (Map.Entry<String, JSONObject> ae : aiKeep.entrySet()) {
                if (sigs.contains(ae.getKey())) continue;
                fresh.put(ae.getValue());
                sigs.add(ae.getKey());
            }

            // global collapse: one entry per pkg+sig, preserving enabled if either copy was on
            JSONArray merged = new JSONArray();
            Map<String, JSONObject> byKey = new LinkedHashMap<String, JSONObject>();
            for (int pass = 0; pass < 2; pass++) {
                JSONArray srcArr = pass == 0 ? keep : fresh;
                for (int i = 0; i < srcArr.length(); i++) {
                    JSONObject f = srcArr.optJSONObject(i);
                    if (f == null) continue;
                    String key = f.optString("pkg", "") + "|" + sigOf(f);
                    JSONObject had = byKey.get(key);
                    if (had == null) { byKey.put(key, f); merged.put(f); continue; }
                    if (f.optBoolean("enabled", false) && !had.optBoolean("enabled", false)) {
                        try { had.put("enabled", true); } catch (Throwable ignored) {}
                    }
                }
            }
            lib.put("funcs", merged);
            if (!writeLib(lib)) {
                out.put("ok", false);
                out.put("error", "falha ao gravar funções (root?)");
                return out.toString();
            }

            JSONObject res = new JSONObject(list(a));
            res.put("ok", true);
            res.put("pkg", pkg);
            res.put("scanCount", fresh.length());
            res.put("total", merged.length());
            return res.toString();
        } catch (Throwable t) {
            try { out.put("ok", false); out.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return out.toString();
        }
    }

    // ---- IA: varrer + gerar presets de exploit a partir do contexto da análise ----

    private static String cut(String s, int n) {
        if (s == null) return "";
        s = s.replace('\n', ' ').replace('\r', ' ').replace('|', '/').trim();
        return s.length() > n ? s.substring(0, n) : s;
    }

    private static String buildAiContext(String pkg, JSONObject forge, JSONObject plan, JSONObject lib) throws Throwable {
        StringBuilder sb = new StringBuilder();
        sb.append("app: ").append(pkg).append('\n');
        JSONObject profile = forge.optJSONObject("profile");
        if (profile != null) sb.append("perfil: ").append(cut(profile.optString("summary", ""), 220)).append('\n');
        JSONArray tests = forge.optJSONArray("tests");
        if (tests != null) {
            int n = 0;
            for (int i = 0; i < tests.length() && n < 10; i++) {
                JSONObject t = tests.optJSONObject(i);
                if (t == null || !"vuln".equals(t.optString("status", ""))) continue;
                sb.append("achado: ").append(cut(t.optString("name", ""), 70)).append(" — ").append(cut(t.optString("detail", ""), 110)).append('\n');
                n++;
            }
        }
        JSONArray vectors = forge.optJSONArray("vectors");
        if (vectors != null) {
            int n = 0;
            for (int i = 0; i < vectors.length() && n < 10; i++) {
                JSONObject v = vectors.optJSONObject(i);
                if (v == null) continue;
                String cmd = cut(v.optString("cmd", ""), 110);
                sb.append("vetor[").append(cut(v.optString("sev", ""), 8)).append("]: ").append(cut(v.optString("title", ""), 70));
                if (cmd.length() > 0) sb.append(" cmd: ").append(cmd);
                sb.append('\n');
                n++;
            }
        }
        JSONArray cands = plan.optJSONArray("candidates");
        if (cands != null) {
            for (int i = 0; i < cands.length() && i < 8; i++) {
                JSONObject c = cands.optJSONObject(i);
                if (c == null) continue;
                sb.append("metodo: ").append(cut(c.optString("class", ""), 70)).append('#')
                        .append(cut(c.optString("method", ""), 40)).append(" -> ")
                        .append(cut(c.optString("value", "true"), 8)).append(" (")
                        .append(cut(c.optString("kind", ""), 10)).append(")\n");
            }
        }
        JSONObject ax = forge.optJSONObject("audit");
        if (ax != null) {
            JSONObject man = ax.optJSONObject("manifest");
            if (man != null) {
                sb.append("manifest: debuggable=").append(man.optBoolean("debuggable", false))
                        .append(" cleartext=").append(man.optBoolean("cleartext", false))
                        .append(" backup=").append(man.optBoolean("allowBackup", false))
                        .append(" testOnly=").append(man.optBoolean("testOnly", false)).append('\n');
            }
            JSONArray sec = ax.optJSONArray("secrets");
            if (sec != null) for (int i = 0; i < sec.length() && i < 5; i++) {
                sb.append("segredo: ").append(cut(sec.optString(i, ""), 70)).append('\n');
            }
            JSONArray ep = ax.optJSONArray("endpoints");
            if (ep != null) for (int i = 0; i < ep.length() && i < 8; i++) {
                sb.append("endpoint: ").append(cut(ep.optString(i, ""), 70)).append('\n');
            }
            JSONArray hs = ax.optJSONArray("hosts");
            if (hs != null) for (int i = 0; i < hs.length() && i < 6; i++) {
                sb.append("host: ").append(cut(hs.optString(i, ""), 60)).append('\n');
            }
            JSONArray ih = ax.optJSONArray("internalHosts");
            if (ih != null) for (int i = 0; i < ih.length() && i < 4; i++) {
                sb.append("host_interno: ").append(cut(ih.optString(i, ""), 60)).append('\n');
            }
        }
        JSONArray all = lib == null ? null : lib.optJSONArray("funcs");
        if (all != null) {
            int n = 0;
            for (int i = 0; i < all.length() && n < 10; i++) {
                JSONObject f = all.optJSONObject(i);
                if (f != null && pkg.equals(f.optString("pkg", ""))) {
                    sb.append("ja_existe: ").append(cut(f.optString("name", ""), 60)).append('\n');
                    n++;
                }
            }
        }
        return sb.toString();
    }

    static String aiScan(Activity a, String pkg) {
        JSONObject out = new JSONObject();
        try {
            if (!ApkWork.validPkg(pkg)) { out.put("ok", false); out.put("error", "pacote inválido"); return out.toString(); }
            if (a != null) RootLink.init(a.getApplicationContext());
            JSONObject scanRes = new JSONObject(scan(a, pkg));
            if (!scanRes.optBoolean("ok", false)) return scanRes.toString();
            JSONObject forge = new JSONObject(ApkForge.autoTest(a, pkg));
            JSONObject plan = new JSONObject(Agent.plan(a, pkg));
            JSONObject lib = readLib(a);
            JSONArray all = lib.optJSONArray("funcs");
            if (all == null) { all = new JSONArray(); lib.put("funcs", all); }
            Map<String, JSONObject> prevBySig = new LinkedHashMap<String, JSONObject>();
            for (int i = 0; i < all.length(); i++) {
                JSONObject f = all.optJSONObject(i);
                if (f != null && pkg.equals(f.optString("pkg", ""))) prevBySig.put(sigOf(f), f);
            }
            String ctx = buildAiContext(pkg, forge, plan, lib);
            String prompt = "Gere funções de exploit para o app " + pkg + ". Responda SOMENTE linhas no formato kind|nome|descricao|comando, uma por linha, sem markdown. "
                    + "kind = cmd (comando shell real que descobre ou explora algo), hook (classe#metodo=true para forçar retorno), ou info (só dica). "
                    + "Use comandos reais: am start, am broadcast, content query, run-as, curl, pm, ls, cat, id, sh, strings, dumpsys, stat, tar. "
                    + "Máximo 6 linhas. Exemplo: cmd|ler sandbox|lista prefs do app|ls /data/user/0/" + pkg + "/shared_prefs";
            String aiRaw = FlexBridge.aiAskRaw(a, prompt, "boost", ctx);
            JSONObject aiObj = new JSONObject(aiRaw == null || aiRaw.trim().length() == 0 ? "{}" : aiRaw);
            String text = aiObj.optString("text", "");
            int aiCount = 0;
            if (text.length() > 0) {
                Set<String> aiSigs = new HashSet<String>();
                String[] lines = text.split("[\\r\\n]+");
                for (String rawLn : lines) {
                    if (aiCount >= 8) break;
                    String ln = rawLn == null ? "" : rawLn.trim();
                    ln = ln.replaceAll("^[-*•`\\s]+", "").replaceAll("`+", "");
                    if (ln.length() < 8) continue;
                    String[] parts = ln.split("\\|");
                    if (parts.length < 3) continue;
                    String kind = parts[0].trim().toLowerCase(Locale.US);
                    if (!"cmd".equals(kind) && !"hook".equals(kind) && !"info".equals(kind)) continue;
                    String name = trim(parts[1], 120);
                    String desc = trim(parts[2], 400);
                    String specTxt = parts.length > 3 ? parts[3].trim() : "";
                    if (name.length() == 0) continue;
                    JSONArray units = null;
                    String cmd = null;
                    String sig;
                    if ("hook".equals(kind)) {
                        String target = specTxt;
                        String value = "true";
                        int eq = target.lastIndexOf('=');
                        if (eq > 0) { value = trim(target.substring(eq + 1), 20); target = target.substring(0, eq); }
                        if (value.length() == 0) value = "true";
                        int sep = target.indexOf('#');
                        if (sep < 0) sep = target.lastIndexOf('.');
                        if (sep <= 0 || sep >= target.length() - 1) continue;
                        String cls = target.substring(0, sep).trim();
                        String method = target.substring(sep + 1).trim();
                        if (cls.length() < 3 || method.length() == 0 || method.length() > 80) continue;
                        if (!cls.matches("[A-Za-z_$][A-Za-z0-9_$.]*")) continue;
                        if (!method.matches("[A-Za-z_$<][A-Za-z0-9_$>]*")) continue;
                        units = hookUnit(cls, method, value);
                        sig = "hook|" + cls + "#" + method;
                        if (!sigsAdd(aiSigs, sig)) continue;
                    } else {
                        if (looksExec(specTxt)) {
                            kind = "cmd";
                            cmd = trim(specTxt, 600);
                            if (!sigsAdd(aiSigs, "cmd|" + name)) continue;
                            sig = "cmd|" + name;
                        } else {
                            kind = "info";
                            if (!sigsAdd(aiSigs, "info|" + name)) continue;
                            sig = "info|" + name;
                        }
                    }
                    if (prevBySig.containsKey(sig)) continue;
                    JSONObject f = mkFunc(pkg, kind, sig, name, desc,
                            "cmd".equals(kind) || "hook".equals(kind) ? "alta" : "info", cmd, units, null);
                    f.put("source", "ia");
                    all.put(f);
                    aiCount++;
                }
                if (aiCount > 0) {
                    lib.put("funcs", all);
                    writeLib(lib);
                }
            }
            out.put("ok", true);
            out.put("pkg", pkg);
            out.put("funcs", all);
            out.put("path", LIB);
            out.put("scanCount", scanRes.optInt("scanCount", 0));
            out.put("total", all.length());
            out.put("aiCount", aiCount);
            out.put("aiText", trim(text, 1200));
            if (text.length() == 0 && aiObj.has("error")) out.put("aiError", aiObj.optString("error", ""));
            return out.toString();
        } catch (Throwable t) {
            try { out.put("ok", false); out.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return out.toString();
        }
    }

    private static boolean sigsAdd(Set<String> set, String sig) {
        if (set == null || sig == null) return false;
        return set.add(sig);
    }

    private static boolean looksHasRootChecks(JSONObject forge) {
        try {
            JSONArray tests = forge.optJSONArray("tests");
            if (tests != null) {
                for (int i = 0; i < tests.length(); i++) {
                    JSONObject t = tests.optJSONObject(i);
                    if (t != null && "vuln".equals(t.optString("status", ""))
                            && t.optString("detail", "").toLowerCase(Locale.US).contains("root")) return true;
                }
            }
            JSONArray vectors = forge.optJSONArray("vectors");
            if (vectors != null) {
                for (int i = 0; i < vectors.length(); i++) {
                    JSONObject v = vectors.optJSONObject(i);
                    if (v != null && "bypass".equals(v.optString("kind", ""))) return true;
                }
            }
        } catch (Throwable ignored) {}
        return false;
    }

    private static void removeScope(String pkg) {
        try {
            String sql = "DELETE FROM scope WHERE module_pkg_name='com.anon.flex' AND app_pkg_name=" + shq(pkg) + ";";
            String cmd = "S=" + SQLITE + "; [ -x \"$S\" ] || S=sqlite3; "
                    + "[ -f /data/adb/lspd/config/modules_config.db ] && $S /data/adb/lspd/config/modules_config.db " + shq(sql) + " 2>/dev/null";
            Payload.sh(cmd, 15);
        } catch (Throwable ignored) {}
    }

    private static String runSh(String cmd, int timeout) {
        try {
            Payload.Result r = Payload.sh(cmd, timeout);
            String o = r == null || r.out == null ? "" : r.out.trim();
            String e = r == null || r.err == null ? "" : r.err.trim();
            String all = o.length() > 0 ? o : e;
            if (all.length() > 4000) all = all.substring(0, 4000) + "\n…";
            return "rc=" + (r == null ? -1 : r.code) + (all.length() > 0 ? "\n" + all : "");
        } catch (Throwable t) {
            return "erro: " + t;
        }
    }

    static String toggle(Activity a, String id, boolean on) {
        JSONObject out = new JSONObject();
        try {
            if (a != null) RootLink.init(a.getApplicationContext());
            JSONObject lib = readLib(a);
            JSONArray arr = lib.optJSONArray("funcs");
            JSONObject f = find(arr, id);
            if (f == null) { out.put("ok", false); out.put("error", "função não encontrada"); return out.toString(); }
            f.put("enabled", on);
            f.put("updatedAt", System.currentTimeMillis());
            String kind = f.optString("kind", "");
            String pkg = f.optString("pkg", "");
            JSONObject spec = f.optJSONObject("spec");
            if (spec == null) spec = new JSONObject();
            JSONObject effect = new JSONObject();

            if ("hook".equals(kind)) {
                JSONObject mod = new JSONObject();
                mod.put("id", modId(id));
                mod.put("name", "fn: " + trim(f.optString("name", "hook"), 60));
                mod.put("desc", trim(f.optString("desc", ""), 300));
                mod.put("pkg", pkg);
                mod.put("enabled", on);
                mod.put("units", spec.optJSONArray("units") == null ? new JSONArray() : spec.optJSONArray("units"));
                JSONObject mr = new JSONObject(Mods.save(a, mod.toString()));
                effect.put("mod", mr.optBoolean("ok", false));
                if (mr.has("error")) effect.put("modError", mr.optString("error"));
                if (on) {
                    JSONObject ar = new JSONObject(Mods.applyPkg(a, pkg));
                    effect.put("apply", ar.optBoolean("ok", false));
                    if (ar.has("error")) effect.put("applyError", ar.optString("error"));
                }
            } else if ("apkfunc".equals(kind)) {
                JSONObject fn = new JSONObject();
                fn.put("id", modId(id));
                fn.put("name", trim(f.optString("name", ""), 100));
                fn.put("desc", trim(f.optString("desc", ""), 300));
                fn.put("pkg", pkg);
                fn.put("enabled", on);
                fn.put("units", spec.optJSONArray("units") == null ? new JSONArray() : spec.optJSONArray("units"));
                JSONObject ar = ApkFuncs.save(a, fn.toString());
                if (ar == null) ar = new JSONObject();
                effect.put("apkfunc", ar.optBoolean("ok", false));
                if (ar.has("error")) effect.put("error", ar.optString("error"));
            } else if ("knative".equals(kind)) {
                String r = runSh("sh /data/adb/anon_phone/tools/knative.sh " + (on ? "on " : "off ") + pkg, 25);
                effect.put("knative", trim(r, 300));
            } else if ("scope".equals(kind)) {
                if (on) {
                    JSONObject ar = new JSONObject(Mods.applyPkg(a, pkg));
                    effect.put("scope", ar.optBoolean("ok", false));
                    if (ar.has("error")) effect.put("error", ar.optString("error"));
                } else {
                    removeScope(pkg);
                    effect.put("scope", false);
                }
            }

            if (!writeLib(lib)) { out.put("ok", false); out.put("error", "falha ao gravar funções (root?)"); return out.toString(); }
            JSONObject res = new JSONObject(list(a));
            res.put("ok", true);
            res.put("id", id);
            res.put("enabled", on);
            res.put("effect", effect);
            return res.toString();
        } catch (Throwable t) {
            try { out.put("ok", false); out.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return out.toString();
        }
    }

    static String run(Activity a, String id) {
        JSONObject out = new JSONObject();
        try {
            if (a != null) RootLink.init(a.getApplicationContext());
            JSONObject lib = readLib(a);
            JSONArray arr = lib.optJSONArray("funcs");
            JSONObject f = find(arr, id);
            if (f == null) { out.put("ok", false); out.put("error", "função não encontrada"); return out.toString(); }
            String kind = f.optString("kind", "");
            String pkg = f.optString("pkg", "");
            JSONObject spec = f.optJSONObject("spec");
            if (spec == null) spec = new JSONObject();
            String text = "";
            boolean ok = true;
            if ("cmd".equals(kind)) {
                String cmd = spec.optString("cmd", "");
                if (cmd.length() == 0) { ok = false; text = "sem comando"; }
                else {
                    Payload.Result r = Payload.sh(cmd, 30);
                    String o = r.out == null ? "" : r.out.trim();
                    String e = r.err == null ? "" : r.err.trim();
                    text = "rc=" + r.code + (o.length() > 0 ? "\n" + o : "") + (e.length() > 0 ? "\n" + e : "");
                    if (text.length() > 4000) text = text.substring(0, 4000) + "\n…";
                    ok = r.code == 0 || o.length() > 0;
                }
            } else if ("hook".equals(kind)) {
                JSONObject t = new JSONObject(toggle(a, id, true));
                JSONObject eff = t.optJSONObject("effect");
                boolean modOk = eff != null && eff.optBoolean("mod", false);
                boolean applyOk = eff != null && eff.optBoolean("apply", false);
                Payload.sh("am force-stop " + shq(pkg) + " 2>/dev/null", 10);
                ok = modOk && applyOk;
                text = (modOk ? "mod compilado" : "falha ao salvar mod" + (eff != null && eff.has("modError") ? ": " + eff.optString("modError") : ""))
                        + (applyOk ? " · scope LSPosed ok" : " · scope/arquivo falhou" + (eff != null && eff.has("applyError") ? ": " + eff.optString("applyError") : ""))
                        + "\napp fechado — abra " + pkg + " para o hook valer";
            } else if ("apkfunc".equals(kind)) {
                JSONObject t = new JSONObject(toggle(a, id, true));
                JSONObject eff = t.optJSONObject("effect");
                ok = eff != null && eff.optBoolean("apkfunc", false);
                text = ok ? "função apk salva — abra a aba apk → build → instalar"
                        : "falha: " + (eff != null ? eff.optString("error", "erro") : "erro");
            } else if ("knative".equals(kind)) {
                JSONObject t = new JSONObject(toggle(a, id, true));
                JSONObject eff = t.optJSONObject("effect");
                text = "camada nativa ligada em " + pkg + (eff != null && eff.has("knative") ? "\n" + eff.optString("knative") : "")
                        + "\n(obs: o módulo anon_phone precisa estar ativo e o .so carregado — force-stop e reabra o app)";
            } else if ("scope".equals(kind)) {
                JSONObject t = new JSONObject(toggle(a, id, true));
                JSONObject eff = t.optJSONObject("effect");
                ok = eff != null && eff.optBoolean("scope", false);
                text = ok ? "app no escopo LSPosed + flex-mods.json compilado — force-stop e reabra " + pkg
                        : "falha: " + (eff != null ? eff.optString("error", "sem root/arquivo") : "erro");
            } else {
                text = f.optString("desc", "") + (spec.optString("cmd", "").length() > 0 ? "\n" + spec.optString("cmd") : "");
            }
            out.put("ok", ok);
            out.put("id", id);
            out.put("kind", kind);
            out.put("out", text);
            return out.toString();
        } catch (Throwable t) {
            try { out.put("ok", false); out.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return out.toString();
        }
    }

    static String remove(Activity a, String id) {
        JSONObject out = new JSONObject();
        try {
            if (a != null) RootLink.init(a.getApplicationContext());
            JSONObject lib = readLib(a);
            JSONArray arr = lib.optJSONArray("funcs");
            JSONObject f = find(arr, id);
            if (f == null) { out.put("ok", false); out.put("error", "função não encontrada"); return out.toString(); }
            String kind = f.optString("kind", "");
            if ("hook".equals(kind)) {
                try { Mods.remove(a, modId(id)); } catch (Throwable ignored) {}
            } else if ("apkfunc".equals(kind)) {
                try { ApkFuncs.remove(a, modId(id)); } catch (Throwable ignored) {}
            }
            JSONArray next = new JSONArray();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject x = arr.optJSONObject(i);
                if (x != null && !id.equals(x.optString("id", ""))) next.put(x);
            }
            lib.put("funcs", next);
            if (!writeLib(lib)) { out.put("ok", false); out.put("error", "falha ao gravar"); return out.toString(); }
            JSONObject res = new JSONObject(list(a));
            res.put("ok", true);
            res.put("deleted", id);
            return res.toString();
        } catch (Throwable t) {
            try { out.put("ok", false); out.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return out.toString();
        }
    }
}
