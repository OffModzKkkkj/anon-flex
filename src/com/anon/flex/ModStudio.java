// [MAHI68] ModStudio — KernelSU module studio: create, validate, test, install and manage
// per-app modules (perms, appops, battery whitelist, hosts, sysctl, props, system apk overlay).
package com.anon.flex;

import android.app.Activity;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.PermissionInfo;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeSet;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

final class ModStudio {
    private ModStudio() {}

    static final String STUDIO = "/data/adb/anon_phone/studio";
    static final String MODS = "/data/adb/modules";
    static final String UPD = "/data/adb/modules_update";
    static final String DL = "/sdcard/Download/anon-ksu-studio";

    // ---- small helpers ------------------------------------------------------

    private static String shq(String s) {
        return "'" + (s == null ? "" : s.replace("'", "'\\''")) + "'";
    }

    private static String trim(String s, int max) {
        if (s == null) return "";
        s = s.replace('\n', ' ').replace('\r', ' ').trim();
        return s.length() > max ? s.substring(0, max) : s;
    }

    private static boolean validPkg(String p) {
        return p != null && p.length() > 0 && p.length() <= 160
                && p.matches("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+");
    }

    private static boolean validId(String s) {
        return s != null && s.matches("[a-z][a-z0-9_]{2,40}");
    }

    private static String slug(String s) {
        String t = s == null ? "" : s.toLowerCase();
        t = t.replaceAll("[^a-z0-9]+", "_").replaceAll("^_+|_+$", "");
        if (t.length() > 26) t = t.substring(0, 26);
        return t;
    }

    private static String autoId(String pkg) {
        String s = slug(pkg);
        if (s.length() == 0) s = "app";
        String id = "anon_app_" + s;
        if (id.length() > 40) id = id.substring(0, 40);
        return id;
    }

    private static String b64(String s) {
        try {
            return Base64.encodeToString(s.getBytes("UTF-8"), Base64.NO_WRAP);
        } catch (Throwable t) {
            return "";
        }
    }

    private static Payload.Result root(Activity a, String cmd, int timeout) {
        if (a != null) {
            try { RootLink.init(a.getApplicationContext()); RootLink.tryStart(); } catch (Throwable ignored) {}
        }
        return Payload.sh(cmd, timeout);
    }

    private static String outOf(Payload.Result r) {
        if (r == null) return "";
        String o = r.out == null ? "" : r.out;
        if (r.err != null && r.err.length() > 0) {
            if (o.length() > 0 && !o.endsWith("\n")) o += "\n";
            o += r.err;
        }
        return o;
    }

    private static JSONObject fail(String msg) {
        JSONObject o = new JSONObject();
        try {
            o.put("ok", false);
            o.put("error", msg == null ? "falha" : msg);
        } catch (Throwable ignored) {}
        return o;
    }

    private static void put(JSONObject o, String k, Object v) {
        try { o.put(k, v); } catch (Throwable ignored) {}
    }

    private static void putArr(JSONObject o, String k, JSONArray a) {
        try { o.put(k, a); } catch (Throwable ignored) {}
    }

    private static JSONArray strArray(Iterable<String> it) {
        JSONArray a = new JSONArray();
        if (it != null) for (String s : it) a.put(s == null ? "" : s);
        return a;
    }

    private static JSONArray lines(String text) {
        JSONArray a = new JSONArray();
        if (text == null) return a;
        String[] ps = text.split("\n");
        for (String p : ps) a.put(p);
        return a;
    }

    private static byte[] bytes(String s) {
        try { return s.getBytes("UTF-8"); } catch (Throwable t) { return new byte[0]; }
    }

    private static byte[] readFile(File f, long cap) throws Exception {
        FileInputStream in = new FileInputStream(f);
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[65536];
            int n;
            long tot = 0;
            while ((n = in.read(buf)) > 0) {
                tot += n;
                if (tot > cap) throw new Exception("arquivo grande demais");
                bos.write(buf, 0, n);
            }
            return bos.toByteArray();
        } finally {
            try { in.close(); } catch (Throwable ignored) {}
        }
    }

    // ---- per-app permission introspection -----------------------------------

    static String permList(Activity a, String pkg) {
        JSONObject out = new JSONObject();
        try {
            if (a == null) return fail("sem activity").toString();
            pkg = pkg == null ? "" : pkg.trim();
            if (!validPkg(pkg)) return fail("pacote inválido").toString();
            PackageManager pm = a.getPackageManager();
            PackageInfo pi = pm.getPackageInfo(pkg, PackageManager.GET_PERMISSIONS);
            ApplicationInfo ai = pi.applicationInfo;
            String label = pkg;
            try { label = String.valueOf(ai.loadLabel(pm)); } catch (Throwable t) {}
            String src = ai == null || ai.sourceDir == null ? "" : ai.sourceDir;
            boolean sys = ai != null && (ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0
                    && (ai.flags & ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0;
            String rel = "";
            if (src.startsWith("/system/")) rel = src.substring(1);
            else if (src.startsWith("/product/")) rel = src.substring(1);
            else if (src.startsWith("/vendor/")) rel = src.substring(1);
            else if (src.startsWith("/system_ext/")) rel = src.substring(1);
            else if (src.startsWith("/odm/")) rel = src.substring(1);

            JSONArray perms = new JSONArray();
            String[] req = pi.requestedPermissions;
            if (req != null) {
                TreeSet<String> seen = new TreeSet<String>();
                for (String p : req) {
                    if (p == null || p.length() == 0 || !seen.add(p)) continue;
                    boolean dangerous = false;
                    String plabel = p;
                    try {
                        PermissionInfo pinfo = pm.getPermissionInfo(p, 0);
                        int base = pinfo.protectionLevel & PermissionInfo.PROTECTION_MASK_BASE;
                        dangerous = base == PermissionInfo.PROTECTION_DANGEROUS;
                        try {
                            CharSequence cs = pinfo.loadLabel(pm);
                            if (cs != null && cs.length() > 0) plabel = String.valueOf(cs);
                        } catch (Throwable ignored) {}
                    } catch (Throwable ignored) {}
                    if (!dangerous) continue;
                    boolean granted = pm.checkPermission(p, pkg) == PackageManager.PERMISSION_GRANTED;
                    JSONObject po = new JSONObject();
                    po.put("name", p);
                    po.put("short", p.lastIndexOf('.') >= 0 ? p.substring(p.lastIndexOf('.') + 1) : p);
                    po.put("label", plabel);
                    po.put("granted", granted);
                    perms.put(po);
                }
            }
            boolean workApk = false;
            try { workApk = ApkWork.workFile(a, pkg).isFile(); } catch (Throwable ignored) {}

            put(out, "ok", true);
            put(out, "pkg", pkg);
            put(out, "label", label);
            put(out, "version", pi.versionName == null ? "" : pi.versionName);
            put(out, "system", sys);
            put(out, "apk", src);
            put(out, "overlayPossible", sys && rel.length() > 0);
            put(out, "overlayRel", rel);
            put(out, "workApk", workApk);
            putArr(out, "perms", perms);
            return out.toString();
        } catch (Throwable t) {
            return fail(String.valueOf(t)).toString();
        }
    }

    // ---- validation of recipe fields ---------------------------------------

    private static final String[] OP_MODES = {"allow", "deny", "ignore", "default", "foreground"};

    private static boolean validOpMode(String m) {
        for (String x : OP_MODES) if (x.equals(m)) return true;
        return false;
    }

    private static boolean validDomain(String d) {
        if (d == null) return false;
        d = d.trim().toLowerCase();
        if (d.length() < 4 || d.length() > 253) return false;
        if (d.indexOf('.') < 0) return false;
        if (!d.matches("[a-z0-9]([a-z0-9.-]*[a-z0-9])?")) return false;
        return !d.contains("..");
    }

    private static JSONObject errJson(String id, JSONArray errors, JSONArray warnings, JSONArray units) {
        JSONObject o = new JSONObject();
        try {
            o.put("ok", false);
            o.put("id", id == null ? "" : id);
            o.put("errors", errors == null ? new JSONArray() : errors);
            o.put("warnings", warnings == null ? new JSONArray() : warnings);
            o.put("units", units == null ? new JSONArray() : units);
        } catch (Throwable ignored) {}
        return o;
    }

    // ---- build module -------------------------------------------------------

    static String build(Activity a, String specJson) {
        try {
            if (a == null) return fail("sem activity").toString();
            JSONObject spec = new JSONObject(specJson == null || specJson.trim().length() == 0 ? "{}" : specJson);
            String pkg = spec.optString("pkg", "").trim();
            String label = trim(spec.optString("label", pkg), 60);
            String rawId = spec.optString("id", "").trim().toLowerCase();
            String id = rawId.length() == 0 ? autoId(pkg) : rawId;
            String name = trim(spec.optString("name", ""), 40);
            if (name.length() == 0) name = trim(label + " · anon", 40);
            String preset = trim(spec.optString("preset", ""), 24);

            JSONArray errors = new JSONArray();
            JSONArray warnings = new JSONArray();
            JSONArray units = new JSONArray();

            if (!validPkg(pkg)) errors.put("pacote inválido: " + pkg);
            if (!validId(id)) errors.put("id inválido (a-z, 0-9, _, 3–40, começa com letra)");
            if ("anon_phone".equals(id)) errors.put("id anon_phone é reservado");
            if (name.length() < 2) errors.put("nome curto demais");

            // perms
            JSONArray perms = spec.optJSONArray("perms");
            TreeSet<String> permSet = new TreeSet<String>();
            if (perms != null) {
                for (int i = 0; i < perms.length(); i++) {
                    String p = perms.optString(i, "").trim();
                    if (p.length() == 0) continue;
                    if (p.length() > 140 || !p.matches("[A-Za-z0-9_.]+")) {
                        errors.put("permissão inválida: " + p);
                        continue;
                    }
                    if (!p.startsWith("android.permission.") && !p.contains(".")) {
                        errors.put("permissão suspeita: " + p);
                        continue;
                    }
                    if (permSet.add(p)) {
                        JSONObject u = new JSONObject();
                        u.put("type", "perm");
                        u.put("value", p);
                        units.put(u);
                    }
                }
            }

            // appops
            JSONArray appops = spec.optJSONArray("appops");
            TreeSet<String> opSet = new TreeSet<String>();
            if (appops != null) {
                for (int i = 0; i < appops.length(); i++) {
                    JSONObject ao = appops.optJSONObject(i);
                    if (ao == null) continue;
                    String op = ao.optString("op", "").trim().toUpperCase();
                    String mode = ao.optString("mode", "allow").trim().toLowerCase();
                    if (!op.matches("[A-Z][A-Z0-9_]{2,40}")) {
                        errors.put("appop inválido: " + op);
                        continue;
                    }
                    if (!validOpMode(mode)) {
                        errors.put("modo de appop inválido: " + mode);
                        continue;
                    }
                    if (opSet.add(op + "=" + mode)) {
                        JSONObject u = new JSONObject();
                        u.put("type", "appop");
                        u.put("op", op);
                        u.put("mode", mode);
                        units.put(u);
                    }
                }
            }

            // battery whitelist
            if (spec.optBoolean("battery", false)) {
                JSONObject u = new JSONObject();
                u.put("type", "battery");
                units.put(u);
            }

            // hosts
            JSONArray hostsIn = spec.optJSONArray("hosts");
            TreeSet<String> domainSet = new TreeSet<String>();
            if (hostsIn != null) {
                for (int i = 0; i < hostsIn.length(); i++) {
                    String d = hostsIn.optString(i, "").trim().toLowerCase();
                    if (d.length() == 0) continue;
                    if (!validDomain(d)) {
                        errors.put("domínio inválido: " + d);
                        continue;
                    }
                    if ("localhost".equals(d)) continue;
                    domainSet.add(d);
                }
            }
            if (domainSet.size() > 0) {
                if (domainSet.size() > 500) errors.put("hosts: mais de 500 domínios");
                JSONObject u = new JSONObject();
                u.put("type", "hosts");
                u.put("count", domainSet.size());
                units.put(u);
                warnings.put("hosts bloqueia o domínio no aparelho inteiro (não só no app alvo); requer reboot");
            }

            // sysctls
            JSONArray sysIn = spec.optJSONArray("sysctls");
            JSONArray sysList = new JSONArray();
            if (sysIn != null) {
                for (int i = 0; i < sysIn.length(); i++) {
                    JSONObject so = sysIn.optJSONObject(i);
                    if (so == null) continue;
                    String k = so.optString("key", "").trim();
                    String v = so.optString("value", "").trim();
                    if (!k.matches("[a-z][a-z0-9_.]{2,60}")) { errors.put("sysctl inválido: " + k); continue; }
                    if (!v.matches("[A-Za-z0-9_.:-]{1,40}")) { errors.put("valor de sysctl inválido: " + v); continue; }
                    JSONObject u = new JSONObject();
                    u.put("type", "sysctl");
                    u.put("key", k);
                    u.put("value", v);
                    units.put(u);
                    sysList.put(u);
                }
                if (sysList.length() > 0) warnings.put("sysctl pode não existir neste kernel — se existir, aplica no boot e no teste; falha é ignorada");
            }

            // props
            JSONArray propIn = spec.optJSONArray("props");
            Map<String, String> propMap = new LinkedHashMap<String, String>();
            if (propIn != null) {
                for (int i = 0; i < propIn.length(); i++) {
                    JSONObject po = propIn.optJSONObject(i);
                    if (po == null) continue;
                    String k = po.optString("key", "").trim();
                    String v = po.optString("value", "").trim();
                    if (!k.matches("[A-Za-z0-9_.-]{2,80}")) { errors.put("prop inválida: " + k); continue; }
                    if (v.length() > 200 || v.indexOf('\n') >= 0 || v.indexOf('\r') >= 0) { errors.put("valor de prop inválido: " + k); continue; }
                    propMap.put(k, v);
                    JSONObject u = new JSONObject();
                    u.put("type", "prop");
                    u.put("key", k);
                    u.put("value", v);
                    units.put(u);
                }
                if (propMap.size() > 0) warnings.put("system.prop requer reboot");
            }

            // apk overlay
            String overlayRel = "";
            boolean apkOverlay = spec.optBoolean("apkOverlay", false);
            File workApk = null;
            if (apkOverlay) {
                PackageManager pm = a.getPackageManager();
                ApplicationInfo ai;
                try { ai = pm.getApplicationInfo(pkg, 0); } catch (Throwable t) { ai = null; }
                String src = ai == null || ai.sourceDir == null ? "" : ai.sourceDir;
                boolean sys = ai != null && (ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0
                        && (ai.flags & ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0;
                String rel = "";
                if (src.startsWith("/system/")) rel = src.substring(1);
                else if (src.startsWith("/product/")) rel = src.substring(1);
                else if (src.startsWith("/vendor/")) rel = src.substring(1);
                else if (src.startsWith("/system_ext/")) rel = src.substring(1);
                else if (src.startsWith("/odm/")) rel = src.substring(1);
                if (sys && rel.length() > 0 && rel.matches("(system|product|vendor|system_ext|odm)/[A-Za-z0-9_./-]+\\.apk")) {
                    overlayRel = rel;
                } else {
                    errors.put("overlay: app não é de sistema (ou caminho fora de /system|/product|/vendor)");
                }
                workApk = ApkWork.workFile(a, pkg);
                if (!workApk.isFile()) {
                    errors.put("overlay: work.apk não encontrado — abra o apk na aba apk primeiro");
                } else {
                    if (workApk.length() > 220L * 1024L * 1024L) errors.put("overlay: apk grande demais");
                    warnings.put("overlay: exige assinatura compatível; atualizações do app podem conflitar — desative o módulo antes de atualizar");
                }
                if (overlayRel.length() > 0) {
                    JSONObject u = new JSONObject();
                    u.put("type", "apk");
                    u.put("rel", overlayRel);
                    units.put(u);
                }
            }

            if (units.length() == 0 && errors.length() == 0) errors.put("nenhuma unidade selecionada");
            if (errors.length() > 0) return errJson(id, errors, warnings, units).toString();

            // ---- generate module files ----
            Map<String, byte[]> files = new LinkedHashMap<String, byte[]>();
            String desc = trim((preset.length() > 0 ? preset + " · " : "") + units.length() + " unidade(s) · alvo " + pkg, 130);
            String prop = "id=" + id + "\n"
                    + "name=" + name + "\n"
                    + "version=v1.0\n"
                    + "versionCode=1\n"
                    + "author=ANON Flex Studio\n"
                    + "description=" + desc + "\n";
            files.put("module.prop", bytes(prop));
            files.put("anon_target", bytes(pkg + "\n"));

            StringBuilder apply = new StringBuilder();
            apply.append("#!/system/bin/sh\n");
            apply.append("# [MAHI68] ").append(id).append(" — aplica unidades (idempotente)\n");
            apply.append("PKG=").append(shq(pkg)).append("\n");
            apply.append("printf 'apply ").append(id).append("\\n'\n");
            boolean hasLive = false;

            for (int i = 0; i < units.length(); i++) {
                JSONObject u = units.optJSONObject(i);
                if (u == null) continue;
                String t = u.optString("type", "");
                if ("perm".equals(t)) {
                    String p = u.optString("value", "");
                    hasLive = true;
                    apply.append("pm grant \"$PKG\" ").append(shq(p))
                         .append(" >/dev/null 2>&1; echo \"perm ").append(p).append(" -> $?\"\n");
                } else if ("appop".equals(t)) {
                    String op = u.optString("op", "");
                    String mode = u.optString("mode", "allow");
                    hasLive = true;
                    apply.append("cmd appops set \"$PKG\" ").append(shq(op)).append(" ").append(mode)
                         .append(" >/dev/null 2>&1; echo \"appop ").append(op).append("=").append(mode).append(" -> $?\"\n");
                } else if ("battery".equals(t)) {
                    hasLive = true;
                    apply.append("cmd deviceidle whitelist +\"$PKG\" >/dev/null 2>&1; echo \"battery whitelist -> $?\"\n");
                } else if ("sysctl".equals(t)) {
                    String k = u.optString("key", "");
                    String v = u.optString("value", "");
                    String path = k.replace('.', '/');
                    hasLive = true;
                    apply.append("sysctl -w ").append(shq(k + "=" + v))
                         .append(" >/dev/null 2>&1 || echo ").append(shq(v)).append(" > ").append(shq("/proc/sys/" + path))
                         .append(" 2>/dev/null; echo \"sysctl ").append(k).append(" -> $?\"\n");
                }
            }

            if (hasLive) {
                apply.append("printf 'apply done\\n'\n");
                files.put("apply.sh", bytes(apply.toString()));
                String svc = "#!/system/bin/sh\n"
                        + "# [MAHI68] " + id + " — aplica unidades depois do boot, sem travar o boot\n"
                        + "MOD=${0%/*}\n"
                        + "[ -f \"$MOD/apply.sh\" ] || exit 0\n"
                        + "(\n"
                        + "  i=0\n"
                        + "  while [ \"$(getprop sys.boot_completed 2>/dev/null)\" != \"1\" ] && [ \"$i\" -lt 120 ]; do sleep 1; i=$((i+1)); done\n"
                        + "  sleep 4\n"
                        + "  sh \"$MOD/apply.sh\" >> \"$MOD/apply.log\" 2>&1\n"
                        + "  echo \"[$(date '+%Y-%m-%d %H:%M:%S' 2>/dev/null)] apply done\" >> \"$MOD/apply.log\"\n"
                        + ") >/dev/null 2>&1 < /dev/null &\n"
                        + "exit 0\n";
                files.put("service.sh", bytes(svc));
            }

            if (domainSet.size() > 0) {
                StringBuilder hs = new StringBuilder();
                hs.append("# [MAHI68] ").append(id).append(" — hosts systemless\n");
                hs.append("127.0.0.1 localhost\n");
                hs.append("::1 localhost\n");
                for (String d : domainSet) hs.append("127.0.0.1 ").append(d).append("\n");
                files.put("system/etc/hosts", bytes(hs.toString()));
            }

            if (propMap.size() > 0) {
                StringBuilder pp = new StringBuilder();
                pp.append("# [MAHI68] ").append(id).append(" — system.prop\n");
                for (Map.Entry<String, String> e : propMap.entrySet()) {
                    pp.append(e.getKey()).append("=").append(e.getValue() == null ? "" : e.getValue()).append("\n");
                }
                files.put("system.prop", bytes(pp.toString()));
            }

            if (apkOverlay && overlayRel.length() > 0 && workApk != null && workApk.isFile()) {
                files.put(overlayRel, readFile(workApk, 220L * 1024L * 1024L));
            }

            // zip into app cache
            File zd = new File(a.getCacheDir(), "modstudio");
            if (!zd.isDirectory()) zd.mkdirs();
            File zf = new File(zd, id + ".zip");
            File tmp = new File(zd, id + ".zip.tmp");
            ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(tmp));
            try {
                for (Map.Entry<String, byte[]> e : files.entrySet()) {
                    ZipEntry ze = new ZipEntry(e.getKey());
                    ze.setTime(1700000000000L);
                    zos.putNextEntry(ze);
                    zos.write(e.getValue());
                    zos.closeEntry();
                }
            } finally {
                try { zos.close(); } catch (Throwable ignored) {}
            }
            if (zf.exists()) zf.delete();
            if (!tmp.renameTo(zf)) {
                FileOutputStream fo = new FileOutputStream(zf);
                try { fo.write(readFile(tmp, 250L * 1024L * 1024L)); } finally { fo.close(); }
                tmp.delete();
            }

            // deploy zip to root + validation
            String cmd = "S=" + STUDIO + "; D=" + DL + "; Z=" + shq(zf.getAbsolutePath()) + "; ID=" + shq(id) + "; "
                    + "mkdir -p \"$S\" \"$D\" 2>/dev/null; "
                    + "cp -f \"$Z\" \"$S/$ID.zip\" || echo COPY_FAIL; chmod 644 \"$S/$ID.zip\" 2>/dev/null; "
                    + "cp -f \"$Z\" \"$D/$ID.zip\" 2>/dev/null; "
                    + "T=/data/local/tmp/msv.$$; rm -rf \"$T\"; mkdir -p \"$T\"; "
                    + "U=''; if command -v unzip >/dev/null 2>&1; then U=unzip; "
                    + "elif [ -x /data/adb/ksu/bin/busybox ] && /data/adb/ksu/bin/busybox unzip --help >/dev/null 2>&1; then U='/data/adb/ksu/bin/busybox unzip'; fi; "
                    + "if [ -z \"$U\" ]; then echo VALIDATE_SKIP; else "
                    + "  $U -q -o \"$S/$ID.zip\" -d \"$T\" >/dev/null 2>&1; "
                    + "  if [ -f \"$T/module.prop\" ]; then echo PROP_OK; else echo PROP_MISSING; fi; "
                    + "  if [ -f \"$T/anon_target\" ]; then echo TARGET_OK; else echo TARGET_MISSING; fi; "
                    + "  for f in \"$T\"/*.sh; do [ -f \"$f\" ] || continue; "
                    + "    if sh -n \"$f\" 2>/dev/null; then echo \"SYNTAX_OK:$(basename \"$f\")\"; else echo \"SYNTAX_FAIL:$(basename \"$f\")\"; fi; done; "
                    + "fi; "
                    + "rm -rf \"$T\"; echo DEPLOY_DONE";
            Payload.Result rr = root(a, cmd, 30);
            String so = outOf(rr);
            boolean syntaxChecked = so.indexOf("VALIDATE_SKIP") < 0;
            if (so.indexOf("COPY_FAIL") >= 0) errors.put("falha ao copiar o zip para " + STUDIO);
            if (so.indexOf("PROP_MISSING") >= 0) errors.put("module.prop ausente no zip");
            if (so.indexOf("TARGET_MISSING") >= 0) errors.put("anon_target ausente no zip");
            if (so.indexOf("SYNTAX_FAIL:") >= 0) errors.put("script com erro de sintaxe (sh -n)");
            if (!syntaxChecked) warnings.put("validação de sintaxe não rodou (sem unzip no shell)");

            boolean ok = errors.length() == 0;
            JSONObject validation = new JSONObject();
            validation.put("ok", ok);
            validation.put("syntaxChecked", syntaxChecked);
            validation.put("errors", errors);
            validation.put("warnings", warnings);

            JSONObject meta = new JSONObject();
            meta.put("id", id);
            meta.put("name", name);
            meta.put("pkg", pkg);
            meta.put("label", label);
            meta.put("preset", preset);
            meta.put("createdAt", System.currentTimeMillis());
            meta.put("units", units);
            meta.put("validation", validation);
            meta.put("size", zf.length());
            meta.put("zip", STUDIO + "/" + id + ".zip");
            meta.put("zipDl", DL + "/" + id + ".zip");
            writeStudioJson(a, id, meta);

            JSONObject out = new JSONObject();
            out.put("ok", ok);
            out.put("id", id);
            out.put("pkg", pkg);
            out.put("name", name);
            out.put("size", zf.length());
            out.put("zip", STUDIO + "/" + id + ".zip");
            out.put("zipDl", DL + "/" + id + ".zip");
            out.put("units", units);
            out.put("validation", validation);
            if (!ok) out.put("errors", errors);
            if (so.length() > 0) out.put("log", so.trim());
            return out.toString();
        } catch (Throwable t) {
            return fail(String.valueOf(t)).toString();
        }
    }

    private static boolean writeStudioJson(Activity a, String id, JSONObject meta) {
        try {
            String s = meta.toString();
            String cmd = "mkdir -p " + STUDIO + " 2>/dev/null; "
                    + "printf '%s' " + shq(b64(s)) + " | base64 -d > " + shq(STUDIO + "/." + id + ".tmp")
                    + " && mv " + shq(STUDIO + "/." + id + ".tmp") + " " + shq(STUDIO + "/" + id + ".json")
                    + " && chmod 644 " + shq(STUDIO + "/" + id + ".json") + " && echo OK";
            Payload.Result r = root(a, cmd, 15);
            return outOf(r).indexOf("OK") >= 0;
        } catch (Throwable t) {
            return false;
        }
    }

    // ---- live test (run apply.sh now) --------------------------------------

    static String test(Activity a, String id) {
        try {
            id = id == null ? "" : id.trim();
            if (!validId(id)) return fail("id inválido").toString();
            String cmd = "S=" + STUDIO + "; ID=" + shq(id) + "; Z=\"$S/$ID.zip\"; "
                    + "[ -f \"$Z\" ] || { echo NO_BUILD; exit 0; }; "
                    + "T=/data/local/tmp/mst.$$; rm -rf \"$T\"; mkdir -p \"$T\"; "
                    + "U=''; if command -v unzip >/dev/null 2>&1; then U=unzip; "
                    + "elif [ -x /data/adb/ksu/bin/busybox ] && /data/adb/ksu/bin/busybox unzip --help >/dev/null 2>&1; then U='/data/adb/ksu/bin/busybox unzip'; fi; "
                    + "if [ -n \"$U\" ]; then $U -q -o \"$Z\" -d \"$T\" >/dev/null 2>&1; fi; "
                    + "if [ -f \"$T/system/etc/hosts\" ] || [ -f \"$T/system.prop\" ] || [ -d \"$T/system\" ] || [ -d \"$T/product\" ]; then echo 'OVERLAY: hosts/props/apk valem no próximo boot'; fi; "
                    + "if [ -f \"$T/apply.sh\" ]; then echo '== apply agora =='; sh \"$T/apply.sh\" 2>&1; echo \"EXIT $?\"; else echo NO_LIVE; fi; "
                    + "rm -rf \"$T\"; echo TEST_DONE";
            Payload.Result r = root(a, cmd, 60);
            String so = outOf(r);
            int fails = 0;
            String[] ls = so.split("\n");
            for (String ln : ls) {
                int ar = ln.lastIndexOf("-> ");
                if (ar >= 0) {
                    String tail = ln.substring(ar + 3).trim();
                    if (tail.length() > 0 && tail.charAt(0) >= '1' && tail.charAt(0) <= '9') fails++;
                }
            }
            JSONObject out = new JSONObject();
            out.put("ok", so.indexOf("NO_BUILD") < 0 && fails == 0);
            out.put("id", id);
            out.put("fails", fails);
            out.put("live", so.indexOf("== apply agora ==") >= 0);
            out.put("overlay", so.indexOf("OVERLAY:") >= 0);
            out.put("out", so.trim());
            if (so.indexOf("NO_BUILD") >= 0) out.put("error", "build não encontrado no estúdio");
            else if (fails > 0) out.put("error", fails + " unidade(s) falharam no teste ao vivo");
            return out.toString();
        } catch (Throwable t) {
            return fail(String.valueOf(t)).toString();
        }
    }

    // ---- install into KernelSU (staged, takes effect next boot) -------------

    static String install(Activity a, String id) {
        try {
            id = id == null ? "" : id.trim();
            if (!validId(id)) return fail("id inválido").toString();
            String cmd = "S=" + STUDIO + "; ID=" + shq(id) + "; Z=\"$S/$ID.zip\"; "
                    + "[ -f \"$Z\" ] || { echo NO_BUILD; exit 0; }; "
                    + "U=''; if command -v unzip >/dev/null 2>&1; then U=unzip; "
                    + "elif [ -x /data/adb/ksu/bin/busybox ] && /data/adb/ksu/bin/busybox unzip --help >/dev/null 2>&1; then U='/data/adb/ksu/bin/busybox unzip'; fi; "
                    + "KS=/data/adb/ksu/bin/ksud; "
                    + "if [ -x \"$KS\" ]; then echo '== ksud module install =='; \"$KS\" module install \"$Z\" 2>&1 | tail -n 8; fi; "
                    + "if [ ! -f " + UPD + "/$ID/module.prop ] && [ ! -f " + MODS + "/$ID/module.prop ]; then "
                    + "  echo '== stage direto =='; D=" + UPD + "/$ID; rm -rf \"$D\"; mkdir -p \"$D\"; "
                    + "  if [ -n \"$U\" ]; then $U -q -o \"$Z\" -d \"$D\" >/dev/null 2>&1; fi; "
                    + "  find \"$D\" -type f 2>/dev/null | while read -r f; do case \"$f\" in *.sh) chmod 755 \"$f\" ;; *) chmod 644 \"$f\" ;; esac; done; "
                    + "  echo STAGE_FALLBACK; "
                    + "fi; "
                    + "[ -f " + UPD + "/$ID/module.prop ] && echo STAGED_OK; "
                    + "[ -f " + MODS + "/$ID/module.prop ] && echo INSTALLED_OK; "
                    + "echo INSTALL_DONE";
            Payload.Result r = root(a, cmd, 90);
            String so = outOf(r);
            boolean staged = so.indexOf("STAGED_OK") >= 0 || so.indexOf("STAGE_FALLBACK") >= 0;
            boolean installed = so.indexOf("INSTALLED_OK") >= 0;
            JSONObject out = new JSONObject();
            out.put("ok", so.indexOf("NO_BUILD") < 0 && (staged || installed));
            out.put("id", id);
            out.put("staged", staged);
            out.put("installed", installed);
            out.put("out", so.trim());
            out.put("note", "KernelSU carrega o módulo no próximo boot; desative/remova pelo próprio estúdio antes do reboot");
            if (!out.optBoolean("ok", false)) {
                out.put("error", so.indexOf("NO_BUILD") >= 0 ? "build não encontrado" : "instalação falhou");
            }
            return out.toString();
        } catch (Throwable t) {
            return fail(String.valueOf(t)).toString();
        }
    }

    // ---- module actions -----------------------------------------------------

    static String action(Activity a, String id, String act) {
        try {
            id = id == null ? "" : id.trim();
            act = act == null ? "" : act.trim();
            if (!validId(id)) return fail("id inválido").toString();
            String c;
            if ("enable".equals(act)) {
                c = "D=" + MODS + "/" + id + "; [ -d \"$D\" ] || { echo NOT_INSTALLED; exit 0; }; rm -f \"$D/disable\" \"$D/remove\"; echo ENABLED";
            } else if ("disable".equals(act)) {
                c = "D=" + MODS + "/" + id + "; [ -d \"$D\" ] || { echo NOT_INSTALLED; exit 0; }; : > \"$D/disable\"; echo DISABLED";
            } else if ("remove".equals(act)) {
                c = "D=" + MODS + "/" + id + "; [ -d \"$D\" ] || { echo NOT_INSTALLED; exit 0; }; : > \"$D/remove\"; echo REMOVE_MARKED";
            } else if ("unstage".equals(act)) {
                c = "rm -rf " + UPD + "/" + id + "; echo UNSTAGED";
            } else if ("uninstall".equals(act)) {
                c = "rm -rf " + MODS + "/" + id + " " + UPD + "/" + id + "; echo UNINSTALLED";
            } else if ("deleteBuild".equals(act)) {
                c = "rm -f " + STUDIO + "/" + id + ".zip " + STUDIO + "/" + id + ".json; echo BUILD_DELETED";
            } else {
                return fail("ação desconhecida: " + act).toString();
            }
            Payload.Result r = root(a, c, 20);
            String so = outOf(r);
            JSONObject out = new JSONObject();
            out.put("ok", so.indexOf("NOT_INSTALLED") < 0);
            out.put("id", id);
            out.put("action", act);
            out.put("out", so.trim());
            if (so.indexOf("NOT_INSTALLED") >= 0) out.put("error", "módulo não está instalado");
            return out.toString();
        } catch (Throwable t) {
            return fail(String.valueOf(t)).toString();
        }
    }

    // ---- list installed + studio builds ------------------------------------

    private static JSONObject parseProp(String text) {
        JSONObject o = new JSONObject();
        if (text == null) return o;
        String[] ls = text.split("\n");
        for (String ln : ls) {
            int eq = ln.indexOf('=');
            if (eq <= 0) continue;
            String k = ln.substring(0, eq).trim();
            String v = ln.substring(eq + 1).trim();
            if (k.length() == 0) continue;
            put(o, k, v);
        }
        return o;
    }

    private static JSONObject emptyModule(String id) throws Exception {
        JSONObject m = new JSONObject();
        m.put("id", id);
        m.put("installed", false);
        m.put("staged", false);
        m.put("built", false);
        m.put("pkg", "");
        m.put("name", id);
        m.put("version", "");
        m.put("author", "");
        m.put("description", "");
        m.put("state", "build");
        return m;
    }

    static String list(Activity a) {
        try {
            String cmd = "S=" + STUDIO + "; echo '@@STUDIO'; "
                    + "for f in \"$S\"/*.json; do [ -f \"$f\" ] || continue; echo \"@@J $(basename \"$f\" .json)\"; cat \"$f\"; echo; echo '@@JEND'; done; "
                    + "echo '@@ZIPS'; for f in \"$S\"/*.zip; do [ -f \"$f\" ] || continue; echo \"@@ZIP $(basename \"$f\" .zip)\"; done; "
                    + "echo '@@INSTALLED'; "
                    + "for base in " + MODS + " " + UPD + "; do [ -d \"$base\" ] || continue; "
                    + "  for d in \"$base\"/*; do [ -d \"$d\" ] || continue; mid=$(basename \"$d\"); "
                    + "    echo \"@@MOD $mid\"; echo \"@@BASE $base\"; "
                    + "    fl=''; [ -f \"$d/disable\" ] && fl=\"$fl disabled\"; [ -f \"$d/remove\" ] && fl=\"$fl remove\"; "
                    + "    [ -f \"$d/update\" ] && fl=\"$fl update\"; [ -f \"$d/skip_mount\" ] && fl=\"$fl skip_mount\"; "
                    + "    echo \"@@FLAGS$fl\"; "
                    + "    [ -f \"$d/anon_target\" ] && { printf '@@PKG '; head -n 1 \"$d/anon_target\"; echo; }; "
                    + "    echo '@@PROP'; cat \"$d/module.prop\" 2>/dev/null; echo '@@ENDPROP'; "
                    + "    if [ -f \"$d/apply.log\" ]; then echo '@@LOG'; tail -n 14 \"$d/apply.log\" 2>/dev/null; echo '@@ENDLOG'; fi; "
                    + "    echo '@@END'; "
                    + "  done; "
                    + "done; echo '@@DONE'";
            Payload.Result r = root(a, cmd, 25);
            String so = outOf(r);
            String[] ls = so.split("\n");

            Map<String, JSONObject> studioJson = new LinkedHashMap<String, JSONObject>();
            TreeSet<String> zips = new TreeSet<String>();
            Map<String, JSONObject> installed = new LinkedHashMap<String, JSONObject>();
            Map<String, String> installedBase = new LinkedHashMap<String, String>();

            int i = 0;
            int n = ls.length;
            while (i < n) {
                String ln = ls[i].trim();
                if (ln.startsWith("@@J ")) {
                    String id = ln.substring(4).trim();
                    StringBuilder sb = new StringBuilder();
                    i++;
                    while (i < n && !ls[i].trim().equals("@@JEND")) {
                        sb.append(ls[i]).append("\n");
                        i++;
                    }
                    try {
                        JSONObject jo = new JSONObject(sb.toString());
                        if (id.length() > 0) studioJson.put(id, jo);
                    } catch (Throwable ignored) {}
                    i++;
                } else if (ln.startsWith("@@ZIP ")) {
                    zips.add(ln.substring(6).trim());
                    i++;
                } else if (ln.startsWith("@@MOD ")) {
                    String id = ln.substring(6).trim();
                    JSONObject m = new JSONObject();
                    m.put("id", id);
                    String base = "";
                    String flags = "";
                    String pkg = "";
                    StringBuilder prop = new StringBuilder();
                    StringBuilder log = new StringBuilder();
                    i++;
                    while (i < n) {
                        String x = ls[i];
                        String xt = x.trim();
                        if (xt.equals("@@END")) { i++; break; }
                        if (xt.startsWith("@@BASE ")) base = xt.substring(7).trim();
                        else if (xt.startsWith("@@FLAGS")) flags = xt.substring(7).trim();
                        else if (xt.startsWith("@@PKG ")) pkg = xt.substring(6).trim();
                        else if (xt.equals("@@PROP")) {
                            i++;
                            while (i < n && !ls[i].trim().equals("@@ENDPROP")) {
                                prop.append(ls[i]).append("\n");
                                i++;
                            }
                        } else if (xt.equals("@@LOG")) {
                            i++;
                            while (i < n && !ls[i].trim().equals("@@ENDLOG")) {
                                log.append(ls[i]).append("\n");
                                i++;
                            }
                        }
                        i++;
                    }
                    m.put("base", base);
                    m.put("flags", flags);
                    m.put("pkg", pkg);
                    m.put("propText", prop.toString());
                    m.put("prop", parseProp(prop.toString()));
                    m.put("log", log.toString());
                    // MODS comes first in the loop: keep the installed entry and flag a pending update separately
                    if (installed.containsKey(id) && base.endsWith("modules_update")) {
                        try { installed.get(id).put("stagedOther", true); } catch (Throwable ignored) {}
                    } else {
                        installed.put(id, m);
                        installedBase.put(id, base);
                    }
                } else {
                    i++;
                }
            }

            TreeSet<String> ids = new TreeSet<String>();
            ids.addAll(installed.keySet());
            ids.addAll(studioJson.keySet());
            ids.addAll(zips);

            JSONArray arr = new JSONArray();
            int nInstalled = 0, nBuilt = 0, nErr = 0, nWarn = 0;
            for (String id : ids) {
                JSONObject sj = studioJson.get(id);
                JSONObject im = installed.get(id);
                JSONObject m = emptyModule(id);
                if (im != null) {
                    JSONObject prop = im.optJSONObject("prop");
                    if (prop != null) {
                        put(m, "name", prop.optString("name", id));
                        put(m, "version", prop.optString("version", ""));
                        put(m, "author", prop.optString("author", ""));
                        put(m, "description", prop.optString("description", ""));
                        put(m, "prop", prop);
                    }
                    String pkg = im.optString("pkg", "");
                    if (pkg.length() > 0) put(m, "pkg", pkg);
                    put(m, "installed", true);
                    String base = im.optString("base", "");
                    put(m, "base", base);
                    boolean isUpd = base.endsWith("modules_update");
                    put(m, "stagedDir", isUpd);
                    put(m, "flags", im.optString("flags", ""));
                    put(m, "log", im.optString("log", ""));
                    put(m, "propText", im.optString("propText", ""));
                    if (!isUpd) nInstalled++;
                }
                if (sj != null) {
                    put(m, "built", true);
                    put(m, "studioName", sj.optString("name", ""));
                    String sn = sj.optString("name", "");
                    if (sn.length() > 0 && im == null) put(m, "name", sn);
                    String sp = sj.optString("pkg", "");
                    if (sp.length() > 0 && "".equals(m.optString("pkg", ""))) put(m, "pkg", sp);
                    String lab = sj.optString("label", "");
                    if (lab.length() > 0) put(m, "label", lab);
                    put(m, "preset", sj.optString("preset", ""));
                    putArr(m, "units", sj.optJSONArray("units") == null ? new JSONArray() : sj.optJSONArray("units"));
                    JSONObject val = sj.optJSONObject("validation");
                    if (val != null) {
                        put(m, "validation", val);
                        JSONArray ve = val.optJSONArray("errors");
                        JSONArray vw = val.optJSONArray("warnings");
                        if (ve != null && ve.length() > 0) nErr++;
                        if (vw != null && vw.length() > 0) nWarn++;
                    }
                    put(m, "zip", STUDIO + "/" + id + ".zip");
                    put(m, "zipDl", DL + "/" + id + ".zip");
                    put(m, "createdAt", sj.optLong("createdAt", 0L));
                    put(m, "size", sj.optLong("size", 0L));
                    nBuilt++;
                } else if (zips.contains(id)) {
                    put(m, "built", true);
                    put(m, "zip", STUDIO + "/" + id + ".zip");
                    put(m, "zipDl", DL + "/" + id + ".zip");
                    put(m, "name", id + " (zip)");
                    nBuilt++;
                }
                if (im != null) {
                    boolean stagedOnly = im.optBoolean("stagedDir", false);
                    boolean stagedOther = im.optBoolean("stagedOther", false);
                    put(m, "staged", stagedOnly || stagedOther);
                    String flags = im.optString("flags", "");
                    boolean upd = flags.contains("remove");
                    boolean dis = flags.contains("disabled");
                    if (stagedOnly) put(m, "state", "staged");
                    else if (upd) put(m, "state", "remove");
                    else if (dis) put(m, "state", "disabled");
                    else put(m, "state", "active");
                } else if (sj != null || zips.contains(id)) {
                    put(m, "state", "build");
                }
                arr.put(m);
            }

            JSONObject out = new JSONObject();
            out.put("ok", true);
            out.put("list", arr);
            JSONObject counts = new JSONObject();
            counts.put("total", arr.length());
            counts.put("installed", nInstalled);
            counts.put("built", nBuilt);
            counts.put("errors", nErr);
            counts.put("warnings", nWarn);
            out.put("counts", counts);
            out.put("studio", STUDIO);
            out.put("rootOk", !so.contains("not found") && !so.contains("Permission denied"));
            return out.toString();
        } catch (Throwable t) {
            return fail(String.valueOf(t)).toString();
        }
    }
}
