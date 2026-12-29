// [MAHI68] ApkAudit — static behavior/risk report for an opened APK (manifest + dex strings + libs).
package com.anon.flex;

import android.app.Activity;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

final class ApkAudit {
    private ApkAudit() {}

    static final class Sig {
        final String cat, label, detail;
        final String[] pats;
        Sig(String cat, String label, String detail, String... pats) {
            this.cat = cat; this.label = label; this.detail = detail; this.pats = pats;
        }
    }

    // high-signal token shapes folded in from apkleaks rules
    private static final Pattern[] SECRET_RX = {
        Pattern.compile("AKIA[0-9A-Z]{16}"),
        Pattern.compile("AIza[0-9A-Za-z_\\-]{35}"),
        Pattern.compile("sk_(live|test)_[0-9a-zA-Z]{24,}"),
        Pattern.compile("gh[pousr]_[A-Za-z0-9]{36}"),
        Pattern.compile("glpat-[0-9a-zA-Z\\-_]{20,}"),
        Pattern.compile("xox[baprs]-[0-9a-zA-Z\\-]{10,}"),
        Pattern.compile("[MNO][a-zA-Z0-9]{23}\\.[a-zA-Z0-9\\-_]{6}\\.[a-zA-Z0-9\\-_]{27}"),
        Pattern.compile("[0-9]{8,10}:AA[0-9A-Za-z\\-_]{33}"),
        Pattern.compile("SG\\.[0-9A-Za-z\\-_]{22}\\.[0-9A-Za-z\\-_]{43}"),
        Pattern.compile("key-[0-9a-zA-Z]{32}"),
        Pattern.compile("SK[0-9a-fA-F]{32}"),
        Pattern.compile("://[A-Za-z0-9._\\-]+:[A-Za-z0-9._\\-]+@[A-Za-z0-9.\\-]+\\.[A-Za-z]{2,}"),
        Pattern.compile("[0-9]+-[0-9a-z_]{32}\\.apps\\.googleusercontent\\.com")
    };

    private static final Sig[] SIGS = {
        new Sig("lock", "checagem de premium/licença", "trava recurso pago ou trial",
                "ispremium", "isvip", "ispro", "issubscribed", "islisenced", "islicensed", "haspurchased",
                "getpurchasestate", "checklicense", "istrial", "isunlocked", "billingclient", "querypurchases",
                "paywall", "trial_locked", "trial_expired", "license_valid"),
        new Sig("lock", "trial/expirado", "texto ou estado de trial", "trial", "expirou", "expired"),
        new Sig("root", "detecção de root", "procura su/magisk/keystore",
                "/system/bin/su", "/system/xbin/su", "/sbin/su", "magisk", "superuser", "busybox",
                "isrooted", "rooted", "test-keys", "/data/adb/ksu", "kernelsu", "ro.debuggable"),
        new Sig("root", "detecção de LSPosed/Xposed/Frida", "procura hooks e instrumentação",
                "lsposed", "xposed", "edxposed", "riru", "zygisk", "frida", "substrate", "de.robv", "xposedbridge"),
        new Sig("root", "detecção de emulador", "checa hardware virtual",
                "goldfish", "ranchu", "generic_x86", "bluestacks", "nox_player", "qemu", "genymotion"),
        new Sig("root", "checagem de assinatura", "compara certificado do apk",
                "getsignatures", "getpackagesignatures", "signinginfo", "check_signature", "checksignature",
                "signature_expect", "official_sig", "signaturehash", "appsignature"),
        new Sig("root", "detecção de instalador/loja", "olha de onde o app veio",
                "getinstallersource", "getinstallerpackagename", "installersource", "com.android.vending"),
        new Sig("root", "checagem de debuggable/desenvolvimento", "ro.debuggable, adb, test-keys",
                "ro.debuggable", "adb_enabled", "development_settings_enabled", "debuggable"),
        new Sig("pack", "packer/proteção terceirizada", "shell de proteção ou anti-tamper comercial",
                "com.tencent.stubshell", "libjiagu", "qihoo", "bangcle", "ijiami", "secneo", "appguard",
                "dexguard", "promon", "pairip", "airpush", "mtk_shell"),
        new Sig("dyn", "código dinâmico / dex loader", "carrega dex ou código em runtime",
                "dexclassloader", "inmemorydexclassloader", "loaddex", "pathclassloader", "loadlibrary",
                "runtime.exec", "processbuilder", "openfile://", "dlopen"),
        new Sig("dyn", "reflexão", "chama métodos por nome em runtime",
                "getdeclaredmethod", "getdeclaredfield", "class.forname", "setaccessible", "method.invoke"),
        new Sig("crypto", "TLS/cert pinning", "fixa certificado ou mexe em trust manager",
                "x509trustmanager", "checkservertrusted", "certificatepinner", "trustmanager", "sslcontext",
                "okhttp3", "certificatesha256", "publickeypin"),
        new Sig("net", "tráfego http direto", "HttpURLConnection/okhttp/websocket",
                "httpurlconnection", "okhttp", "retrofit", "websocket", "volley", "ktor", "dio"),
        new Sig("net", "VPN/proxy", "serviço vpn ou proxy local",
                "vpnservice", "http_proxy", "socks", "proxyselector", "localhost:127", "127.0.0.1"),
        new Sig("ui", "WebView + JS bridge", "webview com javascript interface",
                "addjavascriptinterface", "webviewclient", "shouldoverrideurlloading", "javascriptenabled",
                "evaluatejavascript", "shouldinterceptrequest"),
        new Sig("ui", "overlay por cima de apps", "janela flutuante/sistema",
                "system_alert_window", "type_application_overlay", "type_application", "windowmanager.layoutparams"),
        new Sig("ui", "acessibilidade", "serviço de acessibilidade (lê a tela)",
                "accessibilityservice", "accessibilitynodeinfo", "accessibilityevent", "performglobalaction"),
        new Sig("ui", "leitor de notificações", "escuta notificações",
                "notificationlistenerservice", "onservertornotification", "statusbar_notification"),
        new Sig("ui", "screen capture", "captura de tela/gravação",
                "mediarecord", "mediaprojection", "createscreencaptureintent", "imagescreenshot", "virtualdisplay"),
        new Sig("ui", "leitor de área de transferência", "clipboard",
                "getprimaryclip", "clipboardmanager", "setprimaryclip"),
        new Sig("data", "teclado/input", "InputMethod ou captura de teclas",
                "inputmethodservice", "accessibilityservice", "keyevent", "keycharacter", "dispatchkeyevent",
                "onkeydown", "inputconnection"),
        new Sig("data", "banco/prefs locais", "sqlite e shared prefs",
                "sqlitedatabase", "sqliteopenhelper", "sharedpreferences", "datastore", "roomdatabase"),
        new Sig("data", "exfil/upload", "upload de arquivo, multipart, base64",
                "multipart", "uploadfile", "tofile", "base64.encode", "socket", "senddatagram"),
        new Sig("data", "sms/contatos/chamadas", "mensagens, contatos e telefone",
                "sendtextmessage", "getinstances", "contentresolver", "contactscontract", "call_log",
                "telephonymanager", "getdeviceid", "getimei"),
        new Sig("data", "root/shell", "executa comandos de shell",
                "runtime.getruntime", "su -c", "sh -c", "chmod", "mount -o"),
        new Sig("feature", "câmera/microfone", "captura de mídia",
                "camera2", "cameramanager", "camerax", "audiomanager", "audiorecord", "mediarecorder"),
        new Sig("feature", "localização", "gps/rede",
                "locationmanager", "fusedlocationprovider", "getlastknownlocation", "requestlocationupdates"),
        new Sig("feature", "ads/analytics", "SDKs de anúncio e telemetria",
                "com.google.android.gms.ads", "applovin", "ironsource", "unityads", "facebook.ads",
                "appsflyer", "adjust", "amplitude", "mixpanel", "onesignal", "firebase.analytics", "crashlytics"),
        new Sig("feature", "pagamento", "billing/iap",
                "billing", "inapppurchase", "gms.iap", "purchase"),
        new Sig("stack", "Kotlin", "app feito em kotlin", "kotlin/jvm", "kotlinx"),
        new Sig("stack", "Flutter", "flutter engine", "io/flutter", "flutter/engine"),
        new Sig("stack", "React Native", "react native", "reactnative", "com/facebook/react"),
        new Sig("stack", "Unity", "engine unity", "com/unity3d", "unityplayer", "il2cpp"),
        new Sig("stack", "Cocos", "engine cocos", "org/cocos2d", "cocos2dx"),
        new Sig("stack", "Cordova/Capacitor", "web app empacotada", "cordova", "capacitor", "com/getcapacitor"),
        new Sig("stack", "Xamarin/.NET", "xamarin", "xamarin", "mono/android", "microsoft/maui")
    };

    private static final String[][] PERM_INFO = {
        {"android.permission.INTERNET", "internet"},
        {"android.permission.ACCESS_NETWORK_STATE", "estado da rede"},
        {"android.permission.CAMERA", "câmera"},
        {"android.permission.RECORD_AUDIO", "microfone"},
        {"android.permission.ACCESS_FINE_LOCATION", "localização precisa"},
        {"android.permission.ACCESS_COARSE_LOCATION", "localização aproximada"},
        {"android.permission.READ_CONTACTS", "lê contatos"},
        {"android.permission.WRITE_CONTACTS", "altera contatos"},
        {"android.permission.READ_SMS", "lê SMS"},
        {"android.permission.SEND_SMS", "envia SMS"},
        {"android.permission.RECEIVE_SMS", "recebe SMS"},
        {"android.permission.READ_CALL_LOG", "lê ligações"},
        {"android.permission.CALL_PHONE", "liga"},
        {"android.permission.READ_PHONE_STATE", "estado do telefone/imei"},
        {"android.permission.READ_EXTERNAL_STORAGE", "lê arquivos"},
        {"android.permission.WRITE_EXTERNAL_STORAGE", "grava arquivos"},
        {"android.permission.MANAGE_EXTERNAL_STORAGE", "todos os arquivos"},
        {"android.permission.SYSTEM_ALERT_WINDOW", "overlay sobre outros apps"},
        {"android.permission.BIND_ACCESSIBILITY_SERVICE", "acessibilidade"},
        {"android.permission.BIND_NOTIFICATION_LISTENER_SERVICE", "lê notificações"},
        {"android.permission.BIND_DEVICE_ADMIN", "admin do aparelho"},
        {"android.permission.BIND_VPN_SERVICE", "VPN"},
        {"android.permission.RECEIVE_BOOT_COMPLETED", "inicia no boot"},
        {"android.permission.FOREGROUND_SERVICE", "serviço em primeiro plano"},
        {"android.permission.REQUEST_INSTALL_PACKAGES", "instala apps"},
        {"android.permission.QUERY_ALL_PACKAGES", "lista todo os apps"},
        {"android.permission.USE_BIOMETRIC", "biometria"},
        {"android.permission.POST_NOTIFICATIONS", "notificações"},
        {"android.permission.WAKE_LOCK", "mantém acordado"},
        {"android.permission.CHANGE_WIFI_STATE", "muda wifi"},
        {"android.permission.ACCESS_WIFI_STATE", "estado do wifi"},
        {"android.permission.BLUETOOTH", "bluetooth"},
        {"android.permission.NFC", "nfc"},
        {"com.android.vending.BILLING", "compras no app"}
    };

    private static String shq(String s) {
        return "'" + (s == null ? "" : s.replace("'", "'\\''")) + "'";
    }

    private static String permLabel(String p) {
        for (String[] x : PERM_INFO) if (x[0].equals(p)) return x[1];
        return "";
    }

    private static void addHit(Map<String, JSONArray> hits, Map<String, Set<String>> seen, Sig s, String str) {
        try {
            Set<String> sn = seen.get(s.label);
            if (sn == null) { sn = new LinkedHashSet<String>(); seen.put(s.label, sn); }
            if (sn.size() >= 4) return;
            String ex = str.length() > 90 ? str.substring(0, 90) : str;
            if (!sn.add(ex)) return;
            JSONArray arr = hits.get(s.cat);
            if (arr == null) { arr = new JSONArray(); hits.put(s.cat, arr); }
            boolean found = false;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o != null && s.label.equals(o.optString("label"))) {
                    JSONArray exs = o.optJSONArray("examples");
                    if (exs != null) exs.put(ex);
                    found = true;
                    break;
                }
            }
            if (!found) {
                JSONObject o = new JSONObject();
                o.put("label", s.label);
                o.put("detail", s.detail);
                JSONArray exs = new JSONArray();
                exs.put(ex);
                o.put("examples", exs);
                arr.put(o);
            }
        } catch (Throwable ignored) {}
    }

    static volatile String sPlugins = "";

    static void setPlugins(String p) {
        String v = p == null ? "" : p.trim();
        if (v.length() > 0 && !v.matches("[a-z,]+")) v = "";
        sPlugins = v;
    }

    private static Sig labelSig(String label) {
        for (Sig s : SIGS) if (s.label.equals(label)) return s;
        return null;
    }

    private static void addAll(Set<String> dst, JSONArray src, int cap) {
        if (src == null || dst == null) return;
        for (int i = 0; i < src.length() && dst.size() < cap; i++) {
            String v = src.optString(i, "");
            if (v.length() > 0) dst.add(v);
        }
    }

    // scanner nativo (Rust, sem GC): roda fora do heap do app e devolve o mesmo shape de achados
    private static JSONObject rustScan(File wk, Map<String, JSONArray> hits, Map<String, Set<String>> seen,
                                       Set<String> hosts, Set<String> internalHosts, Set<String> secrets,
                                       Set<String> endpoints, JSONArray urls) {
        try {
            String pl = sPlugins;
            String plArg = (pl == null || pl.length() == 0) ? "" : " --plugins " + shq(pl);
            Payload.Result r = Payload.sh("T=/data/adb/anon_phone/tools/anon-scan; [ -x \"$T\" ] || exit 127; \"$T\" "
                    + shq(wk.getAbsolutePath()) + plArg + " 2>/dev/null", 45);
            if (r == null || r.code != 0 || r.out == null) return null;
            String txt = r.out.trim();
            int b = txt.indexOf('{'), e = txt.lastIndexOf('}');
            if (b < 0 || e <= b) return null;
            JSONObject o = new JSONObject(txt.substring(b, e + 1));
            if (!o.optBoolean("ok", false)) return null;
            JSONArray sigs = o.optJSONArray("signals");
            if (sigs != null) {
                for (int i = 0; i < sigs.length(); i++) {
                    JSONObject sg = sigs.optJSONObject(i);
                    if (sg == null) continue;
                    Sig s = labelSig(sg.optString("label", ""));
                    if (s == null) continue;
                    JSONArray hs = sg.optJSONArray("hits");
                    if (hs == null) continue;
                    for (int j = 0; j < hs.length(); j++) addHit(hits, seen, s, hs.optString(j, ""));
                }
            }
            addAll(hosts, o.optJSONArray("hosts"), 45);
            addAll(internalHosts, o.optJSONArray("internalHosts"), 20);
            addAll(secrets, o.optJSONArray("secrets"), 45);
            addAll(endpoints, o.optJSONArray("endpoints"), 25);
            JSONArray u = o.optJSONArray("urls");
            if (u != null && urls != null) {
                for (int i = 0; i < u.length() && i < 60; i++) urls.put(u.optString(i, ""));
            }
            return o;
        } catch (Throwable t) {
            return null;
        }
    }

    static String auditPlugins(Activity a, String pkg, String plugins) {
        setPlugins(plugins);
        return analyze(a, pkg);
    }

    static String analyze(Activity a, String pkg) {
        JSONObject out = new JSONObject();
        try {
            if (!ApkWork.validPkg(pkg)) { out.put("error", "pacote inválido"); return out.toString(); }
            try { if (a != null) RootLink.init(a.getApplicationContext()); } catch (Throwable ignored) {}
            File wk = ApkWork.workFile(a, pkg);
            if (!wk.isFile()) { out.put("error", "abra o APK primeiro"); return out.toString(); }

            // manifest
            String mfText = "";
            try {
                JSONObject md = new JSONObject(ApkWork.manifestDec(a, pkg));
                if (md.optBoolean("ok")) mfText = md.optString("text", "");
            } catch (Throwable ignored) {}
            try {
                Matcher pmk = Pattern.compile(" package=\"([^\"]+)\"").matcher(mfText);
                if (pmk.find() && !pkg.equals(pmk.group(1))) {
                    out.put("error", "work.apk é de outro pacote (" + pmk.group(1) + ") — reabra o apk de " + pkg);
                    return out.toString();
                }
            } catch (Throwable ignored) {}
            boolean dbg = Pattern.compile("android:debuggable=\"true\"").matcher(mfText).find();
            boolean backup = Pattern.compile("android:allowBackup=\"true\"").matcher(mfText).find();
            boolean cleartext = Pattern.compile("android:usesCleartextTraffic=\"true\"").matcher(mfText).find();
            boolean hasNetCfg = mfText.contains("networkSecurityConfig");
            boolean testOnly = Pattern.compile("android:testOnly=\"true\"").matcher(mfText).find();
            boolean grantUri = mfText.contains("android:grantUriPermissions=\"true\"");
            boolean requestLegacy = mfText.contains("requestLegacyExternalStorage=\"true\"");
            boolean hasTaskAffinity = mfText.contains("android:taskAffinity");
            Matcher shu = Pattern.compile("android:sharedUserId=\"([^\"]+)\"").matcher(mfText);
            String sharedUserId = shu.find() ? shu.group(1) : "";
            boolean fullBackup = mfText.contains("android:fullBackupContent");
            Set<String> perms = new LinkedHashSet<String>();
            Matcher pm = Pattern.compile("<uses-permission[^>]*android:name=\"([^\"]+)\"").matcher(mfText);
            while (pm.find()) perms.add(pm.group(1));
            Matcher pm2 = Pattern.compile("<permission[^>]*android:name=\"([^\"]+)\"").matcher(mfText);
            while (pm2.find()) perms.add(pm2.group(1));

            // exported components
            JSONArray exported = new JSONArray();
            Matcher cm = Pattern.compile("<(activity|activity-alias|service|receiver|provider)\\b([^>]*)>").matcher(mfText);
            while (cm.find()) {
                String kind = cm.group(1), attrs = cm.group(2);
                if (!Pattern.compile("android:exported=\"true\"").matcher(attrs).find()) continue;
                Matcher nm = Pattern.compile("android:name=\"([^\"]+)\"").matcher(attrs);
                String name = nm.find() ? nm.group(1) : "?";
                JSONObject c = new JSONObject();
                c.put("kind", kind);
                c.put("name", name);
                if (attrs.contains("android:permission=")) c.put("guarded", true);
                if ("provider".equals(kind) && attrs.contains("android:grantUriPermissions=\"true\"")) {
                    c.put("grantUri", true);
                }
                if (attrs.contains("android:taskAffinity")) c.put("taskAffinity", true);
                exported.put(c);
            }

            // zip scan
            Map<String, JSONArray> hits = new LinkedHashMap<String, JSONArray>();
            Map<String, Set<String>> seen = new LinkedHashMap<String, Set<String>>();
            Set<String> hosts = new LinkedHashSet<String>();
            Set<String> internalHosts = new LinkedHashSet<String>();
            Set<String> secrets = new LinkedHashSet<String>();
            Set<String> endpoints = new LinkedHashSet<String>();
            Set<String> deepLinks = new LinkedHashSet<String>();
            Matcher dl = Pattern.compile("<data[^>]*>").matcher(mfText);
            while (dl.find()) deepLinks.add(dl.group(0).replaceAll("\\s+", " ").replaceAll("android:", ""));
            List<String> libs = new ArrayList<String>();
            long libBytes = 0, assetBytes = 0;
            int assets = 0, dexN = 0, stringsScanned = 0;
            long dexBytes = 0;
            JSONArray urls = new JSONArray();
            JSONObject rs = rustScan(wk, hits, seen, hosts, internalHosts, secrets, endpoints, urls);
            boolean rustOk = rs != null;
            ZipFile z = new ZipFile(wk);
            Enumeration<? extends ZipEntry> en = z.entries();
            List<String> dexNames = new ArrayList<String>();
            while (en.hasMoreElements()) {
                ZipEntry e = en.nextElement();
                String n = e.getName();
                if (n.startsWith("lib/") && n.endsWith(".so")) {
                    libs.add(n.substring(Math.max(n.indexOf('/', 4) + 1, 0)));
                    libBytes += e.getSize();
                } else if (n.startsWith("assets/") && !e.isDirectory()) {
                    assets++;
                    assetBytes += e.getSize();
                } else if (n.startsWith("classes") && n.endsWith(".dex")) {
                    dexNames.add(n);
                }
            }
            for (String dn : dexNames) {
                ZipEntry de = z.getEntry(dn);
                if (de == null || de.getSize() > 40L * 1024 * 1024) continue;
                dexN++;
                dexBytes += de.getSize();
                if (rustOk) continue; // strings já vieram do binário Rust (sem GC)
                byte[] data = readAll(z.getInputStream(de), 40 * 1024 * 1024);
                if (data == null || data.length < 0x70) continue;
                ByteBuffer buf = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
                int size = buf.getInt(0x38), off = buf.getInt(0x3c);
                if (size < 0 || off < 0 || (long) off + (long) size * 4 > data.length) continue;
                for (int i = 0; i < size; i++) {
                    int strOff = buf.getInt(off + i * 4);
                    if (strOff < 0 || strOff >= data.length) continue;
                    int p0 = strOff, u = 0, sh = 0;
                    while (p0 < data.length && sh <= 28) {
                        int bb = data[p0++] & 0xff;
                        u |= (bb & 0x7f) << sh;
                        if ((bb & 0x80) == 0) break;
                        sh += 7;
                    }
                    if (u <= 0 || u > 500 || p0 + u > data.length) continue;
                    String raw = new String(data, p0, u, "UTF-8");
                    stringsScanned++;
                    String low = raw.toLowerCase(Locale.US);
                    for (Sig s : SIGS) {
                        for (String pat : s.pats) {
                            if (low.contains(pat)) { addHit(hits, seen, s, raw); break; }
                        }
                    }
                    // secrets + api paths + brute surface
                    if (secrets.size() < 45) {
                        if (raw.length() >= 16 && raw.length() <= 512) {
                            for (Pattern rx : SECRET_RX) {
                                if (rx.matcher(raw).find()) {
                                    secrets.add(raw.length() > 100 ? raw.substring(0, 100) : raw);
                                    break;
                                }
                            }
                        }
                        boolean jwt = raw.startsWith("eyJ") && raw.length() >= 40 && raw.length() <= 800
                                && raw.indexOf('.') > 10 && raw.indexOf('.', raw.indexOf('.') + 1) > 0
                                && raw.indexOf(' ') < 0;
                        boolean looksKey = jwt || low.contains("aiza") || low.contains("akia") || low.contains("asia")
                                || low.contains("sk_live_") || low.contains("sk_test_") || low.contains("rk_live_")
                                || low.contains("sk-proj-") || low.contains("sk-ant-") || low.contains("sk-or-")
                                || low.contains("ghp_") || low.contains("gho_") || low.contains("github_pat_")
                                || low.contains("glpat-") || low.contains("xoxb-") || low.contains("xoxp-")
                                || low.contains("xapp-") || low.contains("pk_live_") || low.contains("pk_test_")
                                || low.contains("-----begin") || low.contains("firebaseio.com") || low.contains("firebasedatabase.app")
                                || low.contains("amazonaws.com") || low.contains("blob.core.windows.net")
                                || low.contains("storage.googleapis.com") || low.contains("hooks.slack.com/services/")
                                || low.contains("mongodb://") || low.contains("mongodb+srv://") || low.contains("postgres://")
                                || low.contains("postgresql://") || low.contains("mysql://") || low.contains("redis://")
                                || low.contains("jdbc:")
                                || ((low.contains("apikey") || low.contains("api_key") || low.contains("secret")
                                || low.contains("password") || low.contains("passwd") || low.contains("bearer "))
                                && !low.contains(" ") && u >= 12 && u <= 200)
                                || ((low.contains("client_secret") || low.contains("private_key") || low.contains("refresh_token")
                                || low.contains("signing_key") || low.contains("encryption_key"))
                                && (low.contains("=") || low.contains(":") || low.contains("\"")) && u >= 16 && u <= 240);
                        if (looksKey) secrets.add(raw.length() > 100 ? raw.substring(0, 100) : raw);
                    }
                    if (endpoints.size() < 25 && u >= 4 && u <= 200
                            && (low.startsWith("/") || low.contains("/api/") || low.contains("/v1/") || low.contains("/v2/"))
                            && (low.contains("login") || low.contains("auth") || low.contains("license")
                            || low.contains("verify") || low.contains("token") || low.contains("otp")
                            || low.contains("code") || low.contains("activate") || low.contains("premium")
                            || low.contains("user") || low.contains("account") || low.contains("pay"))) {
                        endpoints.add(raw);
                    }
                    int urlAt = low.indexOf("http://");
                    if (urlAt < 0) urlAt = low.indexOf("https://");
                    if (urlAt >= 0) {
                        String urlRaw = raw.substring(urlAt).trim();
                        try {
                            String h = new java.net.URL(urlRaw).getHost();
                            if (h != null && h.length() > 0) {
                                String hl = h.toLowerCase(Locale.US);
                                if (hl.contains(".") && hosts.size() < 45) hosts.add(hl);
                                boolean priv4 = hl.startsWith("192.168.") || hl.startsWith("10.") || hl.equals("10.0.2.2")
                                        || hl.startsWith("127.") || hl.equals("0.0.0.0") || hl.equals("localhost");
                                if (!priv4 && hl.startsWith("172.")) {
                                    try {
                                        int oct = Integer.parseInt(hl.split("\\.")[1]);
                                        if (oct >= 16 && oct <= 31) priv4 = true;
                                    } catch (Throwable ignored) {}
                                }
                                if (!priv4 && (hl.endsWith(".local") || hl.startsWith("dev.") || hl.contains(".dev.")
                                        || hl.contains("staging") || hl.startsWith("test.") || hl.contains(".test.")
                                        || hl.endsWith(".internal"))) priv4 = true;
                                if (priv4 && internalHosts.size() < 20) internalHosts.add(hl);
                            }
                        } catch (Throwable ignored) {}
                    }
                }
                if (stringsScanned > 900000) break;
            }
            z.close();
            if (rustOk) {
                stringsScanned = rs.optInt("stringsScanned", 0);
                if (rs.optInt("dexCount", 0) > 0) dexN = rs.optInt("dexCount", dexN);
            }

            // assemble
            JSONArray permArr = new JSONArray();
            for (String p : perms) {
                JSONObject o = new JSONObject();
                o.put("name", p);
                String lb = permLabel(p);
                if (lb.length() > 0) o.put("label", lb);
                permArr.put(o);
            }
            JSONObject manifest = new JSONObject();
            manifest.put("debuggable", dbg);
            manifest.put("allowBackup", backup);
            manifest.put("cleartext", cleartext);
            manifest.put("networkSecurityConfig", hasNetCfg);
            manifest.put("testOnly", testOnly);
            manifest.put("grantUriPermissions", grantUri);
            manifest.put("requestLegacyExternalStorage", requestLegacy);
            manifest.put("taskAffinity", hasTaskAffinity);
            manifest.put("sharedUserId", sharedUserId);
            manifest.put("fullBackupContent", fullBackup);
            manifest.put("permissions", permArr);
            manifest.put("exported", exported);
            manifest.put("text", mfText.length() > 20000 ? mfText.substring(0, 20000) : mfText);

            JSONObject scan = new JSONObject();
            scan.put("dex", dexN);
            scan.put("dexBytes", dexBytes);
            scan.put("strings", stringsScanned);
            scan.put("libs", new JSONArray(libs.subList(0, Math.min(libs.size(), 60))));
            scan.put("libBytes", libBytes);
            scan.put("assets", assets);
            scan.put("assetBytes", assetBytes);

            JSONObject cats = new JSONObject();
            for (Map.Entry<String, JSONArray> e : hits.entrySet()) cats.put(e.getKey(), e.getValue());

            // risk score + summary
            int score = 0;
            List<String> flags = new ArrayList<String>();
            if (cats.has("root")) { score += 2; flags.add("detecta root/hooks/assinatura"); }
            if (dbg) { score += 2; flags.add("debuggable=true"); }
            if (cleartext) { score += 1; flags.add("http sem tls liberado"); }
            if (backup) { score += 1; flags.add("allowBackup=true"); }
            if (cats.has("pack")) { score += 2; flags.add("packer/proteção"); }
            if (cats.has("ui") && (cats.optJSONArray("ui") != null)) { score += 1; }
            if (perms.contains("android.permission.SEND_SMS") || perms.contains("android.permission.READ_SMS")) {
                score += 1; flags.add("SMS");
            }
            if (perms.contains("android.permission.BIND_ACCESSIBILITY_SERVICE") || perms.contains("android.permission.SYSTEM_ALERT_WINDOW")) {
                score += 1; flags.add("acessibilidade/overlay");
            }
            if (cats.has("lock")) flags.add("trava premium/licença");
            out.put("ok", true);
            out.put("pkg", pkg);
            out.put("score", score);
            out.put("flags", new JSONArray(flags));
            out.put("manifest", manifest);
            out.put("scan", scan);
            out.put("signals", cats);
            out.put("hosts", new JSONArray(hosts));
            out.put("internalHosts", new JSONArray(internalHosts));
            out.put("secrets", new JSONArray(secrets));
            out.put("endpoints", new JSONArray(endpoints));
            out.put("urls", urls);
            out.put("deepLinks", new JSONArray(deepLinks));
            JSONArray unlockArr = rs == null ? new JSONArray() : (rs.optJSONArray("unlock") == null ? new JSONArray() : rs.optJSONArray("unlock"));
            JSONArray bypassArr = rs == null ? new JSONArray() : (rs.optJSONArray("bypass") == null ? new JSONArray() : rs.optJSONArray("bypass"));
            JSONArray prefFlags = rs == null ? new JSONArray() : (rs.optJSONArray("flags") == null ? new JSONArray() : rs.optJSONArray("flags"));
            JSONArray codesArr = rs == null ? new JSONArray() : (rs.optJSONArray("codes") == null ? new JSONArray() : rs.optJSONArray("codes"));
            JSONArray hintsArr = rs == null ? new JSONArray() : (rs.optJSONArray("hints") == null ? new JSONArray() : rs.optJSONArray("hints"));
            out.put("unlock", unlockArr);
            out.put("bypass", bypassArr);
            out.put("prefFlags", prefFlags);
            out.put("codes", codesArr);
            out.put("hints", hintsArr);

            // findings (surface de quebra / hardening) + brute hints
            JSONArray findings = new JSONArray();
            java.util.List<String[]> fs = new ArrayList<String[]>();
            if (dbg) fs.add(new String[]{"alta", "debuggable=true", "qualquer um pode attachar debugger/ler memória; patch android:debuggable=false", "manifest"});
            if (cleartext) fs.add(new String[]{"alta", "http sem tls", "tráfego em claro; patch usesCleartextTraffic=false ou networkSecurityConfig", "manifest"});
            if (backup) fs.add(new String[]{"média", "allowBackup=true", "adb backup pode copiar prefs/banco; patch allowBackup=false", "manifest"});
            if (exported.length() > 0) {
                int open = 0;
                for (int i = 0; i < exported.length(); i++) {
                    JSONObject eo = exported.optJSONObject(i);
                    if (eo != null && !eo.optBoolean("guarded", false)) open++;
                }
                if (open > 0) fs.add(new String[]{"alta", open + " componente(s) exportado(s) sem permission", "activities/services/receivers acessíveis por outros apps via intent; revise exported/permission", "manifest"});
            }
            if (secrets.size() > 0) fs.add(new String[]{"alta", secrets.size() + " segredo/chave em string do dex", "api keys/firebase/tokens embutidos: extrair e testar contra a API; rotacionar", "secrets"});
            if (endpoints.size() > 0) fs.add(new String[]{"média", endpoints.size() + " endpoint(s) de API/auth/licença", "testar replay, brute de OTP/código, IDOR; server-side não se resolve só com patch local", "endpoints"});
            if (internalHosts.size() > 0) fs.add(new String[]{"alta", internalHosts.size() + " host(s) interno(s)/dev no dex", "endereços de rede local/staging: [" + internalHosts.iterator().next() + "] — alcançável se na mesma rede; testar com curl", "network"});
            if (hosts.size() > 0) fs.add(new String[]{"info", hosts.size() + " domínio(s) no dex", "mapear hosts e rotas; possível alvo de MITM se cleartext/pinning ausente", "network"});
            if (testOnly) fs.add(new String[]{"média", "testOnly=true", "apk marcado como teste: instala via adb/root, ativa flags de debug em alguns fluxos; patch para false ao buildar", "manifest"});
            if (grantUri) fs.add(new String[]{"média", "provider com grantUriPermissions", "URIs concedidas temporariamente a outros apps; testar leitura via content:// e path traversal", "manifest"});
            if (requestLegacy) fs.add(new String[]{"info", "requestLegacyExternalStorage=true", "acesso amplo a /sdcard em versões antigas do Android; explorar leitura de arquivos alheios", "manifest"});
            if (sharedUserId.length() > 0) fs.add(new String[]{"média", "sharedUserId=" + sharedUserId, "compartilha uid com outro app: mesma assinatura acessa dados um do outro", "manifest"});
            if (hasTaskAffinity) fs.add(new String[]{"info", "taskAffinity no manifest", "risco de task hijacking se alguma activity exportada abre com affinity do app", "manifest"});
            if (cats.has("root") || cats.has("pack")) fs.add(new String[]{"média", "checagens de root/assinatura/proteção", "testar bypass por hook/js (File.exists, getPackageInfo, getSignature) ou patch de retorno", "bypass"});
            if (cats.has("lock")) fs.add(new String[]{"alta", "trava de premium/licença", "tentar retorno true em isPremium/checkLicense ou interceptar resposta do servidor", "lock"});
            if (unlockArr.length() > 0) fs.add(new String[]{"alta", unlockArr.length() + " método(s) de desbloqueio mapeados", "hook forçando retorno: " + unlockArr.optJSONObject(0).optString("class") + "#" + unlockArr.optJSONObject(0).optString("method") + " -> " + unlockArr.optJSONObject(0).optString("value") + " · use o agente para salvar o mod", "unlock"});
            if (bypassArr.length() > 0) fs.add(new String[]{"alta", bypassArr.length() + " método(s) de anti-root/assinatura mapeados", "hook forçando retorno: " + bypassArr.optJSONObject(0).optString("class") + "#" + bypassArr.optJSONObject(0).optString("method") + " -> " + bypassArr.optJSONObject(0).optString("value") + " · use o agente para salvar o mod", "bypass"});
            if (codesArr.length() > 0) fs.add(new String[]{"média", codesArr.length() + " código(s)/endpoint(s) de ativação", "valores hardcoded no dex: " + codesArr.optString(0), "codes"});
            if (prefFlags.length() > 0) fs.add(new String[]{"info", prefFlags.length() + " chave(s) de flag premium/licença", "testar gravar true em shared_prefs: " + prefFlags.optString(0), "prefs"});
            if (cats.has("ui")) fs.add(new String[]{"média", "WebView/overlay/acessibilidade", "se JS bridge: inspecionar addJavascriptInterface; overlay: clicar por cima", "ui"});
            if (deepLinks.size() > 0) fs.add(new String[]{"média", deepLinks.size() + " deep link(s) no manifest", "testar parâmetros de intent (path traversal, intent redirect, open redirect)", "deeplink"});
            if (cats.has("data")) fs.add(new String[]{"info", "shell/dados locais", "prefs/sqlite/arquivos podem ser lidos via root; exportar antes de editar", "data"});
            for (String[] f : fs) {
                JSONObject o = new JSONObject();
                o.put("sev", f[0]); o.put("title", f[1]); o.put("detail", f[2]); o.put("kind", f[3]);
                findings.put(o);
            }
            out.put("findings", findings);
            // brute force hints derived from surface
            JSONArray brute = new JSONArray();
            if (cats.has("lock")) brute.put("premium: hook isPremium/checkLicense -> true, ou interceptar/api replay");
            if (endpoints.size() > 0) brute.put("api: testar endpoints " + endpoints.size() + " com wordlist (code/otp/pin/4d) e checar rate-limit");
            if (hosts.size() > 0) brute.put("host: enumerar rotas " + hosts.iterator().next() + " (login/license/verify) e métodos GET/POST");
            if (secrets.size() > 0) brute.put("segredos: testar chaves embutidas (firebase/google/aws) e tokens");
            if (internalHosts.size() > 0) brute.put("rede interna: probe http nos hosts " + internalHosts.iterator().next() + " (mesma wifi)");
            if (exported.length() > 0) brute.put("intents: abrir componentes exportados com extras/URI (deeplink fuzz)");
            if (cats.has("root")) brute.put("anti-root/assinatura: hooks File.exists, SystemProperties, getPackageInfo, getSignature");
            if (cats.has("ui")) brute.put("webview: URL javascript: e JS bridge; overlay/acessibilidade: registrar evento");
            out.put("brute", brute);
            return out.toString();
        } catch (Throwable t) {
            try { out.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return out.toString();
        }
    }

    private static byte[] readAll(InputStream in, int max) {
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] b = new byte[65536];
            int r;
            while ((r = in.read(b)) > 0 && bos.size() < max) bos.write(b, 0, Math.min(r, max - bos.size()));
            in.close();
            return bos.toByteArray();
        } catch (Throwable t) { return null; }
    }
}
