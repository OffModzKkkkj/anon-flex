// [MAHI68] ApkWork — on-device APK workbench: open installed APK, browse/edit zip entries,
// patch binary manifest, inspect dex, apply toggleable APK functions, align + sign + install.
package com.anon.flex;

import android.app.Activity;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Process;
import android.util.Base64;

import com.android.apksig.ApkSigner;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

final class ApkWork {
    private ApkWork() {}

    private static String shq(String s) {
        return "'" + (s == null ? "" : s.replace("'", "'\\''")) + "'";
    }

    static boolean validPkg(String p) {
        return p != null && p.length() > 0 && p.length() <= 160 && p.matches("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+");
    }

    private static String validEntry(String n) {
        if (n == null) return null;
        n = n.trim();
        if (n.length() == 0 || n.length() > 300 || n.startsWith("/") || n.contains("..")) return null;
        return n;
    }

    private static File workDir(Activity a) {
        File d = new File(a.getFilesDir(), "apk");
        if (!d.isDirectory()) d.mkdirs();
        return d;
    }

    // one directory per package so scanning/editing app B never reads or overwrites app A's apk
    private static File pkgDir(Activity a, String pkg) {
        String safe = validPkg(pkg) ? pkg : "_invalid";
        File d = new File(workDir(a), safe);
        if (!d.isDirectory()) d.mkdirs();
        return d;
    }
    private static File sourceFile(Activity a, String pkg) { return new File(pkgDir(a, pkg), "source.apk"); }
    static File workFile(Activity a, String pkg) { return new File(pkgDir(a, pkg), "work.apk"); }

    private static Payload.Result root(Activity a, String cmd, int timeout) {
        RootLink.init(a.getApplicationContext());
        RootLink.tryStart();
        return Payload.sh(cmd, timeout);
    }

    static byte[] readEntryBytes(File zip, String name, int cap) throws Exception {
        ZipFile z = new ZipFile(zip);
        try {
            ZipEntry e = z.getEntry(name);
            if (e == null) return null;
            InputStream in = z.getInputStream(e);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) {
                if (bos.size() < cap) bos.write(buf, 0, Math.min(n, cap - bos.size()));
                if (bos.size() >= cap) break;
            }
            in.close();
            return bos.toByteArray();
        } finally {
            try { z.close(); } catch (Throwable ignored) {}
        }
    }

    private static boolean isSignature(String n) {
        if (n == null) return false;
        if (!n.startsWith("META-INF/")) return false;
        String u = n.toUpperCase(Locale.US);
        return u.endsWith(".SF") || u.endsWith(".RSA") || u.endsWith(".DSA") || u.endsWith(".EC")
                || u.equals("META-INF/MANIFEST.MF");
    }

    static void rewriteZip(File src, File dst, String replaceName, byte[] replaceData,
                                   boolean removeMode, boolean dropSigs) throws Exception {
        ZipFile zin = new ZipFile(src);
        File tmp = new File(dst.getParentFile(), dst.getName() + ".tmp");
        ZipOutputStream zout = new ZipOutputStream(new FileOutputStream(tmp));
        try {
            Enumeration<? extends ZipEntry> en = zin.entries();
            while (en.hasMoreElements()) {
                ZipEntry e = en.nextElement();
                String name = e.getName();
                if (e.isDirectory()) continue;
                if (dropSigs && isSignature(name)) continue;
                if (removeMode && name.equals(replaceName)) continue;
                byte[] content;
                boolean replaced = false;
                if (!removeMode && name.equals(replaceName) && replaceData != null) {
                    content = replaceData;
                    replaced = true;
                } else {
                    InputStream in = zin.getInputStream(e);
                    ByteArrayOutputStream bos = new ByteArrayOutputStream((int) Math.max(1024, Math.min(e.getSize(), 4 * 1024 * 1024)));
                    byte[] buf = new byte[16384];
                    int n;
                    while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
                    in.close();
                    content = bos.toByteArray();
                }
                ZipEntry ne = new ZipEntry(name);
                if (e.getTime() > 0) ne.setTime(e.getTime());
                boolean stored = e.getMethod() == ZipEntry.STORED || "resources.arsc".equals(name);
                if (stored) {
                    CRC32 crc = new CRC32();
                    crc.update(content);
                    ne.setMethod(ZipEntry.STORED);
                    ne.setSize(content.length);
                    ne.setCompressedSize(content.length);
                    ne.setCrc(crc.getValue());
                } else {
                    ne.setMethod(ZipEntry.DEFLATED);
                }
                zout.putNextEntry(ne);
                zout.write(content);
                zout.closeEntry();
            }
            if (!removeMode && replaceData != null) {
                boolean exists = false;
                try { exists = new ZipFile(src).getEntry(replaceName) != null; } catch (Throwable ignored) {}
                if (!exists) {
                    ZipEntry ne = new ZipEntry(replaceName);
                    if ("resources.arsc".equals(replaceName)) {
                        CRC32 crc = new CRC32();
                        crc.update(replaceData);
                        ne.setMethod(ZipEntry.STORED);
                        ne.setSize(replaceData.length);
                        ne.setCompressedSize(replaceData.length);
                        ne.setCrc(crc.getValue());
                    } else ne.setMethod(ZipEntry.DEFLATED);
                    zout.putNextEntry(ne);
                    zout.write(replaceData);
                    zout.closeEntry();
                }
            }
        } finally {
            try { zout.close(); } catch (Throwable ignored) {}
            try { zin.close(); } catch (Throwable ignored) {}
        }
        if (dst.exists()) dst.delete();
        if (!tmp.renameTo(dst)) {
            copyFile(tmp, dst);
            tmp.delete();
        }
    }

    private static void copyFile(File src, File dst) throws Exception {
        FileInputStream in = new FileInputStream(src);
        FileOutputStream out = new FileOutputStream(dst);
        try {
            byte[] b = new byte[65536];
            int n;
            while ((n = in.read(b)) > 0) out.write(b, 0, n);
            out.flush();
        } finally {
            try { in.close(); } catch (Throwable ignored) {}
            try { out.close(); } catch (Throwable ignored) {}
        }
    }

    static String open(Activity a, String pkg) {
        JSONObject out = new JSONObject();
        try {
            pkg = pkg == null ? "" : pkg.trim();
            if (!validPkg(pkg)) { out.put("error", "pacote inválido"); return out.toString(); }
            File wd = pkgDir(a, pkg);
            int uid = Process.myUid();
            String cmd = "set -e; APK=$(pm path " + shq(pkg) + " | head -1 | sed 's/^package://'); "
                    + "[ -f \"$APK\" ] || { echo NOAPK; exit 2; }; "
                    + "W=" + shq(wd.getAbsolutePath()) + "; mkdir -p \"$W\"; "
                    + "cp \"$APK\" \"$W/source.apk\"; cp \"$APK\" \"$W/work.apk\"; "
                    + "chown -R " + uid + ":" + uid + " \"$W\"; echo OK";
            Payload.Result r = root(a, cmd, 45);
            if (r.code != 0 || r.out == null || r.out.indexOf("OK") < 0) {
                out.put("error", "falha ao abrir APK: rc=" + r.code + " " + (r.out == null ? "" : r.out.trim()) + " " + (r.err == null ? "" : r.err.trim()));
                return out.toString();
            }
            File src = sourceFile(a, pkg);
            ZipFile z = new ZipFile(src);
            int entries = 0, dexCount = 0;
            Enumeration<? extends ZipEntry> en = z.entries();
            while (en.hasMoreElements()) {
                String n = en.nextElement().getName();
                entries++;
                if (n.startsWith("classes") && n.endsWith(".dex")) dexCount++;
            }
            z.close();
            String label = pkg, ver = "";
            try {
                PackageManager pm = a.getPackageManager();
                ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
                label = String.valueOf(pm.getApplicationLabel(ai));
                PackageInfo pi = pm.getPackageInfo(pkg, 0);
                ver = String.valueOf(pi.versionName);
            } catch (Throwable ignored) {}
            out.put("ok", true);
            out.put("pkg", pkg);
            out.put("label", label);
            out.put("version", ver);
            out.put("size", src.length());
            out.put("entries", entries);
            out.put("dexCount", dexCount);
            out.put("name", pkg + "-" + (ver.length() > 0 ? ver : "apk"));
            return out.toString();
        } catch (Throwable t) {
            try { out.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return out.toString();
        }
    }

    static String reset(Activity a, String pkg) {
        JSONObject out = new JSONObject();
        try {
            if (!validPkg(pkg)) { out.put("error", "pacote inválido"); return out.toString(); }
            File src = sourceFile(a, pkg), wk = workFile(a, pkg);
            if (!src.isFile()) { out.put("error", "abra o APK primeiro"); return out.toString(); }
            copyFile(src, wk);
            out.put("ok", true);
            return out.toString();
        } catch (Throwable t) {
            try { out.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return out.toString();
        }
    }

    static String list(Activity a, String pkg, String query) {
        JSONObject out = new JSONObject();
        try {
            if (!validPkg(pkg)) { out.put("error", "pacote inválido"); return out.toString(); }
            File wk = workFile(a, pkg);
            if (!wk.isFile()) { out.put("error", "abra o APK primeiro"); return out.toString(); }
            String q = query == null ? "" : query.trim().toLowerCase(Locale.US);
            ZipFile z = new ZipFile(wk);
            JSONArray arr = new JSONArray();
            int count = 0;
            Enumeration<? extends ZipEntry> en = z.entries();
            while (en.hasMoreElements()) {
                ZipEntry e = en.nextElement();
                if (e.isDirectory()) continue;
                String n = e.getName();
                if (q.length() > 0 && !n.toLowerCase(Locale.US).contains(q)) continue;
                count++;
                if (arr.length() >= 1000) continue;
                JSONObject o = new JSONObject();
                o.put("name", n);
                o.put("size", e.getSize());
                o.put("csize", e.getCompressedSize());
                int slash = n.lastIndexOf('/');
                o.put("dir", slash >= 0 ? n.substring(0, slash + 1) : "");
                o.put("base", slash >= 0 ? n.substring(slash + 1) : n);
                arr.put(o);
            }
            z.close();
            out.put("ok", true);
            out.put("total", count);
            out.put("entries", arr);
            out.put("truncated", count > arr.length());
            return out.toString();
        } catch (Throwable t) {
            try { out.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return out.toString();
        }
    }

    private static boolean looksText(byte[] b) {
        if (b == null) return false;
        int lim = Math.min(b.length, 8192);
        int high = 0;
        for (int i = 0; i < lim; i++) {
            int c = b[i] & 0xff;
            if (c == 0) return false;
            if (c < 9 || (c > 13 && c < 32)) return false;
            if (c >= 0x80) high++;
        }
        if (high == 0) return true;
        try {
            Charset.forName("UTF-8").newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(b));
            return true;
        } catch (CharacterCodingException e) {
            return false;
        }
    }

    static String read(Activity a, String pkg, String name) {
        JSONObject out = new JSONObject();
        try {
            if (!validPkg(pkg)) { out.put("error", "pacote inválido"); return out.toString(); }
            String en = validEntry(name);
            if (en == null) { out.put("error", "entrada inválida"); return out.toString(); }
            File wk = workFile(a, pkg);
            ZipFile z = new ZipFile(wk);
            ZipEntry e = z.getEntry(en);
            if (e == null) { z.close(); out.put("error", "entrada não encontrada"); return out.toString(); }
            long size = e.getSize();
            InputStream in = z.getInputStream(e);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n, cap = 262144;
            while ((n = in.read(buf)) > 0) {
                if (bos.size() < cap) bos.write(buf, 0, Math.min(n, cap - bos.size()));
                if (bos.size() >= cap) break;
            }
            in.close();
            z.close();
            byte[] data = bos.toByteArray();
            boolean text = looksText(data);
            out.put("ok", true);
            out.put("name", en);
            out.put("size", size);
            out.put("truncated", size > data.length);
            out.put("text", text);
            if (text) {
                String s = new String(data, Charset.forName("UTF-8"));
                int cut = s.indexOf('\u0000');
                if (cut >= 0) s = s.substring(0, cut);
                out.put("content", s);
            } else {
                out.put("b64", Base64.encodeToString(data, Base64.NO_WRAP));
            }
            return out.toString();
        } catch (Throwable t) {
            try { out.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return out.toString();
        }
    }

    static String setText(Activity a, String pkg, String name, String text) {
        JSONObject out = new JSONObject();
        try {
            if (!validPkg(pkg)) { out.put("error", "pacote inválido"); return out.toString(); }
            String en = validEntry(name);
            if (en == null) { out.put("error", "entrada inválida"); return out.toString(); }
            File wk = workFile(a, pkg);
            if (!wk.isFile()) { out.put("error", "abra o APK primeiro"); return out.toString(); }
            byte[] data = (text == null ? "" : text).getBytes("UTF-8");
            rewriteZip(wk, wk, en, data, false, false);
            out.put("ok", true);
            out.put("name", en);
            out.put("size", data.length);
            return out.toString();
        } catch (Throwable t) {
            try { out.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return out.toString();
        }
    }

    static String remove(Activity a, String pkg, String name) {
        JSONObject out = new JSONObject();
        try {
            if (!validPkg(pkg)) { out.put("error", "pacote inválido"); return out.toString(); }
            String en = validEntry(name);
            if (en == null) { out.put("error", "entrada inválida"); return out.toString(); }
            File wk = workFile(a, pkg);
            if (!wk.isFile()) { out.put("error", "abra o APK primeiro"); return out.toString(); }
            rewriteZip(wk, wk, en, null, true, false);
            out.put("ok", true);
            out.put("removed", en);
            return out.toString();
        } catch (Throwable t) {
            try { out.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return out.toString();
        }
    }

    static String manifestDec(Activity a, String pkg) {
        JSONObject out = new JSONObject();
        try {
            if (!validPkg(pkg)) { out.put("error", "pacote inválido"); return out.toString(); }
            byte[] mf = readEntryBytes(workFile(a, pkg), "AndroidManifest.xml", 4 * 1024 * 1024);
            if (mf == null) { out.put("error", "sem AndroidManifest.xml"); return out.toString(); }
            File td = new File(workDir(a), "tmp");
            if (!td.isDirectory()) td.mkdirs();
            File f = new File(td, "manifest.xml");
            FileOutputStream fos = new FileOutputStream(f);
            fos.write(mf);
            fos.close();
            Payload.Result r = root(a, "chmod 644 " + shq(f.getAbsolutePath()) + "; "
                    + "/data/adb/anon_phone/tools/bin/anonaxml dec " + shq(f.getAbsolutePath()) + " 2>&1", 20);
            out.put("ok", r.code == 0);
            out.put("text", r.out == null ? "" : r.out);
            if (r.code != 0 && r.err != null && r.err.length() > 0) out.put("stderr", r.err);
            return out.toString();
        } catch (Throwable t) {
            try { out.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return out.toString();
        }
    }

    static String manifestPatch(Activity a, String pkg, String elem, String attr, String value) {
        JSONObject out = new JSONObject();
        try {
            if (!validPkg(pkg)) { out.put("error", "pacote inválido"); return out.toString(); }
            File wk = workFile(a, pkg);
            byte[] mf = readEntryBytes(wk, "AndroidManifest.xml", 4 * 1024 * 1024);
            if (mf == null) { out.put("error", "sem AndroidManifest.xml"); return out.toString(); }
            byte[] patched = Axml.patch(mf, elem, attr, value);
            rewriteZip(wk, wk, "AndroidManifest.xml", patched, false, false);
            out.put("ok", true);
            out.put("elem", elem);
            out.put("attr", attr);
            out.put("value", value);
            out.put("size", patched.length);
            return out.toString();
        } catch (Throwable t) {
            try { out.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return out.toString();
        }
    }

    static String classes(Activity a, String pkg, String query) {
        JSONObject out = new JSONObject();
        try {
            File wk = workFile(a, pkg);
            if (!wk.isFile()) { out.put("error", "abra o APK primeiro"); return out.toString(); }
            return DexClasses.fileSearch(wk, query);
        } catch (Throwable t) {
            try { out.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return out.toString();
        }
    }

    static String dexMethods(Activity a, String pkg, String entry, String pat) {
        JSONObject out = new JSONObject();
        try {
            if (!validPkg(pkg)) { out.put("error", "pacote inválido"); return out.toString(); }
            String en = validEntry(entry);
            if (en == null || !en.startsWith("classes") || !en.endsWith(".dex")) {
                out.put("error", "dex inválido");
                return out.toString();
            }
            byte[] dex = readEntryBytes(workFile(a, pkg), en, 32 * 1024 * 1024);
            if (dex == null) { out.put("error", "dex não encontrado"); return out.toString(); }
            File td = new File(workDir(a), "tmp");
            if (!td.isDirectory()) td.mkdirs();
            File f = new File(td, "inspect.dex");
            FileOutputStream fos = new FileOutputStream(f);
            fos.write(dex);
            fos.close();
            String p = pat == null ? "" : pat.trim();
            if (p.length() > 120) p = p.substring(0, 120);
            String cmd = "chmod 644 " + shq(f.getAbsolutePath()) + "; "
                    + "/data/adb/anon_phone/tools/bin/anondex " + shq(f.getAbsolutePath()) + " methods " + shq(p) + " 2>&1 | head -400";
            Payload.Result r = root(a, cmd, 25);
            out.put("ok", r.code == 0 || (r.out != null && r.out.length() > 0));
            out.put("entry", en);
            out.put("text", r.out == null ? "" : r.out);
            return out.toString();
        } catch (Throwable t) {
            try { out.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return out.toString();
        }
    }

    // ---- classes/dex manager -------------------------------------------------

    private static int dexIndex(String name) {
        if ("classes.dex".equals(name)) return 1;
        if (name.startsWith("classes") && name.endsWith(".dex")) {
            try { return Integer.parseInt(name.substring(7, name.length() - 4)); } catch (Throwable t) { return 0; }
        }
        return 0;
    }

    private static boolean isDexName(String n) {
        return n != null && dexIndex(n) >= 1;
    }

    private static List<String> dexNames(File apk) throws Exception {
        List<String> names = new ArrayList<String>();
        ZipFile z = new ZipFile(apk);
        try {
            Enumeration<? extends ZipEntry> en = z.entries();
            while (en.hasMoreElements()) {
                String n = en.nextElement().getName();
                if (isDexName(n)) names.add(n);
            }
        } finally { try { z.close(); } catch (Throwable ignored) {} }
        Collections.sort(names, new java.util.Comparator<String>() {
            public int compare(String x, String y) { return dexIndex(x) - dexIndex(y); }
        });
        return names;
    }

    private static byte[] readEntryHead(File zip, String name, int max) {
        try {
            ZipFile z = new ZipFile(zip);
            try {
                ZipEntry e = z.getEntry(name);
                if (e == null) return null;
                InputStream in = z.getInputStream(e);
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                int n;
                while ((n = in.read(buf)) > 0 && bos.size() < max) bos.write(buf, 0, Math.min(n, max - bos.size()));
                in.close();
                return bos.toByteArray();
            } finally { try { z.close(); } catch (Throwable ignored) {} }
        } catch (Throwable t) { return null; }
    }

    private static void copyEntry(File zip, String name, File out) throws Exception {
        ZipFile z = new ZipFile(zip);
        try {
            ZipEntry e = z.getEntry(name);
            if (e == null) throw new Exception("entrada ausente: " + name);
            InputStream in = z.getInputStream(e);
            FileOutputStream fos = new FileOutputStream(out);
            try {
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) fos.write(buf, 0, n);
                fos.flush();
            } finally {
                try { in.close(); } catch (Throwable ignored) {}
                try { fos.close(); } catch (Throwable ignored) {}
            }
        } finally { try { z.close(); } catch (Throwable ignored) {} }
    }

    private static File dexDir(Activity a, String pkg) {
        File d = new File(pkgDir(a, pkg), "dex");
        if (!d.isDirectory()) d.mkdirs();
        return d;
    }

    static String dexList(Activity a, String pkg) {
        JSONObject out = new JSONObject();
        try {
            if (!validPkg(pkg)) { out.put("error", "pacote inválido"); return out.toString(); }
            File wk = workFile(a, pkg);
            if (!wk.isFile()) { out.put("error", "abra o APK primeiro"); return out.toString(); }
            List<String> names = dexNames(wk);
            ZipFile z = new ZipFile(wk);
            JSONArray arr = new JSONArray();
            long total = 0, extracted = 0;
            File dd = dexDir(a, pkg);
            for (String n : names) {
                ZipEntry e = z.getEntry(n);
                byte[] head = readEntryHead(wk, n, 0x80);
                int classes = DexClasses.dexClassCount(head);
                File ex = new File(dd, n);
                JSONObject o = new JSONObject();
                o.put("name", n);
                o.put("index", dexIndex(n));
                o.put("size", e == null ? 0 : e.getSize());
                o.put("csize", e == null ? 0 : e.getCompressedSize());
                o.put("classes", classes);
                o.put("extracted", ex.isFile());
                if (ex.isFile()) {
                    o.put("extractedSize", ex.length());
                    extracted += ex.length();
                }
                total += e == null ? 0 : e.getSize();
                arr.put(o);
            }
            z.close();
            out.put("ok", true);
            out.put("dex", arr);
            out.put("count", names.size());
            out.put("totalSize", total);
            out.put("extractedBytes", extracted);
            out.put("dir", dd.getAbsolutePath());
            return out.toString();
        } catch (Throwable t) {
            try { out.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return out.toString();
        }
    }

    static String dexExtract(Activity a, String pkg) {
        JSONObject out = new JSONObject();
        try {
            if (!validPkg(pkg)) { out.put("error", "pacote inválido"); return out.toString(); }
            File wk = workFile(a, pkg);
            if (!wk.isFile()) { out.put("error", "abra o APK primeiro"); return out.toString(); }
            List<String> names = dexNames(wk);
            File dd = dexDir(a, pkg);
            for (String n : names) {
                File dst = new File(dd, n);
                copyEntry(wk, n, dst);
                try { dst.setReadable(true, false); } catch (Throwable ignored) {}
            }
            JSONObject res = new JSONObject(dexList(a, pkg));
            res.put("saved", names.size());
            return res.toString();
        } catch (Throwable t) {
            try { out.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return out.toString();
        }
    }

    static String dexRemove(Activity a, String pkg, String entry) {
        JSONObject out = new JSONObject();
        try {
            if (!validPkg(pkg)) { out.put("error", "pacote inválido"); return out.toString(); }
            if (!isDexName(entry)) { out.put("error", "não é um dex classesN.dex"); return out.toString(); }
            if ("classes.dex".equals(entry)) { out.put("error", "classes.dex é o principal — não pode ser apagado"); return out.toString(); }
            File wk = workFile(a, pkg);
            if (!wk.isFile()) { out.put("error", "abra o APK primeiro"); return out.toString(); }
            List<String> names = dexNames(wk);
            if (!names.contains(entry)) { out.put("error", "dex não encontrado"); return out.toString(); }
            int removedIdx = dexIndex(entry);
            File tmp = new File(wk.getParentFile(), wk.getName() + ".tmp");
            ZipFile zin = new ZipFile(wk);
            ZipOutputStream zout = new ZipOutputStream(new FileOutputStream(tmp));
            try {
                Enumeration<? extends ZipEntry> en = zin.entries();
                while (en.hasMoreElements()) {
                    ZipEntry e = en.nextElement();
                    if (e.isDirectory()) continue;
                    String name = e.getName();
                    if (name.equals(entry)) continue;
                    int idx = dexIndex(name);
                    if (idx > removedIdx) name = "classes" + (idx - 1) + ".dex";
                    InputStream in = zin.getInputStream(e);
                    ByteArrayOutputStream bos = new ByteArrayOutputStream(e.getSize() > 0 && e.getSize() < Integer.MAX_VALUE ? (int) e.getSize() : 65536);
                    byte[] buf = new byte[65536];
                    int n;
                    while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
                    in.close();
                    byte[] content = bos.toByteArray();
                    ZipEntry ne = new ZipEntry(name);
                    if (e.getTime() > 0) ne.setTime(e.getTime());
                    boolean stored = e.getMethod() == ZipEntry.STORED || "resources.arsc".equals(name);
                    if (stored) {
                        CRC32 crc = new CRC32();
                        crc.update(content);
                        ne.setMethod(ZipEntry.STORED);
                        ne.setSize(content.length);
                        ne.setCompressedSize(content.length);
                        ne.setCrc(crc.getValue());
                    } else ne.setMethod(ZipEntry.DEFLATED);
                    zout.putNextEntry(ne);
                    zout.write(content);
                    zout.closeEntry();
                }
            } finally {
                try { zout.close(); } catch (Throwable ignored) {}
                try { zin.close(); } catch (Throwable ignored) {}
            }
            if (wk.exists()) wk.delete();
            if (!tmp.renameTo(wk)) { copyFile(tmp, wk); tmp.delete(); }
            // refresh extracted copies to match new numbering
            File dd = dexDir(a, pkg);
            File[] old = dd.listFiles();
            if (old != null) for (File f : old) if (f.isFile() && f.getName().endsWith(".dex")) f.delete();
            List<String> after = dexNames(wk);
            for (String n : after) {
                try { copyEntry(wk, n, new File(dd, n)); } catch (Throwable ignored) {}
            }
            JSONObject res = new JSONObject(dexList(a, pkg));
            res.put("removed", entry);
            res.put("renumbered", true);
            return res.toString();
        } catch (Throwable t) {
            try { out.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return out.toString();
        }
    }

    static String dexClasses(Activity a, String pkg, String entry, String query) {
        JSONObject out = new JSONObject();
        try {
            if (!validPkg(pkg)) { out.put("error", "pacote inválido"); return out.toString(); }
            if (!isDexName(entry)) { out.put("error", "dex inválido"); return out.toString(); }
            byte[] dex = readEntryBytes(workFile(a, pkg), entry, 96 * 1024 * 1024);
            if (dex == null) { out.put("error", "dex ausente"); return out.toString(); }
            List<String> all = DexClasses.dexClasses(dex);
            Collections.sort(all);
            String q = query == null ? "" : query.trim().toLowerCase(Locale.US);
            JSONArray arr = new JSONArray();
            int matched = 0;
            for (String n : all) {
                if (q.length() > 0 && !n.toLowerCase(Locale.US).contains(q)) continue;
                matched++;
                if (arr.length() < 600) arr.put(n);
            }
            out.put("ok", true);
            out.put("entry", entry);
            out.put("total", all.size());
            out.put("matched", matched);
            out.put("classes", arr);
            out.put("truncated", matched > arr.length());
            return out.toString();
        } catch (Throwable t) {
            try { out.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return out.toString();
        }
    }

    private static byte[] manifestOf(File apk) throws Exception {
        byte[] mf = readEntryBytes(apk, "AndroidManifest.xml", 8 * 1024 * 1024);
        if (mf == null) throw new Exception("sem manifest");
        return mf;
    }

    private static JSONObject applyFuncs(Activity a, String pkg, File build, JSONArray applied) throws Exception {
        JSONObject out = new JSONObject();
        List<JSONObject> funcs = ApkFuncs.activeFor(a, pkg);
        int unitCount = 0;
        for (JSONObject f : funcs) {
            JSONArray units = f.optJSONArray("units");
            if (units == null) continue;
            for (int i = 0; i < units.length(); i++) {
                JSONObject u = units.optJSONObject(i);
                if (u == null) continue;
                String type = u.optString("type", "");
                if ("manifest".equals(type)) {
                    byte[] mf = manifestOf(build);
                    byte[] patched = Axml.patch(mf, u.optString("elem"), u.optString("attr"), u.optString("value"));
                    rewriteZip(build, build, "AndroidManifest.xml", patched, false, false);
                    unitCount++;
                } else if ("entry".equals(type)) {
                    String name = validEntry(u.optString("name", ""));
                    if (name == null) continue;
                    rewriteZip(build, build, name, u.optString("content", "").getBytes("UTF-8"), false, false);
                    unitCount++;
                } else if ("remove".equals(type)) {
                    String name = validEntry(u.optString("name", ""));
                    if (name == null) continue;
                    rewriteZip(build, build, name, null, true, false);
                    unitCount++;
                } else if ("dexstr".equals(type)) {
                    byte[] dex = readEntryBytes(build, "classes.dex", 64 * 1024 * 1024);
                    if (dex == null) continue;
                    try {
                        byte[] patched = DexPatch.replaceString(dex, u.optString("old", ""), u.optString("new", ""));
                        rewriteZip(build, build, "classes.dex", patched, false, false);
                        unitCount++;
                    } catch (Throwable ignored) {}
                }
            }
            applied.put(f.optString("name", f.optString("id", "?")));
        }
        out.put("functions", applied.length());
        out.put("units", unitCount);
        return out;
    }

    private static List<X509Certificate> loadKey(Activity a, PrivateKey[] pkOut) throws Exception {
        KeyStore ks = KeyStore.getInstance("PKCS12");
        InputStream in = a.getAssets().open("mod-sign.p12");
        char[] pass = "anonmodsign".toCharArray();
        try {
            ks.load(in, pass);
        } finally {
            try { in.close(); } catch (Throwable ignored) {}
        }
        PrivateKey pk = (PrivateKey) ks.getKey("anonmod", pass);
        if (pk == null) throw new Exception("chave de assinatura ausente");
        pkOut[0] = pk;
        Certificate[] cc = ks.getCertificateChain("anonmod");
        if (cc == null || cc.length == 0) throw new Exception("certificado ausente");
        List<X509Certificate> chain = new ArrayList<X509Certificate>();
        for (Certificate c : cc) chain.add((X509Certificate) c);
        return chain;
    }

    private static String attrOf(String tag, String qname) {
        try {
            java.util.regex.Matcher m = java.util.regex.Pattern.compile(qname + "=\"([^\"]*)\"").matcher(tag);
            return m.find() ? m.group(1) : "";
        } catch (Throwable t) { return ""; }
    }

    static String clonePlan(Activity a, String srcPkg, String newPkg) {
        JSONObject out = new JSONObject();
        try {
            if (!validPkg(srcPkg) || !validPkg(newPkg)) { out.put("error", "pacote inválido"); return out.toString(); }
            if (srcPkg.equals(newPkg)) { out.put("error", "novo pacote igual ao original"); return out.toString(); }
            byte[] mf = readEntryBytes(workFile(a, srcPkg), "AndroidManifest.xml", 4 * 1024 * 1024);
            if (mf == null) { out.put("error", "abra o APK primeiro"); return out.toString(); }
            File td = new File(workDir(a), "tmp");
            if (!td.isDirectory()) td.mkdirs();
            File f = new File(td, "manifest.xml");
            FileOutputStream fos = new FileOutputStream(f);
            fos.write(mf);
            fos.close();
            Payload.Result r = root(a, "chmod 644 " + shq(f.getAbsolutePath()) + "; "
                    + "/data/adb/anon_phone/tools/bin/anonaxml dec " + shq(f.getAbsolutePath()) + " 2>&1", 20);
            String xml = r.out == null ? "" : r.out;
            JSONArray units = new JSONArray();
            JSONObject u0 = new JSONObject();
            u0.put("type", "manifest");
            u0.put("elem", "manifest");
            u0.put("attr", "package");
            u0.put("value", newPkg);
            units.put(u0);
            // providers: authorities that start with srcPkg
            java.util.regex.Matcher pm = java.util.regex.Pattern.compile("<provider[^>]*>").matcher(xml);
            int providers = 0;
            while (pm.find()) {
                String tag = pm.group();
                String name = attrOf(tag, "android:name");
                String auth = attrOf(tag, "android:authorities");
                if (auth.length() == 0 || !auth.startsWith(srcPkg)) continue;
                String suffix = auth.substring(srcPkg.length());
                JSONObject u = new JSONObject();
                u.put("type", "manifest");
                u.put("elem", "provider[@android:name='" + name + "']");
                u.put("attr", "android:authorities");
                u.put("value", newPkg + suffix);
                units.put(u);
                providers++;
            }
            // permissions declared by the app
            java.util.regex.Matcher perm = java.util.regex.Pattern.compile("<permission[^>]*>").matcher(xml);
            while (perm.find()) {
                String tag = perm.group();
                String name = attrOf(tag, "android:name");
                if (name.length() == 0 || !name.startsWith(srcPkg)) continue;
                JSONObject u = new JSONObject();
                u.put("type", "manifest");
                u.put("elem", "permission[@android:name='" + name + "']");
                u.put("attr", "android:name");
                u.put("value", newPkg + name.substring(srcPkg.length()));
                units.put(u);
            }
            out.put("ok", true);
            out.put("src", srcPkg);
            out.put("pkg", newPkg);
            out.put("providers", providers);
            out.put("units", units);
            return out.toString();
        } catch (Throwable t) {
            try { out.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return out.toString();
        }
    }

    static String dexString(Activity a, String pkg, String entry, String from, String to) {
        JSONObject out = new JSONObject();
        try {
            if (!validPkg(pkg)) { out.put("error", "pacote inválido"); return out.toString(); }
            if (!isDexName(entry)) entry = "classes.dex";
            File wk = workFile(a, pkg);
            if (!wk.isFile()) { out.put("error", "abra o APK primeiro"); return out.toString(); }
            byte[] dex = readEntryBytes(wk, entry, 96 * 1024 * 1024);
            if (dex == null) { out.put("error", entry + " ausente"); return out.toString(); }
            byte[] patched = DexPatch.replaceString(dex, from, to);
            rewriteZip(wk, wk, entry, patched, false, false);
            out.put("ok", true);
            out.put("entry", entry);
            out.put("from", from);
            out.put("to", to);
            out.put("size", patched.length);
            return out.toString();
        } catch (Throwable t) {
            try { out.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return out.toString();
        }
    }

    static String build(Activity a, String pkg) {
        JSONObject out = new JSONObject();
        try {
            if (!validPkg(pkg)) { out.put("error", "pacote inválido"); return out.toString(); }
            File wk = workFile(a, pkg);
            if (!wk.isFile()) { out.put("error", "abra o APK primeiro"); return out.toString(); }
            File wd = pkgDir(a, pkg);
            File build = new File(wd, "build.apk");
            File aligned = new File(wd, "aligned.apk");
            File signed = new File(wd, "signed.apk");
            copyFile(wk, build);

            JSONArray applied = new JSONArray();
            JSONObject fn = applyFuncs(a, pkg, build, applied);

            int uid = Process.myUid();
            String zcmd = "P=/data/adb/anon_phone/tools/bin/zipalign; "
                    + "[ -x \"$P\" ] || { echo NOZIP; exit 3; }; "
                    + "if \"$P\" -h 2>&1 | grep -q -- ' -P'; then "
                    + "\"$P\" -f -P 16 -p 4 " + shq(build.getAbsolutePath()) + " " + shq(aligned.getAbsolutePath()) + "; "
                    + "else \"$P\" -f -p 4 " + shq(build.getAbsolutePath()) + " " + shq(aligned.getAbsolutePath()) + "; fi 2>&1; rc=$?; "
                    + "chown " + uid + ":" + uid + " " + shq(aligned.getAbsolutePath()) + " 2>/dev/null; exit $rc";
            Payload.Result zr = root(a, zcmd, 40);
            File input = aligned;
            boolean alignedOk = zr.code == 0 && aligned.isFile() && aligned.length() > 0;
            if (!alignedOk) input = build;

            PrivateKey[] pk = new PrivateKey[1];
            List<X509Certificate> chain = loadKey(a, pk);
            if (signed.exists()) signed.delete();
            ApkSigner.SignerConfig sc = new ApkSigner.SignerConfig.Builder("ANON", pk[0], chain).build();
            ApkSigner signer = new ApkSigner.Builder(Collections.singletonList(sc))
                    .setInputApk(input)
                    .setOutputApk(signed)
                    .setV1SigningEnabled(true)
                    .setV2SigningEnabled(true)
                    .setV3SigningEnabled(true)
                    .setMinSdkVersion(26)
                    .build();
            signer.sign();
            if (!signed.isFile() || signed.length() == 0) throw new Exception("assinatura falhou");

            String stamp = String.valueOf(System.currentTimeMillis() / 1000L);
            String remote = "/sdcard/Download/anon-flex/" + pkg + "-" + stamp + ".apk";
            String ccmd = "mkdir -p /sdcard/Download/anon-flex; cp " + shq(signed.getAbsolutePath()) + " " + shq(remote)
                    + " && chmod 644 " + shq(remote) + " && echo OK";
            Payload.Result cr = root(a, ccmd, 40);
            boolean copied = cr.code == 0 && cr.out != null && cr.out.indexOf("OK") >= 0;

            out.put("ok", true);
            out.put("pkg", pkg);
            out.put("path", copied ? remote : signed.getAbsolutePath());
            out.put("local", signed.getAbsolutePath());
            out.put("size", signed.length());
            out.put("aligned", alignedOk);
            out.put("applied", applied);
            out.put("functions", fn.optInt("functions", 0));
            out.put("units", fn.optInt("units", 0));
            if (zr.out != null && zr.out.trim().length() > 0) out.put("alignLog", zr.out.trim());
            return out.toString();
        } catch (Throwable t) {
            try { out.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return out.toString();
        }
    }

    static String install(Activity a, String pkg) {
        JSONObject out = new JSONObject();
        try {
            File signed = new File(pkgDir(a, pkg), "signed.apk");
            if (!signed.isFile()) { out.put("error", "gere o apk assinado primeiro"); return out.toString(); }
            Payload.Result r = root(a, "pm install -r " + shq(signed.getAbsolutePath()) + " 2>&1", 120);
            String txt = (r.out == null ? "" : r.out.trim());
            out.put("ok", r.code == 0 && txt.toLowerCase(Locale.US).contains("success"));
            out.put("text", txt);
            out.put("rc", r.code);
            return out.toString();
        } catch (Throwable t) {
            try { out.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return out.toString();
        }
    }
    // ---- clonagem offline (APK local <= 50 MB) --------------------------------
    static final long CLONE_LIMIT = 50L * 1024L * 1024L;

    // one-pass zip rewrite: swapped entries in memory, the rest streamed (assets grandes não estouram heap)
    private static void rewriteZipMap(File src, File dst, Map<String, byte[]> repl, boolean dropSigs) throws Exception {
        ZipFile zin = new ZipFile(src);
        File tmp = new File(dst.getParentFile(), dst.getName() + ".tmp");
        ZipOutputStream zout = new ZipOutputStream(new FileOutputStream(tmp));
        try {
            Enumeration<? extends ZipEntry> en = zin.entries();
            while (en.hasMoreElements()) {
                ZipEntry e = en.nextElement();
                String name = e.getName();
                if (e.isDirectory()) continue;
                if (dropSigs && isSignature(name)) continue;
                ZipEntry ne = new ZipEntry(name);
                if (e.getTime() > 0) ne.setTime(e.getTime());
                byte[] content = repl.get(name);
                if (content != null) {
                    boolean stored = e.getMethod() == ZipEntry.STORED || "resources.arsc".equals(name);
                    if (stored) {
                        CRC32 crc = new CRC32();
                        crc.update(content);
                        ne.setMethod(ZipEntry.STORED);
                        ne.setSize(content.length);
                        ne.setCompressedSize(content.length);
                        ne.setCrc(crc.getValue());
                    } else ne.setMethod(ZipEntry.DEFLATED);
                    zout.putNextEntry(ne);
                    zout.write(content);
                    zout.closeEntry();
                } else {
                    boolean stored = e.getMethod() == ZipEntry.STORED || "resources.arsc".equals(name);
                    if (stored) {
                        ne.setMethod(ZipEntry.STORED);
                        ne.setSize(e.getSize());
                        ne.setCompressedSize(e.getSize());
                        ne.setCrc(e.getCrc());
                    } else ne.setMethod(ZipEntry.DEFLATED);
                    zout.putNextEntry(ne);
                    InputStream in = zin.getInputStream(e);
                    byte[] buf = new byte[65536];
                    int n;
                    while ((n = in.read(buf)) > 0) zout.write(buf, 0, n);
                    in.close();
                    zout.closeEntry();
                }
            }
        } finally {
            try { zout.close(); } catch (Throwable ignored) {}
            try { zin.close(); } catch (Throwable ignored) {}
        }
        if (dst.exists()) dst.delete();
        if (!tmp.renameTo(dst)) {
            copyFile(tmp, dst);
            tmp.delete();
        }
    }

    private static String resolveRelClass(String srcPkg, String v) {
        if (v == null) return null;
        String t = v.trim();
        if (t.length() == 0 || t.startsWith("@") || t.startsWith("?")) return null;
        if (t.startsWith(".")) return srcPkg + t;
        if (t.indexOf('.') < 0) return srcPkg + "." + t;
        return null;
    }

    private static String rewritePkgPrefix(String srcPkg, String newPkg, String v) {
        if (v == null) return null;
        if (v.equals(srcPkg)) return newPkg;
        if (v.startsWith(srcPkg + ".")) return newPkg + v.substring(srcPkg.length());
        return null;
    }

    // copia um APK instalado/local ate 50MB, troca package/authorities/permissões/componentes e dex (mesmo tamanho)
    static String cloneApp(Activity a, String srcPkg, String newPkg) {
        JSONObject out = new JSONObject();
        try {
            if (!validPkg(srcPkg) || !validPkg(newPkg)) { out.put("error", "pacote inválido"); return out.toString(); }
            if (srcPkg.equals(newPkg)) { out.put("error", "novo pacote igual ao original"); return out.toString(); }

            File src = workFile(a, srcPkg);
            if (!src.isFile()) src = sourceFile(a, srcPkg);
            if (!src.isFile()) {
                File wd = pkgDir(a, srcPkg);
                String cmd = "set -e; APK=$(pm path " + shq(srcPkg) + " | head -1 | sed 's/^package://'); "
                        + "[ -f \"$APK\" ] || { echo NOAPK; exit 2; }; cp \"$APK\" " + shq(src.getAbsolutePath())
                        + "; chown " + Process.myUid() + ":" + Process.myUid() + " " + shq(src.getAbsolutePath()) + "; echo OK";
                Payload.Result r = root(a, cmd, 60);
                if (r.code != 0 || !src.isFile()) {
                    out.put("error", "abra o APK primeiro ou instale o pacote (sem APK local: " + (r.out == null ? "" : r.out.trim()) + ")");
                    return out.toString();
                }
            }
            long size = src.length();
            if (size > CLONE_LIMIT) {
                out.put("error", "APK maior que 50 MB (" + (size / 1048576L) + " MB) — fora do limite offline");
                out.put("size", size);
                out.put("limit", CLONE_LIMIT);
                return out.toString();
            }

            byte[] mf = readEntryBytes(src, "AndroidManifest.xml", 4 * 1024 * 1024);
            if (mf == null) { out.put("error", "sem AndroidManifest.xml"); return out.toString(); }
            File td = new File(workDir(a), "tmp");
            if (!td.isDirectory()) td.mkdirs();
            File f = new File(td, "manifest.xml");
            FileOutputStream fos = new FileOutputStream(f);
            fos.write(mf);
            fos.close();
            Payload.Result mr = root(a, "chmod 644 " + shq(f.getAbsolutePath()) + "; "
                    + "/data/adb/anon_phone/tools/bin/anonaxml dec " + shq(f.getAbsolutePath()) + " 2>&1", 20);
            String xml = mr.out == null ? "" : mr.out;

            // patches: outros atributos primeiro, android:name por último (selector usa o nome antigo)
            List<String[]> other = new ArrayList<String[]>();
            List<String[]> names = new ArrayList<String[]>();
            Set<String> seen = new HashSet<String>();
            String[] patchAttrs = {"android:process", "android:taskAffinity", "android:targetActivity",
                    "android:parentActivityName", "android:backupAgent", "android:appComponentFactory",
                    "android:manageSpaceActivity", "android:permission", "android:readPermission", "android:writePermission"};
            Matcher tm = Pattern.compile("<([a-zA-Z][\\w.-]*)([^>]*)>").matcher(xml);
            int providers = 0, perms = 0;
            while (tm.find()) {
                String elem = tm.group(1);
                String tag = tm.group(0);
                String an = attrOf(tag, "android:name");
                String key = elem + "|" + an;
                if ("manifest".equals(elem)) {
                    String pv = attrOf(tag, "package");
                    if (pv.length() > 0) {
                        String k = "manifest|package";
                        if (seen.add(k)) other.add(new String[]{"manifest", "package", newPkg});
                    }
                    String su = attrOf(tag, "android:sharedUserId");
                    if (su.length() > 0) {
                        String k = "manifest|shared";
                        if (seen.add(k)) other.add(new String[]{"manifest", "android:sharedUserId", newPkg + ".shared"});
                    }
                    continue;
                }
                boolean component = "application".equals(elem) || "activity".equals(elem) || "activity-alias".equals(elem)
                        || "service".equals(elem) || "receiver".equals(elem) || "provider".equals(elem)
                        || "instrumentation".equals(elem);
                if (component || "permission".equals(elem) || "uses-permission".equals(elem)
                        || "uses-permission-sdk-23".equals(elem) || "permission-group".equals(elem) || "permission-tree".equals(elem)) {
                    if (an.length() > 0) {
                        String nv = null;
                        if ("permission".equals(elem) || "uses-permission".equals(elem)
                                || "uses-permission-sdk-23".equals(elem) || "permission-group".equals(elem) || "permission-tree".equals(elem)) {
                            nv = rewritePkgPrefix(srcPkg, newPkg, an);
                            if (nv != null) perms++;
                        } else {
                            nv = resolveRelClass(srcPkg, an);
                        }
                        if (nv != null && !nv.equals(an)) {
                            String sel = elem + "[@android:name='" + an.replace("'", "\\'") + "']";
                            if (seen.add("n|" + sel)) names.add(new String[]{sel, "android:name", nv});
                        }
                    }
                }
                if (component) {
                    for (String pa : patchAttrs) {
                        String v = attrOf(tag, pa);
                        if (v.length() == 0) continue;
                        String nv = null;
                        if ("android:process".equals(pa) || "android:taskAffinity".equals(pa)) {
                            nv = rewritePkgPrefix(srcPkg, newPkg, v);
                        } else if ("android:targetActivity".equals(pa) || "android:parentActivityName".equals(pa)
                                || "android:backupAgent".equals(pa) || "android:appComponentFactory".equals(pa)
                                || "android:manageSpaceActivity".equals(pa)) {
                            nv = resolveRelClass(srcPkg, v);
                        } else if ("android:permission".equals(pa) || "android:readPermission".equals(pa) || "android:writePermission".equals(pa)) {
                            nv = rewritePkgPrefix(srcPkg, newPkg, v);
                        }
                        if (nv != null && !nv.equals(v)) {
                            String sel = elem + "[@android:name='" + an.replace("'", "\\'") + "']";
                            if (seen.add("a|" + sel + "|" + pa)) other.add(new String[]{sel, pa, nv});
                        }
                    }
                    if ("provider".equals(elem)) {
                        String auth = attrOf(tag, "android:authorities");
                        if (auth.length() > 0) {
                            StringBuilder nb = new StringBuilder();
                            String[] parts = auth.split(";");
                            boolean changed = false;
                            for (int i = 0; i < parts.length; i++) {
                                String p0 = parts[i].trim();
                                String nv = rewritePkgPrefix(srcPkg, newPkg, p0);
                                if (nv != null) { changed = true; p0 = nv; }
                                if (i > 0) nb.append(';');
                                nb.append(p0);
                            }
                            if (changed) {
                                String sel = "provider[@android:name='" + an.replace("'", "\\'") + "']";
                                if (seen.add("auth|" + sel)) { other.add(new String[]{sel, "android:authorities", nb.toString()}); providers++; }
                            }
                        }
                    }
                }
            }

            // aplica patches no manifest em memória
            int mp = 0;
            List<String[]> all = new ArrayList<String[]>(other);
            all.addAll(names);
            byte[] mf2 = mf;
            for (String[] u : all) {
                try {
                    mf2 = Axml.patch(mf2, u[0], u[1], u[2]);
                    mp++;
                } catch (Throwable ignored) {}
            }

            // dex: se o pacote novo tiver o mesmo tamanho, reescreve a string do pacote em todas as dex
            Map<String, byte[]> repl = new LinkedHashMap<String, byte[]>();
            repl.put("AndroidManifest.xml", mf2);
            int dexHits = 0;
            boolean sameLen = srcPkg.length() == newPkg.length();
            if (sameLen) {
                ZipFile zf = new ZipFile(src);
                try {
                    Enumeration<? extends ZipEntry> en = zf.entries();
                    while (en.hasMoreElements()) {
                        String n = en.nextElement().getName();
                        if (!isDexName(n)) continue;
                        byte[] dex = readEntryBytes(src, n, 96 * 1024 * 1024);
                        if (dex == null) continue;
                        try {
                            byte[] patched = DexPatch.replaceString(dex, srcPkg, newPkg);
                            repl.put(n, patched);
                            dexHits++;
                        } catch (Throwable ignored) {}
                    }
                } finally { try { zf.close(); } catch (Throwable ignored) {} }
            }

            File nd = pkgDir(a, newPkg);
            File nsrc = new File(nd, "source.apk");
            File nwk = new File(nd, "work.apk");
            File nsigned = new File(nd, "signed.apk");
            if (nsigned.exists()) nsigned.delete();
            rewriteZipMap(src, nsrc, repl, false);
            copyFile(nsrc, nwk);
            int uid = Process.myUid();
            root(a, "chown " + uid + ":" + uid + " -R " + shq(nd.getAbsolutePath()) + " 2>/dev/null; chmod 600 "
                    + shq(nsrc.getAbsolutePath()) + " " + shq(nwk.getAbsolutePath()) + " 2>/dev/null", 15);

            out.put("ok", true);
            out.put("src", srcPkg);
            out.put("pkg", newPkg);
            out.put("size", size);
            out.put("limit", CLONE_LIMIT);
            out.put("patches", mp);
            out.put("providers", providers);
            out.put("permissions", perms);
            out.put("dexReplaced", dexHits);
            out.put("sameLength", sameLen);
            out.put("work", nwk.getAbsolutePath());
            return out.toString();
        } catch (Throwable t) {
            try { out.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return out.toString();
        }
    }

    // clona + agente (mods simples) + build assinado + instala o clone (offline, sem internet)
    static String cloneHack(Activity a, String srcPkg, String newPkg) {
        JSONObject out = new JSONObject();
        try {
            if (Agent.riskyTarget(a, srcPkg) || Agent.riskyTarget(a, newPkg)) {
                out.put("ok", false);
                out.put("protected", true);
                out.put("error", "alvo protegido (app de sistema/root): clone + mods desligado para evitar bootloop");
                return out.toString();
            }
            JSONObject c = new JSONObject(cloneApp(a, srcPkg, newPkg));
            if (!c.optBoolean("ok")) return c.toString();
            out = c;
            JSONObject ag = null;
            try { ag = new JSONObject(Agent.apply(a, newPkg)); } catch (Throwable t) { ag = new JSONObject(); ag.put("error", String.valueOf(t)); }
            JSONObject ags = new JSONObject();
            ags.put("ok", ag.optBoolean("ok", false));
            ags.put("savedCount", ag.optInt("savedCount", 0));
            ags.put("units", ag.optInt("units", 0));
            if (ag.has("error")) ags.put("error", ag.optString("error", ""));
            JSONArray mn = new JSONArray();
            JSONArray sv = ag.optJSONArray("saved");
            if (sv != null) for (int i = 0; i < sv.length(); i++) {
                JSONObject e = sv.optJSONObject(i);
                if (e != null) mn.put(e.optString("name", ""));
            }
            ags.put("mods", mn);
            out.put("agent", ags);

            JSONObject b = new JSONObject(build(a, newPkg));
            JSONObject bs = new JSONObject();
            bs.put("ok", b.optBoolean("ok", false));
            bs.put("path", b.optString("path", ""));
            bs.put("size", b.optLong("size", 0));
            if (b.has("error")) bs.put("error", b.optString("error", ""));
            out.put("build", bs);

            JSONObject ins = null;
            if (b.optBoolean("ok")) {
                try { ins = new JSONObject(install(a, newPkg)); } catch (Throwable t) {
                    ins = new JSONObject(); ins.put("error", String.valueOf(t));
                }
            } else ins = new JSONObject();
            out.put("install", ins);
            out.put("hacked", b.optBoolean("ok") && ins != null && ins.optBoolean("ok", false));
            return out.toString();
        } catch (Throwable t) {
            try { out.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return out.toString();
        }
    }

}
