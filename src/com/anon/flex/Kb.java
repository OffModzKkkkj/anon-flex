// [MAHI68] Kb — tiny offline knowledge base + "learn from URL" compressed to ~1KB notes.
package com.anon.flex;

import android.app.Activity;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;

final class Kb {
    private Kb() {}

    static final String FILE = "/data/adb/anon_phone/kb.json";
    private static final int MAX_NOTE = 1400;
    private static final int MAX_ITEMS = 40;

    private static String shq(String s) {
        return "'" + (s == null ? "" : s.replace("'", "'\\''")) + "'";
    }

    private static JSONArray builtins() {
        JSONArray a = new JSONArray();
        try {
            a.put(recipe("r-debug", "manifest: debuggable", "manifest apk debug",
                    "adiciona android:debuggable=true no <application>. cria função e liga/desliga no build.",
                    "{\"type\":\"manifest\",\"elem\":\"application\",\"attr\":\"debuggable\",\"value\":\"true\"}"));
            a.put(recipe("r-clear", "manifest: cleartext http", "manifest apk http tls",
                    "permite tráfego http sem TLS (usesCleartextTraffic=true no application).",
                    "{\"type\":\"manifest\",\"elem\":\"application\",\"attr\":\"usesCleartextTraffic\",\"value\":\"true\"}"));
            a.put(recipe("r-backup", "manifest: allowBackup", "manifest apk backup",
                    "liga android:allowBackup=true no <application>.",
                    "{\"type\":\"manifest\",\"elem\":\"application\",\"attr\":\"allowBackup\",\"value\":\"true\"}"));
            a.put(recipe("r-pkg", "manifest: renomear pacote (clone)", "clone pacote package",
                    "troca package no <manifest> para clonar. apps com providers/authorities e assinatura própria precisam ajustar authorities e assinatura.",
                    "{\"type\":\"manifest\",\"elem\":\"manifest\",\"attr\":\"package\",\"value\":\"com.clone.app\"}"));
            a.put(text("r-smali-true", "smali: return true", "smali dex return boolean",
                    "método boolean que sempre retorna true: .registers 1 / const/4 v0, 0x1 / return v0. false = const/4 v0, 0x0. void = return-void."));
            a.put(text("r-smali-int", "smali: return int", "smali dex return int",
                    "int fixo: const/4 v0, 0x1 (1) · const/16 v0, 0x64 (100) · const v0, 0x3e8 (1000) · return v0. long: const-wide v0, 0x1L · return-wide v0."));
            a.put(text("r-mt", "fluxo MT Manager", "mt manager apk fluxo",
                    "abrir apk -> dex editor -> buscar classe/método -> editar smali -> salvar -> recompilar dex -> resources/ARSC/XML se precisar -> assinar v1+v2+v3 -> instalar (desinstalar original se a assinatura mudar)."));
            a.put(text("r-set", "SetEdit: atalhos úteis", "setedit settings global secure system",
                    "settings list global|secure|system · put ns chave valor · delete ns chave. exemplos: window_animation_scale=0, transition_animation_scale=0, animator_duration_scale=0, development_settings_enabled=1, stay_on_while_plugged_in=3 (alimentação)."));
            a.put(text("r-antiban", "anti-ban / integridade", "antiban fate lucky patcher signature hook lsposed",
                    "para apps que detectam root/mod: hookar checagens no runtime (mods LSPosed) em vez de binário estático; esconder strings de assinatura, hookar PackageManager.getPackageInfo/getInstallerPackageName, SystemProperties, File.exists de caminhos root; manter assinatura/instalador coerentes. toggles por mod."));
            a.put(text("r-clone", "clonagem de app", "clone app package multi",
                    "mudar package no manifest; renomear authorities de providers (android:authorities) e permissões customizadas; ajustar accountType/sharedUserId; assinar com chave própria; instalar como app separado. serviços/contas do sistema podem conflitar."));
            a.put(text("r-premium", "smali/dex: achar check de premium", "premium vip licenca compra cheat",
                    "métodos comuns: isVip, isPremium, isPro, isSubscribed, hasPurchased, isLicensed, getPurchaseState, checkLicense, isTrial, isUnlocked. dex: anondex methods classes.dex \"isVip\". para forçar retorno: mod hook no método com before return:true, ou script js H.setResult(true)."));
            a.put(text("r-modjs", "mod js: corpo do hook (API H/hook)", "js script hook api H args self global",
                    "o corpo roda no processo alvo antes/depois do método original (Rhino ES6). "
                    + "tem: args (array), arg0, arg1…, self (null se static), hook (=H), PHASE, global. "
                    + "hook.getArg(i)/setArg(i,v), getField(n)/setField(n,v), getFieldOf/setFieldOf, call(o,n), str/i/b. "
                    + "hook.log(x), hook.findClass('java.io.File'), hook.find('âncora dex'), hook.cls(), hook.callOriginal(). "
                    + "setResult(v) ou setResultString/Int/Long/Bool/Float/Double/Null, getResult(), setThrowable(t). "
                    + "return valor encerra o método com esse valor (no before o original NÃO roda; no after redefine o retorno). "
                    + "Sem return o original roda normal; return __continue (hook.CONTINUE) segue sem encerrar. "
                    + "Pode declarar funções JS; classes Java não (para isso use hook java/dex). "
                    + "global.nome = valor persiste entre units do mesmo mod no app. "
                    + "ex: return true; · if (arg0 == null) return false; · return hook.callOriginal();"));
            a.put(text("r-hookjava", "hook java/dex injetado (HookBridge)", "java dex hookbridge smali code before after",
                    "aba build: java → dex (javac+D8 no aparelho) ou smali → dex, deploy em files/flex-dyn do app alvo. "
                    + "classe com: public static Object before(Object thiz, Object[] args, String method) e/ou "
                    + "public static Object after(Object thiz, Object[] args, Object result, String method). "
                    + "return HookBridge.take(v) substitui o retorno (no before encerra sem rodar o original); "
                    + "qualquer outro retorno / HookBridge.CONTINUE segue normal. "
                    + "contexto da chamada: HookBridge.self(), arg(i)/setArg(i,v)/args()/argCount(), phase(), isBefore(), "
                    + "method() (\"classe.método\"), result(), setResult(v), callOriginal(), findClass(\"nome\"), "
                    + "find(\"âncora dex\") -> String[], getField(o,n)/setField(o,n,v), call(o,\"m\",...), str(o), log(x). "
                    + "no mod: before: call:Classe#before · after: call:Classe#after (Classe = nome simples, sem pacote). "
                    + "aceita também before: call:Classe#metodo e mistura com return:/block/set_arg no mesmo hook. "
                    + "ex: if (HookBridge.isBefore() && \"x\".equals(HookBridge.arg(0))) return HookBridge.take(true);"));
            a.put(text("r-inject-adv", "injeção avançada (além de java/dex)", "inject avancado js smali dex patch entry pref manifest",
                    "canais de injeção do Flex, do mais leve ao mais fundo: "
                    + "1) js (Rhino) no hook: corpo before/after com args/arg0../self/hook/global, return encerra, callOriginal(), findClass(), find(). "
                    + "2) dex injetado (java compilado com D8 ou smali montado no aparelho) em files/flex-dyn + HookBridge: before/after estáticos, take(v) encerra, API de contexto completa. "
                    + "3) patch de smali no APK do app (tcPatchClass) e replace de strings no dex (dexstr, mesmo tamanho ASCII). "
                    + "4) pref: edita shared_prefs XML (string/int/long/float/bool/remove) antes do app abrir. "
                    + "5) manifest: força atributos (debuggable, allowBackup). "
                    + "6) entry: sobrescreve assets/arquivo no APK (ex.: config default). "
                    + "7) find/findJson: busca métodos/classes no dex por âncora em runtime; toolchain no aparelho: javac, D8, smali, baksmali (tcJava/tcSmali/tcDeploy/tcDisasm/tcPatch)."));
            a.put(text("r-antiban-js", "script js: esconder root/assinatura", "antiban root detect lsposed hide",
                    "hook java.io.File.exists(String) before: var p=H.str(H.getArg(0)); if(p && /(^|\\/)su($|\\/)|magisk|superuser|busybox|frida|lsposed|riru|zygisk/i.test(p)) H.setResult(false); || hook PackageManager.getPackageInfo before: H.log('pkg='+H.str(H.getArg(1))); || hook getInstallerPackageName after: H.setResult('com.android.vending'); || evitar detectores nativos: hookar SystemProperties.get e Runtime.exec antes de chamar."));
            a.put(text("r-funcjson", "função apk: json de unidades", "apk func json units manifest entry dexstr",
                    "{\"name\":\"x\",\"pkg\":\"com.app\",\"units\":[{\"type\":\"manifest\",\"elem\":\"application\",\"attr\":\"android:debuggable\",\"value\":\"true\"},{\"type\":\"dexstr\",\"old\":\"isPremium\",\"new\":\"isPremiun\"},{\"type\":\"entry\",\"name\":\"assets/x.txt\",\"content\":\"oi\"}]}. dexstr exige strings ASCII de mesmo tamanho."));
            a.put(text("r-reboot", "o que precisa de reboot", "reboot reiniciar lsposed bridge boot",
                    "após salvar mod/hook/js: force-stop + abrir o app alvo (sem reboot). após mudar escopo do LSPosed ou atualizar o módulo: reabrir os apps do escopo; apps do sistema (systemui/settings) só após reboot. apk rebuild/instalar: o app instalado reinicia sozinho. kb, mods, funções e settings ficam em /data/adb/anon_phone e persistem no reboot."));
            a.put(text("r-quick", "settings: presets rápidos", "settings preset animacao escala global secure",
                    "global: window_animation_scale=0, transition_animation_scale=0, animator_duration_scale=0, development_settings_enabled=1, stay_on_while_plugged_in=2, wifi_scan_throttle_enabled=0, tether_dun_required=0. secure: enabled_accessibility_services, default_input_method, adb_enabled (0/1)."));
        } catch (Throwable ignored) {}
        return a;
    }

    private static JSONObject recipe(String id, String title, String tags, String body, String unitJson) throws Exception {
        JSONObject o = text(id, title, tags, body);
        o.put("unit", new JSONObject(unitJson));
        return o;
    }

    private static JSONObject text(String id, String title, String tags, String body) throws Exception {
        JSONObject o = new JSONObject();
        o.put("id", id);
        o.put("title", title);
        o.put("tags", tags);
        o.put("body", body);
        o.put("builtin", true);
        return o;
    }

    private static JSONObject readStore(Activity a) {
        try {
            Payload.Result r = Payload.sh("cat " + shq(FILE) + " 2>/dev/null", 10);
            if (r.code == 0 && r.out != null && r.out.trim().length() > 0) {
                JSONObject o = new JSONObject(r.out);
                if (o.optJSONArray("items") == null) o.put("items", new JSONArray());
                return o;
            }
        } catch (Throwable ignored) {}
        JSONObject o = new JSONObject();
        try { o.put("version", 1); o.put("items", new JSONArray()); } catch (Throwable ignored) {}
        return o;
    }

    private static boolean writeStore(JSONObject store) {
        try {
            String b64 = Base64.encodeToString(store.toString().getBytes("UTF-8"), Base64.NO_WRAP);
            String cmd = "mkdir -p /data/adb/anon_phone && printf '%s' " + shq(b64)
                    + " | base64 -d > /data/adb/anon_phone/.kb.tmp && chmod 600 /data/adb/anon_phone/.kb.tmp"
                    + " && mv /data/adb/anon_phone/.kb.tmp " + FILE + " && echo OK";
            Payload.Result r = Payload.sh(cmd, 20);
            return r.code == 0 && r.out != null && r.out.indexOf("OK") >= 0;
        } catch (Throwable t) {
            return false;
        }
    }

    static String list(Activity a, String query) {
        JSONObject out = new JSONObject();
        try {
            JSONArray all = new JSONArray();
            JSONArray b = builtins();
            for (int i = 0; i < b.length(); i++) all.put(b.get(i));
            JSONObject store = readStore(a);
            JSONArray learned = store.optJSONArray("items");
            if (learned != null) {
                for (int i = 0; i < learned.length(); i++) {
                    JSONObject it = learned.optJSONObject(i);
                    if (it != null) all.put(it);
                }
            }
            String q = query == null ? "" : query.trim().toLowerCase(Locale.US);
            JSONArray items = new JSONArray();
            int bytes = 0;
            for (int i = 0; i < all.length(); i++) {
                JSONObject it = all.optJSONObject(i);
                if (it == null) continue;
                String hay = (it.optString("title", "") + " " + it.optString("tags", "") + " " + it.optString("body", "")).toLowerCase(Locale.US);
                if (q.length() > 0 && !hay.contains(q)) continue;
                items.put(it);
                bytes += it.toString().length();
            }
            out.put("ok", true);
            out.put("items", items);
            out.put("total", items.length());
            out.put("kbBytes", bytes);
            out.put("maxNote", MAX_NOTE);
            return out.toString();
        } catch (Throwable t) {
            try { out.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return out.toString();
        }
    }

    private static String keyOf(String id) { return "auto:" + id; }

    private static JSONObject buildNote(String id, String title, String tags, String body, String url) throws Exception {
        JSONObject it = new JSONObject();
        it.put("id", id);
        it.put("title", title);
        it.put("tags", tags);
        it.put("body", body.length() > MAX_NOTE ? (body.substring(0, MAX_NOTE) + "…") : body);
        if (url != null) it.put("url", url);
        it.put("builtin", false);
        it.put("learnedAt", System.currentTimeMillis());
        return it;
    }

    private static boolean storeNote(Activity a, JSONObject note) {
        try {
            JSONObject store = readStore(a);
            JSONArray items = store.optJSONArray("items");
            if (items == null) { items = new JSONArray(); store.put("items", items); }
            JSONArray next = new JSONArray();
            next.put(note);
            String nid = note.optString("id");
            for (int i = 0; i < items.length() && next.length() < MAX_ITEMS; i++) {
                JSONObject old = items.optJSONObject(i);
                if (old == null) continue;
                if (nid != null && nid.length() > 0 && nid.equals(old.optString("id"))) continue;
                next.put(old);
            }
            store.put("items", next);
            return writeStore(store);
        } catch (Throwable t) { return false; }
    }

    static String addNote(Activity a, String title, String tags, String body) {
        JSONObject out = new JSONObject();
        try {
            String t = title == null ? "" : title.trim();
            String b = body == null ? "" : body.trim();
            if (t.length() == 0) t = "nota";
            if (b.length() == 0) { out.put("error", "nota vazia"); return out.toString(); }
            if (t.length() > 90) t = t.substring(0, 90);
            JSONObject it = buildNote("w" + UUID.randomUUID().toString().substring(0, 10), t,
                    tags == null ? "nota" : tags, b, null);
            if (!storeNote(a, it)) { out.put("error", "falha ao salvar kb (root?)"); return out.toString(); }
            out.put("ok", true);
            out.put("title", t);
            out.put("bytes", it.optString("body").length());
            return out.toString();
        } catch (Throwable t) {
            try { out.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return out.toString();
        }
    }

    private static String uleb(ByteBuffer buf, int[] pos) {
        int r = 0, s = 0;
        while (pos[0] < buf.limit()) {
            int b = buf.get(pos[0]++) & 0xff;
            r |= (b & 0x7f) << s;
            if ((b & 0x80) == 0) break;
            s += 7;
            if (s > 28) break;
        }
        return null;
    }

    private static int[] scanDexSignals(File apk, String[] keys) {
        int[] hits = new int[keys.length];
        ZipFile z = null;
        try {
            z = new ZipFile(apk);
            Enumeration<? extends ZipEntry> en = z.entries();
            while (en.hasMoreElements()) {
                ZipEntry e = en.nextElement();
                String n = e.getName();
                if (!n.startsWith("classes") || !n.endsWith(".dex")) continue;
                if (e.getSize() > 24L * 1024 * 1024) continue;
                InputStream in = z.getInputStream(e);
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] b = new byte[65536];
                int r;
                while ((r = in.read(b)) > 0 && bos.size() < 24 * 1024 * 1024) bos.write(b, 0, r);
                in.close();
                byte[] data = bos.toByteArray();
                if (data.length < 0x70) continue;
                ByteBuffer buf = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
                int size = buf.getInt(0x38);
                int off = buf.getInt(0x3c);
                if (size < 0 || off < 0 || (long) off + (long) size * 4 > data.length) continue;
                for (int i = 0; i < size; i++) {
                    int strOff = buf.getInt(off + i * 4);
                    if (strOff < 0 || strOff >= data.length) continue;
                    int[] pos = { strOff };
                    int p0 = pos[0];
                    int u = 0, sh = 0;
                    while (p0 < data.length && sh <= 28) {
                        int bb = data[p0++] & 0xff;
                        u |= (bb & 0x7f) << sh;
                        if ((bb & 0x80) == 0) break;
                        sh += 7;
                    }
                    if (u <= 0 || u > 300 || p0 + u > data.length) continue;
                    String str = new String(data, p0, u, "UTF-8").toLowerCase(Locale.US);
                    for (int k = 0; k < keys.length; k++) {
                        if (hits[k] >= 6) continue;
                        if (str.contains(keys[k])) hits[k]++;
                    }
                }
            }
        } catch (Throwable ignored) {
        } finally { if (z != null) try { z.close(); } catch (Throwable ignored) {} }
        return hits;
    }

    static String autoLearn(Activity a, String pkg) {
        JSONObject out = new JSONObject();
        try {
            if (a == null || pkg == null || pkg.trim().length() == 0) { out.put("error", "pacote vazio"); return out.toString(); }
            final String p = pkg.trim();
            PackageManager pm = a.getPackageManager();
            PackageInfo pi = pm.getPackageInfo(p, 0);
            ApplicationInfo ai = pi.applicationInfo;
            String label;
            try { label = String.valueOf(pm.getApplicationLabel(ai)); } catch (Throwable t) { label = p; }
            String[] keys = {"premium", "vip", "license", "trial", "subscri", "purchase", "unlock", "root", "magisk", "lsposed", "frida", "signature", "installer", "emulator", "debug"};
            int[] hits = new int[keys.length];
            long apkSize = 0;
            String src = ai == null ? "" : String.valueOf(ai.sourceDir);
            if (src.length() > 0) {
                File f = new File(src);
                apkSize = f.length();
                hits = scanDexSignals(f, keys);
            }
            long flags = ai == null ? 0 : ai.flags;
            boolean sys = (flags & ApplicationInfo.FLAG_SYSTEM) != 0;
            boolean dbg = (flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0;
            int classes = 0;
            try { classes = DexClasses.list(a).size(); } catch (Throwable ignored) {}
            StringBuilder sb = new StringBuilder();
            sb.append("app ").append(label).append(" (").append(p).append(") v").append(pi.versionName == null ? "?" : pi.versionName)
              .append(" code ").append(pi.getLongVersionCode()).append(" uid ").append(ai == null ? "?" : ai.uid).append("\n");
            sb.append("apk ").append(apkSize).append("b · ").append(sys ? "system" : "user").append(dbg ? " · debuggable" : "").append("\n");
            sb.append("sinais no dex: ");
            boolean any = false;
            for (int i = 0; i < keys.length; i++) {
                if (hits[i] > 0) { if (any) sb.append(", "); sb.append(keys[i]).append("(").append(hits[i]).append(")"); any = true; }
            }
            if (!any) sb.append("nenhum");
            sb.append("\n");
            sb.append("onde olhar: ");
            if (hits[0] + hits[1] + hits[2] + hits[3] + hits[4] + hits[5] + hits[6] > 0)
                sb.append("mods hook/js em isPremium/isVip/checkLicense/getPurchaseState -> H.setResult(true); ");
            if (hits[7] + hits[8] + hits[9] + hits[10] > 0)
                sb.append("mod js escondendo File.exists/SystemProperties/Runtime.exec e paths su/magisk/lsposed; ");
            if (hits[11] > 0) sb.append("checar getPackageInfo/getSignature; ");
            sb.append("dex: anondex methods classes.dex \"isVip\" · apk: busca de classes na aba dex.");
            JSONObject it = buildNote(keyOf(p), "auto: " + label, "auto app " + p + " " + keys[0] + " " + keys[7], sb.toString(), null);
            it.put("pkg", p);
            out.put("ok", storeNote(a, it));
            out.put("note", it);
            return out.toString();
        } catch (Throwable t) {
            try { out.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return out.toString();
        }
    }

    static String learn(Activity a, String urlStr) {
        JSONObject out = new JSONObject();
        try {
            urlStr = urlStr == null ? "" : urlStr.trim();
            if (!urlStr.startsWith("http://") && !urlStr.startsWith("https://")) {
                out.put("error", "url precisa começar com http(s)://");
                return out.toString();
            }
            String title = urlStr;
            String body = "";
            HttpURLConnection conn = null;
            try {
                URL url = new URL(urlStr);
                conn = (HttpURLConnection) url.openConnection();
                conn.setConnectTimeout(10000);
                conn.setReadTimeout(20000);
                conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 15) ANON-Flex-KB");
                int code = conn.getResponseCode();
                if (code < 200 || code >= 300) {
                    out.put("error", "http " + code);
                    return out.toString();
                }
                InputStream in = conn.getInputStream();
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0 && bos.size() < 262144) bos.write(buf, 0, Math.min(n, 262144 - bos.size()));
                in.close();
                String raw = new String(bos.toByteArray(), "UTF-8");
                title = stripTitle(raw, urlStr);
                body = compact(raw);
            } finally {
                if (conn != null) try { conn.disconnect(); } catch (Throwable ignored) {}
            }
            if (body.length() > MAX_NOTE) body = body.substring(0, MAX_NOTE) + "…";
            JSONObject store = readStore(a);
            JSONArray items = store.optJSONArray("items");
            if (items == null) { items = new JSONArray(); store.put("items", items); }
            JSONObject it = new JSONObject();
            it.put("id", "w" + UUID.randomUUID().toString().substring(0, 10));
            it.put("title", title.length() > 90 ? title.substring(0, 90) : title);
            it.put("tags", "web");
            it.put("body", body);
            it.put("url", urlStr);
            it.put("builtin", false);
            it.put("learnedAt", System.currentTimeMillis());
            JSONArray next = new JSONArray();
            next.put(it);
            for (int i = 0; i < items.length() && next.length() < MAX_ITEMS; i++) {
                JSONObject old = items.optJSONObject(i);
                if (old != null) next.put(old);
            }
            store.put("items", next);
            if (!writeStore(store)) { out.put("error", "falha ao salvar kb (root?)"); return out.toString(); }
            out.put("ok", true);
            out.put("title", it.optString("title"));
            out.put("bytes", body.length());
            return out.toString();
        } catch (Throwable t) {
            try { out.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return out.toString();
        }
    }

    private static String stripTitle(String raw, String fallback) {
        try {
            java.util.regex.Matcher m = Pattern.compile("<title[^>]*>(.*?)</title>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL).matcher(raw);
            if (m.find()) {
                String s = clean(m.group(1));
                if (s.length() > 0) return s;
            }
        } catch (Throwable ignored) {}
        return fallback;
    }

    private static String clean(String s) {
        s = s.replaceAll("(?is)<(script|style|noscript|svg)[^>]*>.*?</\\1>", " ");
        s = s.replaceAll("(?s)<!--.*?-->", " ");
        s = s.replaceAll("(?s)<[^>]+>", " ");
        s = s.replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
                .replace("&quot;", "\"").replace("&#39;", "'");
        s = s.replaceAll("\\s+", " ").trim();
        return s;
    }

    private static String compact(String raw) {
        return clean(raw);
    }
}
