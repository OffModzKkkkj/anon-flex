// [MAHI68] Agent — offline planner: reads the app's dex methods + audit signals and drafts a ready-to-save mod.
package com.anon.flex;

import android.app.Activity;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;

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
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

final class Agent {
    private Agent() {}

    static final class MethodRef {
        final String cls, name, ret;
        MethodRef(String c, String n, String r) { cls = c; name = n; ret = r; }
    }

    private static String readStr(ByteBuffer buf, int stringIdsOff, int idx) {
        int size = buf.limit();
        int off = stringIdsOff + idx * 4;
        if (idx < 0 || off < 0 || off + 4 > size) return null;
        int p = buf.getInt(off);
        if (p < 0 || p >= size) return null;
        int shift = 0;
        while (p < size) {
            int b = buf.get(p++) & 0xff;
            if ((b & 0x80) == 0) break;
            shift += 7;
            if (shift > 28) return null;
        }
        ByteArrayOutputStream bos = new ByteArrayOutputStream(48);
        while (p < size) {
            int b = buf.get(p++) & 0xff;
            if (b == 0) break;
            bos.write(b);
        }
        try { return new String(bos.toByteArray(), "UTF-8"); } catch (Throwable t) { return null; }
    }

    private static int uleb(ByteBuffer buf, int[] pos, int limit) {
        int r = 0, shift = 0, p = pos[0];
        while (p < limit && shift <= 28) {
            int b = buf.get(p++) & 0xff;
            r |= (b & 0x7f) << shift;
            if ((b & 0x80) == 0) break;
            shift += 7;
        }
        pos[0] = p;
        return r;
    }

    private static void scanDex(byte[] data, List<MethodRef> out) {
        scanDexEx(data, out, null);
    }

    // onlyCls != null: lista todos os métodos daquela classe, inclusive pacotes de sistema
    private static void scanDexEx(byte[] data, List<MethodRef> out, String onlyCls) {
        try {
            if (data == null || data.length < 0x70) return;
            if (data[0] != 'd' || data[1] != 'e' || data[2] != 'x' || data[3] != '\n') return;
            ByteBuffer buf = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
            int strSize = buf.getInt(0x38), strOff = buf.getInt(0x3c);
            int typeSize = buf.getInt(0x40), typeOff = buf.getInt(0x44);
            int protoSize = buf.getInt(0x48), protoOff = buf.getInt(0x4c);
            int methodSize = buf.getInt(0x58), methodOff = buf.getInt(0x5c);
            int clsSize = buf.getInt(0x60), clsOff = buf.getInt(0x64);
            if (strSize < 0 || typeSize < 0 || protoSize < 0 || methodSize < 0 || clsSize < 0) return;
            if ((long) strOff + (long) strSize * 4 > data.length) return;
            if ((long) typeOff + (long) typeSize * 4 > data.length) return;
            if ((long) protoOff + (long) protoSize * 12 > data.length) return;
            if ((long) methodOff + (long) methodSize * 8 > data.length) return;
            if ((long) clsOff + (long) clsSize * 32 > data.length) return;
            int[] pos = new int[1];
            for (int i = 0; i < clsSize && out.size() < 6000; i++) {
                int classIdx = buf.getInt(clsOff + i * 32);
                int classDataOff = buf.getInt(clsOff + i * 32 + 24);
                if (classIdx < 0 || classIdx >= typeSize) continue;
                int descIdx = buf.getInt(typeOff + classIdx * 4);
                String desc = readStr(buf, strOff, descIdx);
                if (desc == null || !desc.startsWith("L") || !desc.endsWith(";")) continue;
                String cls = desc.substring(1, desc.length() - 1).replace('/', '.');
                if (onlyCls != null) {
                    if (!onlyCls.equals(cls)) continue;
                } else if (cls.startsWith("android.") || cls.startsWith("androidx.") || cls.startsWith("java.")
                        || cls.startsWith("javax.") || cls.startsWith("kotlin.") || cls.startsWith("kotlinx.")
                        || cls.startsWith("dalvik.") || cls.startsWith("org.json.") || cls.startsWith("com.google.")) continue;
                if (classDataOff <= 0 || classDataOff >= data.length) continue;
                pos[0] = classDataOff;
                int staticFields = uleb(buf, pos, data.length);
                int instFields = uleb(buf, pos, data.length);
                int directMethods = uleb(buf, pos, data.length);
                int virtualMethods = uleb(buf, pos, data.length);
                for (int f = 0; f < staticFields + instFields && pos[0] < data.length; f++) {
                    uleb(buf, pos, data.length);
                    uleb(buf, pos, data.length);
                    if (pos[0] > data.length) break;
                }
                int[] counts = {directMethods, virtualMethods};
                for (int pass = 0; pass < 2; pass++) {
                    int methodIdx = 0;
                    for (int m = 0; m < counts[pass] && pos[0] < data.length; m++) {
                        int diff = uleb(buf, pos, data.length);
                        uleb(buf, pos, data.length); // access flags
                        uleb(buf, pos, data.length); // code_off
                        methodIdx += diff;
                        if (methodIdx < 0 || methodIdx >= methodSize) continue;
                        int moff = methodOff + methodIdx * 8;
                        int protoIdx = buf.getShort(moff + 2) & 0xffff;
                        int nameIdx = buf.getInt(moff + 4);
                        String name = readStr(buf, strOff, nameIdx);
                        String ret = "?";
                        if (protoIdx >= 0 && protoIdx < protoSize) {
                            int retTypeIdx = buf.getInt(protoOff + protoIdx * 12 + 4);
                            if (retTypeIdx >= 0 && retTypeIdx < typeSize) {
                                int rd = buf.getInt(typeOff + retTypeIdx * 4);
                                String r = readStr(buf, strOff, rd);
                                if (r != null) ret = r;
                            }
                        }
                        if (name == null || name.startsWith("<")) continue;
                        out.add(new MethodRef(cls, name, ret));
                        if (out.size() >= 6000) break;
                    }
                }
            }
        } catch (Throwable ignored) {}
    }

    private static byte[] readEntry(ZipFile z, ZipEntry e) {
        InputStream in = null;
        try {
            in = z.getInputStream(e);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] b = new byte[32768];
            int n;
            long total = 0;
            while ((n = in.read(b)) > 0 && total < 48L * 1024 * 1024) {
                bos.write(b, 0, n);
                total += n;
            }
            return bos.toByteArray();
        } catch (Throwable t) {
            return null;
        } finally {
            try { if (in != null) in.close(); } catch (Throwable ignored) {}
        }
    }

    // alvos que não recebem mod automático: sistema/root/gerenciador de root evita bootloop
    private static final String[] PROTECTED_PKGS = {
            "android", "com.android.", "com.google.android.", "com.miui.", "com.xiaomi.",
            "com.qualcomm.", "com.mediatek.", "com.samsung.", "com.huawei.", "com.oplus.", "com.coloros.",
            "com.topjohnwu.magisk", "io.github.vvb2060.magisk", "me.weishu.kernelsu", "me.weishu.kernelsu.next",
            "com.kingroot.kinguser", "com.kingo.root", "eu.chainfire.supersu", "com.noshufou.android.su",
            "com.koushikdutta.superuser", "org.lsposed.manager", "io.github.lsposed.manager",
            "com.termux", "com.offsec.nethunter", "com.kali.linux"
    };
    private static final byte[][] ROOT_MARKERS;
    static {
        String[] mk = {"com/topjohnwu/superuser", "com/topjohnwu/libsu", "eu/chainfire/libsuperuser",
                "com/stericson/RootTools", "com/kingroot", "me/weishu/kernelsu", "RootShell"};
        ROOT_MARKERS = new byte[mk.length][];
        for (int i = 0; i < mk.length; i++) ROOT_MARKERS[i] = mk[i].getBytes(java.nio.charset.StandardCharsets.US_ASCII);
    }

    private static boolean containsBytes(byte[] data, byte[] pat) {
        if (data == null || pat == null || pat.length == 0) return false;
        byte first = pat[0];
        int lim = data.length - pat.length;
        outer:
        for (int i = 0; i <= lim; i++) {
            if (data[i] != first) continue;
            for (int j = 1; j < pat.length; j++) if (data[i + j] != pat[j]) continue outer;
            return true;
        }
        return false;
    }

    private static boolean hasRootLibs(File wk) {
        try {
            ZipFile z = new ZipFile(wk);
            try {
                Enumeration<? extends ZipEntry> en = z.entries();
                while (en.hasMoreElements()) {
                    String n = en.nextElement().getName();
                    if (!(n.equals("classes.dex") || (n.startsWith("classes") && n.endsWith(".dex")))) continue;
                    byte[] dex = ApkWork.readEntryBytes(wk, n, 40 * 1024 * 1024);
                    if (dex == null) continue;
                    for (byte[] pat : ROOT_MARKERS) if (containsBytes(dex, pat)) return true;
                }
            } finally { try { z.close(); } catch (Throwable ignored) {} }
        } catch (Throwable ignored) {}
        return false;
    }

    static boolean riskyTarget(Activity a, String pkg) {
        if (pkg == null) return true;
        String p = pkg.trim();
        if (p.length() == 0) return true;
        for (String pre : PROTECTED_PKGS) {
            if (pre.endsWith(".") ? p.startsWith(pre) : p.equals(pre)) return true;
        }
        try {
            if (a != null) {
                PackageManager pm = a.getPackageManager();
                PackageInfo pi = pm.getPackageInfo(p, 0);
                if (pi != null) {
                    if (pi.applicationInfo != null && (pi.applicationInfo.flags
                            & (ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0) return true;
                    String suid = pi.sharedUserId;
                    if (suid != null && (suid.contains("system") || suid.contains("root") || suid.contains("shell"))) return true;
                }
            }
        } catch (Throwable ignored) {}
        try {
            File wk = ApkWork.workFile(a, p);
            if (wk.isFile() && hasRootLibs(wk)) return true;
        } catch (Throwable ignored) {}
        return false;
    }

    // lista os métodos de uma classe específica do dex (para montar hook/função direto da aba classes)
    static String classMethods(Activity a, String pkg, String entry, String cls) {
        JSONObject out = new JSONObject();
        try {
            if (a == null) { out.put("error", "sem contexto"); return out.toString(); }
            if (cls == null || cls.trim().length() == 0) { out.put("error", "classe vazia"); return out.toString(); }
            String en = entry == null ? "" : entry.trim();
            if (en.length() == 0 || !en.startsWith("classes") || !en.endsWith(".dex")) en = "classes.dex";
            File wk = ApkWork.workFile(a, pkg);
            byte[] dex = ApkWork.readEntryBytes(wk, en, 96 * 1024 * 1024);
            if (dex == null) { out.put("error", "abra o APK primeiro / dex ausente"); return out.toString(); }
            List<MethodRef> all = new ArrayList<MethodRef>();
            scanDexEx(dex, all, cls.trim());
            JSONArray arr = new JSONArray();
            java.util.LinkedHashSet<String> done = new java.util.LinkedHashSet<String>();
            for (MethodRef m : all) {
                if (!m.cls.equals(cls.trim())) continue;
                if (!done.add(m.name + "|" + m.ret)) continue;
                JSONObject o = new JSONObject();
                o.put("name", m.name);
                o.put("ret", m.ret);
                arr.put(o);
            }
            out.put("ok", true);
            out.put("pkg", pkg);
            out.put("entry", en);
            out.put("cls", cls.trim());
            out.put("methods", arr);
            return out.toString();
        } catch (Throwable t) {
            try { out.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return out.toString();
        }
    }

    private static final String[][] LOCK_PATS = {
            {"ispremium", "true"}, {"isvip", "true"}, {"ispro", "true"}, {"issubscribed", "true"},
            {"islicensed", "true"}, {"haspurchased", "true"}, {"ispurchased", "true"}, {"isunlocked", "true"},
            {"checklicense", "true"}, {"getpurchasestate", "true"}, {"ispremiumuser", "true"},
            {"istrialexpired", "false"}, {"istrial", "false"}, {"trialexpired", "false"},
            {"issignaturevalid", "true"}, {"verifysignature", "true"},
            {"licensevalid", "true"}, {"licenseisvalid", "true"}, {"unlocked", "true"}
    };
    private static final String[][] ROOT_PATS = {
            {"isrooted", "false"}, {"checkroot", "false"}, {"rootdetect", "false"}, {"isroot", "false"},
            {"istampered", "false"}, {"checksignature", "false"}, {"isdebugged", "false"},
            {"isdebuggerconnected", "false"}, {"isemulator", "false"}, {"ishooked", "false"},
            {"isxposeddetected", "false"}, {"isfrida", "false"}
    };

    private static final String[][] GROUPS = {
            {"premium", "Premium", "libera premium, licença e teste expirado"},
            {"ads", "Sem anúncios", "bloqueia os anúncios"},
            {"root", "Sem root", "esconde root e caminhos do sistema"},
            {"integrity", "Assinatura válida", "passa pela checagem de assinatura e integridade"},
            {"debug", "Sem debugger", "esconde o debugger"},
            {"emulator", "Sem emulador", "esconde o emulador"},
            {"hook", "Sem hook", "esconde hooks (LSPosed, Frida, Xposed)"},
            {"bridge", "Ponte liberada", "libera a ponte web do app"},
            {"server", "Servidor", "libera a checagem de código no servidor"}
    };

    private static String labelFor(String g) {
        for (String[] e : GROUPS) if (e[0].equals(g)) return e[1];
        return g;
    }

    private static String descFor(String g) {
        for (String[] e : GROUPS) if (e[0].equals(g)) return e[2];
        return "";
    }

    private static String shortCls(String cls) {
        if (cls == null) return "";
        int i = cls.lastIndexOf('.');
        return i >= 0 ? cls.substring(i + 1) : cls;
    }

    private static String groupForLock(String method) {
        String low = method.toLowerCase(Locale.US);
        if ("unlocked".equals(low) || "unlock".equals(low) || "secret".equals(low)) return "bridge";
        if (low.contains("signature") || low.contains("verify") || low.contains("tamper")) return "integrity";
        return "premium";
    }

    private static String groupForBypass(String method) {
        String low = method.toLowerCase(Locale.US);
        if (low.contains("root")) return "root";
        if (low.contains("tamper") || low.contains("signature") || low.contains("verify")) return "integrity";
        if (low.contains("debug")) return "debug";
        if (low.contains("emulator")) return "emulator";
        if (low.contains("hook") || low.contains("xposed") || low.contains("frida") || low.contains("instrument")) return "hook";
        return "root";
    }

    private static boolean adLike(String name) {
        String low = name == null ? "" : name.toLowerCase(Locale.US);
        String[] exact = {"showinterstitialad", "showrewardedad", "loadbannerad", "showbannerad",
                "loadinterstitialad", "loadrewardedad", "loadnativead", "shownativead",
                "requestinterstitialad", "requestrewardedad", "showad", "loadad"};
        for (String e : exact) if (e.equals(low)) return true;
        return low.length() <= 32 && (low.startsWith("show") || low.startsWith("load") || low.startsWith("request"))
                && (low.endsWith("ad") || low.endsWith("ads"));
    }

    private static boolean hashLike(String name) {
        String low = name == null ? "" : name.toLowerCase(Locale.US);
        return "sha256".equals(low) || "sha1".equals(low) || "sha512".equals(low) || "md5".equals(low)
                || "hashcode".equals(low);
    }

    // filtro amigável: all/tudo, premium/lock, root/bypass/anti, ads/anúncio, server/servidor, ou nome do grupo
    private static boolean groupAllowed(String filter, String group) {
        if (filter == null) return true;
        String f = filter.trim().toLowerCase(Locale.US);
        if (f.length() == 0 || "all".equals(f) || "tudo".equals(f)) return true;
        if (f.equals(group)) return true;
        if (f.contains("lock") || f.contains("premium") || f.contains("unlock")) return "premium".equals(group);
        if (f.contains("root") || f.contains("bypass") || f.contains("anti")) {
            return "root".equals(group) || "integrity".equals(group) || "debug".equals(group)
                    || "emulator".equals(group) || "hook".equals(group);
        }
        if (f.contains("ads") || f.contains("anuncio") || f.contains("anúncio")) return "ads".equals(group);
        if (f.contains("server") || f.contains("servidor")) return "server".equals(group) || "bridge".equals(group);
        if (f.contains("bridge") || f.contains("ponte")) return "bridge".equals(group);
        return true;
    }

    private static String returnFor(String ret, boolean wantTrue) {
        if ("Z".equals(ret)) return wantTrue ? "true" : "false";
        if ("V".equals(ret)) return null;
        if ("I".equals(ret) || "S".equals(ret) || "B".equals(ret) || "J".equals(ret)) return wantTrue ? "1" : "0";
        if ("Ljava/lang/String;".equals(ret)) return wantTrue ? "LICENSE_OK" : "ok";
        return null;
    }

    // token-aware match: "ispro" hits isPro/isPremium-ish, never isProjectAware; skips synthetic bridge names
    private static boolean patHit(String orig, String low, String p) {
        if (orig.length() == 0 || orig.charAt(0) == '-' || orig.contains("$$Nest")) return false;
        if (low.startsWith("pref")) return false; // chaves de shared_prefs vão pelas units pref
        int i = low.indexOf(p);
        if (i < 0) return false;
        if (i > 0) {
            char prev = orig.charAt(i);
            if (Character.isLetter(prev) && !Character.isUpperCase(prev)) return false;
        }
        int end = i + p.length();
        if (end >= low.length()) return true;
        if (Character.isUpperCase(orig.charAt(end))) return true;
        String rest = low.substring(end);
        return rest.startsWith("ed") || rest.equals("user") || rest.equals("unlocked") || rest.equals("feature")
                || rest.equals("version") || rest.equals("mode") || rest.equals("active") || rest.equals("enabled")
                || rest.equals("state") || rest.equals("status") || rest.equals("flag") || rest.equals("check")
                || rest.equals("app") || rest.equals("dialog") || rest.equals("license") || rest.equals("licence");
    }

    private static String shq(String s) {
        return "'" + (s == null ? "" : s.replace("'", "'\\''")) + "'";
    }

    private static String retFromValue(String v) {
        if ("true".equals(v) || "false".equals(v)) return "Z";
        if ("1".equals(v) || "0".equals(v)) return "I";
        if ("granted".equals(v) || "denied".equals(v)) return "Ljava/lang/String;";
        return "?";
    }

    // lê os shared_prefs já existentes do app (via root) e mapeia chave -> {arquivo, tag xml, valor atual}
    private static Map<String, String[]> discoverPrefXml(String pkg) {
        Map<String, String[]> map = new HashMap<String, String[]>();
        try {
            String cmd = "P=/data/user/0/" + pkg + "/shared_prefs; [ -d \"$P\" ] || exit 0; "
                    + "for f in \"$P\"/*.xml; do [ -f \"$f\" ] || continue; "
                    + "echo \"==FILE $(basename \"$f\" .xml)\"; head -c 65536 \"$f\" 2>/dev/null; echo; done";
            Payload.Result r = Payload.sh(cmd, 20);
            if (r == null || r.out == null || r.out.length() == 0) return map;
            Pattern p = Pattern.compile("<([a-zA-Z]+) name=\"([^\"]+)\"(?:\\s+value=\"([^\"]*)\")?\\s*(?:/>|>([^<]*)<)");
            String cur = null;
            String[] lines = r.out.split("\n");
            for (int i = 0; i < lines.length && map.size() < 400; i++) {
                String ln = lines[i];
                if (ln.startsWith("==FILE ")) {
                    cur = ln.substring(7).trim();
                    continue;
                }
                if (cur == null || cur.length() == 0) continue;
                Matcher m = p.matcher(ln);
                while (m.find() && map.size() < 400) {
                    String tag = m.group(1);
                    String key = xmlDecode(m.group(2));
                    String val = m.group(3) != null ? xmlDecode(m.group(3)) : (m.group(4) != null ? xmlDecode(m.group(4)) : "");
                    if (key.length() == 0 || key.length() > 120) continue;
                    if (!map.containsKey(key)) map.put(key, new String[]{cur, tag, val});
                }
            }
        } catch (Throwable ignored) {}
        return map;
    }

    private static String xmlDecode(String s) {
        if (s == null) return "";
        return s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
                .replace("&apos;", "'").replace("&amp;", "&");
    }

    // escolhe tipo/valor para a chave de flag: bool true (ou false em trial expirado/used), int 1, string premium/granted
    private static JSONObject prefSpec(String key, String tag, String existing) {
        JSONObject spec = new JSONObject();
        try {
            String low = key.toLowerCase(Locale.US);
            String kind = null, value = null;
            if (tag != null) {
                if ("boolean".equals(tag)) kind = "bool";
                else if ("int".equals(tag)) kind = "int";
                else if ("long".equals(tag)) kind = "long";
                else if ("float".equals(tag)) kind = "float";
                else if ("string".equals(tag)) kind = "string";
                else if ("set".equals(tag)) kind = "string";
            }
            if ("string".equals(kind)) {
                String ex = existing == null ? "" : existing.trim().toLowerCase(Locale.US);
                if (ex.equals("true") || ex.equals("false")) { kind = "bool"; value = "true"; }
                else if (ex.matches("-?\\d+")) { kind = "int"; value = "1"; }
                else if (low.contains("licen") || low.contains("licence")) value = "granted";
                else value = "premium";
            } else if (kind == null) {
                if (low.contains("trial") && (low.contains("expir") || low.contains("used") || low.contains("over"))) {
                    kind = "bool"; value = "false";
                } else if (low.startsWith("is") || low.startsWith("has") || low.contains("enabled") || low.contains("unlocked")
                        || low.contains("premium") || low.contains("vip") || low.contains("subscribed")
                        || low.contains("licensed") || low.contains("purchased") || low.contains("paid")
                        || low.contains("removed") || low.contains("noads") || low.contains("ad_free")) {
                    kind = "bool"; value = "true";
                } else if (low.contains("licen") || low.contains("licence")) {
                    kind = "string"; value = "granted";
                } else if (low.contains("state") || low.contains("status") || low.contains("plan") || low.contains("tier")) {
                    kind = "string"; value = "premium";
                } else {
                    kind = "bool"; value = "true";
                }
            }
            if (value == null) {
                if ("bool".equals(kind)) value = "true";
                else if ("int".equals(kind) || "long".equals(kind)) value = "1";
                else if ("float".equals(kind)) value = "1";
                else value = "premium";
            }
            spec.put("kind", kind);
            spec.put("value", value);
        } catch (Throwable ignored) {}
        return spec;
    }

    // gera units pref automáticas: usa o arquivo resolvido no XML existente ou name="*" (hook getSharedPreferences)
    private static void buildPrefUnits(JSONArray flagsArr, String pkg, JSONArray prefOut, JSONArray prefUnits) throws Throwable {
        if (flagsArr == null) return;
        Map<String, String[]> xml = discoverPrefXml(pkg);
        Set<String> seenKeys = new LinkedHashSet<String>();
        for (int i = 0; i < flagsArr.length() && prefOut.length() < 24; i++) {
            String key = flagsArr.optString(i, "").trim();
            if (key.length() < 3 || key.length() > 64) continue;
            if (!key.matches("[A-Za-z0-9_.-]+")) continue;
            if (!seenKeys.add(key)) continue;
            String[] hit = xml.get(key);
            if (hit == null && !key.matches("[a-z0-9_.-]+")) continue; // sem XML: só chaves minúsculas (descarta isPremium/MAIÚSCULA)
            String name = "*", conf = "auto";
            String tag = null, existing = "";
            if (hit != null) {
                name = hit[0];
                tag = hit[1];
                existing = hit[2];
                conf = "xml";
            }
            JSONObject spec = prefSpec(key, tag, existing);
            JSONObject po = new JSONObject();
            po.put("key", key);
            po.put("name", name);
            po.put("kind", spec.optString("kind", "bool"));
            po.put("value", spec.optString("value", "true"));
            po.put("conf", conf);
            if (hit != null) {
                po.put("file", hit[0]);
                po.put("xmlTag", hit[1]);
                po.put("current", hit[2] == null ? "" : hit[2]);
            }
            prefOut.put(po);
            try {
                JSONObject u = new JSONObject();
                u.put("type", "pref");
                u.put("name", name);
                u.put("key", key);
                u.put("kind", spec.optString("kind", "bool"));
                u.put("value", spec.optString("value", "true"));
                prefUnits.put(u);
            } catch (Throwable ignored) {}
        }
    }

    // scanner Rust (processo separado, sem heap do app): devolve unlock/bypass/ads/hashes/flags/codes prontos
    static JSONObject rustTargets(File wk) {
        try {
            Payload.Result r = Payload.sh("T=/data/adb/anon_phone/tools/anon-scan; [ -x \"$T\" ] || exit 127; \"$T\" "
                    + shq(wk.getAbsolutePath()) + " --plugins unlock,bypass,codes,defense 2>/dev/null", 60);
            if (r == null || r.code != 0 || r.out == null) return null;
            String txt = r.out.trim();
            int b = txt.indexOf('{'), e = txt.lastIndexOf('}');
            if (b < 0 || e <= b) return null;
            JSONObject o = new JSONObject(txt.substring(b, e + 1));
            return o.optBoolean("ok", false) ? o : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static JSONObject hookUnit(String cls, String method, String before) throws Throwable {
        JSONObject u = new JSONObject();
        u.put("type", "hook");
        u.put("class", cls);
        u.put("method", method);
        u.put("params", "*");
        u.put("before", before);
        u.put("after", "");
        u.put("log", false);
        return u;
    }

    // action: return:<valor> normal, block (anúncios), anon (hash do servidor), empty (string vazia)
    private static void addCandidate(Map<String, JSONArray> gu, JSONArray cands, String group,
                                     String cls, String method, String ret, String value, String src) throws Throwable {
        String before;
        if ("ads".equals(group)) before = "block";
        else if ("server".equals(group)) before = "return:anon";
        else if ("empty".equals(value)) before = "return:empty";
        else before = "return:" + value;
        gu.get(group).put(hookUnit(cls, method, before));
        JSONObject c = new JSONObject();
        c.put("group", group);
        c.put("label", labelFor(group));
        c.put("detail", shortCls(cls) + "." + method);
        c.put("class", cls);
        c.put("method", method);
        c.put("ret", ret);
        c.put("value", "empty".equals(value) ? "\"\"" : value);
        c.put("kind", group);
        c.put("src", src);
        cands.put(c);
    }

    static String plan(Activity a, String pkg) {
        return plan(a, pkg, null);
    }

    // kinds: null/"all" = tudo; "premium"/"lock", "root"/"bypass"/"anti", "ads", "server"/"servidor", ou grupo
    static String plan(Activity a, String pkg, String kindFilter) {
        JSONObject out = new JSONObject();
        try {
            if (!ApkWork.validPkg(pkg)) { out.put("error", "pacote inválido"); return out.toString(); }
            File wk = ApkWork.workFile(a, pkg);
            if (!wk.isFile()) { out.put("error", "abra o APK primeiro (a análise precisa do arquivo local)"); return out.toString(); }
            JSONObject rr = rustTargets(wk);
            boolean rustOk = rr != null && rr.optBoolean("ok", false);
            List<MethodRef> methods = new ArrayList<MethodRef>();
            if (!rustOk) {
                ZipFile z = new ZipFile(wk);
                Enumeration<? extends ZipEntry> en = z.entries();
                while (en.hasMoreElements() && methods.size() < 6000) {
                    ZipEntry e = en.nextElement();
                    String n = e.getName();
                    if (n.equals("classes.dex") || (n.startsWith("classes") && n.endsWith(".dex"))) {
                        scanDex(readEntry(z, e), methods);
                    }
                }
                z.close();
            }

            JSONObject audit = null;
            try { audit = new JSONObject(ApkAudit.analyze(a, pkg)); } catch (Throwable ignored) {}
            Set<String> cats = new LinkedHashSet<String>();
            if (audit != null) {
                JSONObject sig = audit.optJSONObject("signals");
                if (sig != null) {
                    java.util.Iterator<String> it = sig.keys();
                    while (it.hasNext()) cats.add(it.next());
                }
            }
            Map<String, JSONArray> gu = new LinkedHashMap<String, JSONArray>();
            for (String[] g : GROUPS) gu.put(g[0], new JSONArray());
            JSONArray cands = new JSONArray();
            JSONArray prefOut = new JSONArray();
            JSONArray prefUnits = new JSONArray();
            Set<String> seen = new LinkedHashSet<String>();
            int hits = 0;
            JSONArray codes = rr == null ? null : rr.optJSONArray("codes");
            boolean hasCodes = codes != null && codes.length() > 0;

            if (rustOk) {
                JSONArray ua = rr.optJSONArray("unlock"), ba = rr.optJSONArray("bypass");
                for (int pass = 0; pass < 2; pass++) {
                    JSONArray arr = pass == 0 ? ua : ba;
                    if (arr == null) continue;
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject t = arr.optJSONObject(i);
                        if (t == null) continue;
                        String cls = t.optString("class", ""), name = t.optString("method", "");
                        String val = t.optString("value", ""), rk = t.optString("kind", "");
                        if (cls.length() == 0 || name.length() == 0 || val.length() == 0) continue;
                        String group = "bypass".equals(rk) ? groupForBypass(name) : groupForLock(name);
                        if (!groupAllowed(kindFilter, group)) continue;
                        if (!seen.add(cls + "#" + name)) continue;
                        String ret = t.optString("ret", retFromValue(val));
                        addCandidate(gu, cands, group, cls, name, ret, val, "rust");
                        hits++;
                    }
                }
                JSONArray ads = rr.optJSONArray("ads");
                if (ads != null) {
                    for (int i = 0; i < ads.length(); i++) {
                        JSONObject t = ads.optJSONObject(i);
                        if (t == null) continue;
                        String cls = t.optString("class", ""), name = t.optString("method", "");
                        if (!groupAllowed(kindFilter, "ads")) break;
                        if (!seen.add(cls + "#" + name)) continue;
                        addCandidate(gu, cands, "ads", cls, name, t.optString("ret", "V"), "block", "rust");
                        hits++;
                    }
                }
                JSONArray hashes = rr.optJSONArray("hashes");
                if (hasCodes && hashes != null) {
                    for (int i = 0; i < hashes.length(); i++) {
                        JSONObject t = hashes.optJSONObject(i);
                        if (t == null) continue;
                        String cls = t.optString("class", ""), name = t.optString("method", "");
                        if (!groupAllowed(kindFilter, "server")) break;
                        if (!seen.add(cls + "#" + name)) continue;
                        addCandidate(gu, cands, "server", cls, name, t.optString("ret", "Ljava/lang/String;"), "anon", "rust");
                        hits++;
                    }
                }
            } else {
                for (MethodRef m : methods) {
                    String ln = m.name.toLowerCase(Locale.US);
                    String group = null, val = null;
                    for (String[] p : LOCK_PATS) {
                        if (patHit(m.name, ln, p[0])) {
                            String w = returnFor(m.ret, "true".equals(p[1]));
                            if (w != null) { group = groupForLock(m.name); val = w; break; }
                        }
                    }
                    if (group == null) {
                        for (String[] p : ROOT_PATS) {
                            if (patHit(m.name, ln, p[0])) {
                                String w = returnFor(m.ret, !"false".equals(p[1]));
                                if (w != null) { group = groupForBypass(m.name); val = w; break; }
                            }
                        }
                    }
                    if (group == null && adLike(m.name)) { group = "ads"; val = "block"; }
                    if (group == null && "suid".equals(ln) && "Ljava/lang/String;".equals(m.ret)) { group = "root"; val = "empty"; }
                    if (group == null && hashLike(m.name) && "Ljava/lang/String;".equals(m.ret) && hasCodes) { group = "server"; val = "anon"; }
                    if (group == null || val == null) continue;
                    if (!groupAllowed(kindFilter, group)) continue;
                    if (!seen.add(m.cls + "#" + m.name)) continue;
                    addCandidate(gu, cands, group, m.cls, m.name, m.ret, val, "java");
                    hits++;
                }
            }

            // units pref automáticas a partir das flags de premium/licença (só quando Premium entra)
            if (groupAllowed(kindFilter, "premium")) {
                JSONArray flagsArr = rr == null ? null : rr.optJSONArray("flags");
                if (flagsArr == null || flagsArr.length() == 0) {
                    flagsArr = audit == null ? null : audit.optJSONArray("prefFlags");
                }
                buildPrefUnits(flagsArr, pkg, prefOut, prefUnits);
                for (int i = 0; i < prefUnits.length(); i++) {
                    JSONObject u = prefUnits.optJSONObject(i);
                    if (u != null) gu.get("premium").put(u);
                }
            }

            JSONArray modsArr = new JSONArray();
            int modCount = 0;
            for (String[] g : GROUPS) {
                String gid = g[0];
                JSONArray u = gu.get(gid);
                if (u == null || u.length() == 0) continue;
                if (!groupAllowed(kindFilter, gid)) continue;
                JSONObject m = new JSONObject();
                m.put("name", g[1]);
                m.put("desc", g[2]);
                m.put("pkg", pkg);
                m.put("enabled", true);
                m.put("src", "flex");
                m.put("units", u);
                modsArr.put(m);
                modCount++;
            }

            out.put("ok", true);
            out.put("pkg", pkg);
            out.put("hits", hits);
            out.put("prefCount", prefOut.length());
            out.put("prefUnits", prefOut);
            out.put("candidates", cands);
            out.put("mods", modsArr);
            out.put("modCount", modCount);
            out.put("signals", new JSONArray(cats));
            if (rustOk) {
                out.put("codes", codes == null ? new JSONArray() : codes);
                out.put("prefFlags", rr.optJSONArray("flags") == null ? new JSONArray() : rr.optJSONArray("flags"));
                out.put("hints", rr.optJSONArray("hints") == null ? new JSONArray() : rr.optJSONArray("hints"));
                out.put("engine", "rust");
            } else {
                out.put("engine", "java");
            }
            if (audit != null) {
                out.put("brute", audit.optJSONArray("brute") == null ? new JSONArray() : audit.optJSONArray("brute"));
                out.put("score", audit.optInt("score", 0));
            }
            return out.toString();
        } catch (Throwable t) {
            try { out.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return out.toString();
        }
    }

    // recompute plan and persist each simple-named function as a mod in the library (compiles flex-mods.json)
    static String apply(Activity a, String pkg) {
        return apply(a, pkg, null);
    }

    static String apply(Activity a, String pkg, String kinds) {
        JSONObject out = new JSONObject();
        try {
            if (riskyTarget(a, pkg)) {
                out.put("error", "alvo protegido (app de sistema/root): mods automáticos desligados para evitar bootloop");
                out.put("protected", true);
                return out.toString();
            }
            JSONObject p = new JSONObject(plan(a, pkg, kinds));
            if (!p.optBoolean("ok")) { out.put("error", p.optString("error", "plano falhou")); return out.toString(); }
            JSONArray mods = p.optJSONArray("mods");
            if (mods == null || mods.length() == 0) {
                out.put("error", "agente não encontrou funções neste app");
                return out.toString();
            }
            Map<String, String> ids = new HashMap<String, String>();
            try {
                JSONObject lib = Mods.readLib(a);
                JSONArray ps = lib.optJSONArray("patches");
                if (ps != null) {
                    for (int i = 0; i < ps.length(); i++) {
                        JSONObject q = ps.optJSONObject(i);
                        if (q == null || !pkg.equals(q.optString("pkg", ""))) continue;
                        ids.put(q.optString("name", ""), q.optString("id", ""));
                    }
                }
            } catch (Throwable ignored) {}
            JSONArray saved = new JSONArray();
            boolean allOk = true;
            int total = 0;
            String firstErr = "";
            for (int i = 0; i < mods.length(); i++) {
                JSONObject m = mods.optJSONObject(i);
                if (m == null) continue;
                String name = m.optString("name", "");
                String id = ids.get(name);
                if (id != null && id.length() > 0) m.put("id", id);
                String res = Mods.save(a, m.toString());
                JSONObject sj = new JSONObject(res);
                if (sj.optBoolean("ok", false)) {
                    JSONObject e = new JSONObject();
                    e.put("id", sj.optString("savedId", id));
                    e.put("name", name);
                    e.put("pkg", pkg);
                    JSONArray mu = m.optJSONArray("units");
                    e.put("units", mu == null ? 0 : mu.length());
                    saved.put(e);
                    total += mu == null ? 0 : mu.length();
                } else {
                    allOk = false;
                    if (firstErr.length() == 0) firstErr = sj.optString("error", "falha ao salvar " + name);
                }
            }
            out.put("ok", allOk && saved.length() > 0);
            out.put("saved", saved);
            out.put("savedCount", saved.length());
            out.put("units", total);
            out.put("mods", mods);
            out.put("prefCount", p.optInt("prefCount", 0));
            out.put("prefUnits", p.optJSONArray("prefUnits"));
            if (firstErr.length() > 0) out.put("error", firstErr);
            JSONObject legacy = mods.optJSONObject(0);
            if (legacy != null) {
                JSONArray lu = legacy.optJSONArray("units");
                out.put("mod", legacy);
                out.put("units", total);
            }
            return out.toString();
        } catch (Throwable t) {
            try { out.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return out.toString();
        }
    }
}
