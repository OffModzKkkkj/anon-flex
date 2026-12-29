// [MAHI68] ClassXlat — dex class -> java / smali through the device garlic binary, cached per dex entry.
package com.anon.flex;

import android.app.Activity;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

final class ClassXlat {
    private ClassXlat() {}

    private static final String GARLIC = "/data/adb/anon_phone/tools/bin/garlic";
    private static final int MAX_TEXT = 400 * 1024;
    // classes do Android (framework/APEX) não vivem nos dex do APK do app; o hook resolve em runtime
    private static final String[] FW_JARS = {
            "/system/framework/framework.jar",
            "/apex/com.android.art/javalib/core-oj.jar",
            "/apex/com.android.art/javalib/core-libart.jar",
            "/apex/com.android.art/javalib/apache-xml.jar",
            "/apex/com.android.art/javalib/bouncycastle.jar",
            "/apex/com.android.art/javalib/okhttp.jar"
    };

    private static boolean validEntry(String e) {
        if (e == null || !e.endsWith(".dex")) return false;
        return e.equals("classes.dex") || e.matches("classes[0-9]+\\.dex")
                || e.matches("fw_[A-Za-z0-9_]+\\.dex");
    }

    private static boolean validClass(String c) {
        return c != null && c.length() > 1 && c.length() < 240
                && c.matches("[A-Za-z_$][A-Za-z0-9_$.]*");
    }

    private static String shq(String s) {
        return "'" + (s == null ? "" : s.replace("'", "'\\''")) + "'";
    }

    private static byte[] readDex(File apk, String entry) throws Exception {
        ZipFile z = new ZipFile(apk);
        try {
            ZipEntry e = z.getEntry(entry);
            if (e == null) return null;
            InputStream in = z.getInputStream(e);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] b = new byte[65536];
            int n;
            while ((n = in.read(b)) > 0) bos.write(b, 0, n);
            in.close();
            return bos.toByteArray();
        } finally {
            try { z.close(); } catch (Throwable ignored) {}
        }
    }

    private static File findBySimple(File dir, String simple) {
        try {
            List<File> stack = new ArrayList<File>();
            stack.add(dir);
            int guard = 0;
            while (!stack.isEmpty() && guard++ < 500) {
                File d = stack.remove(stack.size() - 1);
                File[] kids = d.listFiles();
                if (kids == null) continue;
                for (File k : kids) {
                    if (k.isDirectory()) stack.add(k);
                    else if (simple.equals(k.getName())) return k;
                }
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static String readText(File f, int max) throws Exception {
        FileInputStream in = new FileInputStream(f);
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] b = new byte[16384];
            int n;
            while ((n = in.read(b)) > 0 && bos.size() < max) bos.write(b, 0, Math.min(n, max - bos.size()));
            return new String(bos.toByteArray(), "UTF-8");
        } finally {
            try { in.close(); } catch (Throwable ignored) {}
        }
    }

    private static long u32(byte[] d, int off) {
        if (d == null || off < 0 || off + 4 > d.length) return -1L;
        return ((long) (d[off] & 0xff))
                | (((long) (d[off + 1] & 0xff)) << 8)
                | (((long) (d[off + 2] & 0xff)) << 16)
                | (((long) (d[off + 3] & 0xff)) << 24);
    }

    private static boolean dexDefines(byte[] d, byte[] desc) {
        if (d == null || d.length < 112) return false;
        if (d[0] != 0x64 || d[1] != 0x65 || d[2] != 0x78 || d[3] != 0x0a) return false;
        long stringIdsSize = u32(d, 56);
        long stringIdsOff = u32(d, 60);
        long typeIdsSize = u32(d, 64);
        long typeIdsOff = u32(d, 68);
        long classDefsSize = u32(d, 96);
        long classDefsOff = u32(d, 100);
        long len = d.length;
        if (stringIdsSize < 0 || stringIdsOff < 0 || typeIdsSize < 0 || typeIdsOff < 0
                || classDefsSize < 0 || classDefsOff < 0) return false;
        if (classDefsSize > 0 && classDefsOff + classDefsSize * 32L > len) return false;
        if (typeIdsSize > 0 && typeIdsOff + typeIdsSize * 4L > len) return false;
        if (stringIdsSize > 0 && stringIdsOff + stringIdsSize * 4L > len) return false;
        for (long i = 0; i < classDefsSize; i++) {
            long classIdx = u32(d, (int) (classDefsOff + i * 32L));
            if (classIdx < 0 || classIdx >= typeIdsSize) continue;
            long descIdx = u32(d, (int) (typeIdsOff + classIdx * 4L));
            if (descIdx < 0 || descIdx >= stringIdsSize) continue;
            long strOff = u32(d, (int) (stringIdsOff + descIdx * 4L));
            if (strOff < 0 || strOff >= len) continue;
            long p = strOff;
            int guard = 0;
            boolean done = false;
            while (guard++ < 5 && p < len) {
                int b = d[(int) p] & 0xff;
                p++;
                if ((b & 0x80) == 0) { done = true; break; }
            }
            if (!done) continue;
            if (p + desc.length + 1 > len) continue;
            boolean hit = true;
            for (int j = 0; j < desc.length; j++) {
                if (d[(int) (p + j)] != desc[j]) { hit = false; break; }
            }
            if (hit && d[(int) (p + desc.length)] == 0) return true;
        }
        return false;
    }

    // localiza em qual classesN.dex a classe vive (descriptor Lfoo/Bar; em class_defs)
    private static String findEntryForClass(File wk, String cls) throws Exception {
        byte[] desc = ("L" + cls.replace('.', '/') + ";").getBytes("UTF-8");
        ZipFile z = new ZipFile(wk);
        try {
            List<String> names = new ArrayList<String>();
            Enumeration<? extends ZipEntry> en = z.entries();
            while (en.hasMoreElements()) {
                String n = en.nextElement().getName();
                if (n.equals("classes.dex") || n.matches("classes[0-9]+\\.dex")) names.add(n);
            }
            Collections.sort(names, new Comparator<String>() {
                public int compare(String x, String y) {
                    int ix = "classes.dex".equals(x) ? 1 : Integer.parseInt(x.substring(7, x.length() - 4));
                    int iy = "classes.dex".equals(y) ? 1 : Integer.parseInt(y.substring(7, y.length() - 4));
                    return ix - iy;
                }
            });
            for (int k = 0; k < names.size(); k++) {
                String n = names.get(k);
                byte[] data = readDex(wk, n);
                if (dexDefines(data, desc)) return n;
            }
        } finally {
            try { z.close(); } catch (Throwable ignored) {}
        }
        return "";
    }

    static String translate(Activity a, String pkg, String entry, String cls, boolean smali) {
        JSONObject out = new JSONObject();
        long t0 = System.currentTimeMillis();
        try {
            if (!ApkWork.validPkg(pkg)) { out.put("error", "pacote inválido"); return out.toString(); }
            if (entry != null) entry = entry.trim();
            if (!validClass(cls)) { out.put("error", "classe inválida"); return out.toString(); }
            File wk = ApkWork.workFile(a, pkg);
            if (!wk.isFile()) { out.put("error", "abra o APK primeiro"); return out.toString(); }

            // src = arquivo (APK ou jar do sistema) que contém o dex; dexName = entrada .dex dentro dele
            File src = wk;
            String dexName = null;
            String cacheEntry = null;
            if (entry != null && validEntry(entry)) {
                dexName = entry;
                cacheEntry = entry;
            } else {
                dexName = findEntryForClass(wk, cls);
                if (dexName.length() > 0) {
                    cacheEntry = dexName;
                } else {
                    for (String p : FW_JARS) {
                        File j = new File(p);
                        if (!j.isFile()) continue;
                        String de = findEntryForClass(j, cls);
                        if (de.length() > 0) {
                            src = j;
                            dexName = de;
                            cacheEntry = "fw_" + j.getName().replaceAll("[^A-Za-z0-9]", "_") + "_" + de;
                            break;
                        }
                    }
                    if (cacheEntry == null) {
                        out.put("error", "classe externa ao APK — não está nos dex do app; o hook resolve em runtime");
                        out.put("external", true);
                        return out.toString();
                    }
                    out.put("external", true);
                }
            }

            String lang = smali ? "smali" : "java";
            File root = new File(a.getFilesDir(), "xlat");
            if (!root.isDirectory()) root.mkdirs();
            // cache por pacote: classes.dex de apps diferentes tem o mesmo nome de entrada
            String ckey = cacheEntry.startsWith("fw_") ? cacheEntry : (pkg + "_" + cacheEntry);
            File dir = new File(root, ckey + "_" + lang);
            File marker = new File(dir, ".done");
            boolean cached = marker.isFile();

            if (!cached) {
                File dex = new File(root, "dex_" + ckey);
                File tmp = new File(root, "tmp_" + ckey + "_" + lang);
                byte[] data = readDex(src, dexName);
                if (data == null) { out.put("error", "dex ausente"); return out.toString(); }
                FileOutputStream fos = new FileOutputStream(dex);
                try { fos.write(data); } finally { try { fos.close(); } catch (Throwable ignored) {} }

                String cmd = "G=" + GARLIC + "; [ -x \"$G\" ] || G=$(command -v garlic 2>/dev/null); "
                        + "[ -n \"$G\" ] || { echo NOGARLIC; exit 9; }; "
                        + "rm -rf " + shq(tmp.getAbsolutePath()) + " " + shq(dir.getAbsolutePath()) + " " + shq(marker.getAbsolutePath()) + "; "
                        + "\"$G\" " + shq(dex.getAbsolutePath()) + (smali ? " -s" : "")
                        + " -o " + shq(tmp.getAbsolutePath()) + " -t 4 >/dev/null 2>&1; rc=$?; "
                        + "if [ -d " + shq(tmp.getAbsolutePath()) + " ]; then rm -rf " + shq(dir.getAbsolutePath())
                        + "; mv " + shq(tmp.getAbsolutePath()) + " " + shq(dir.getAbsolutePath())
                        + " && touch " + shq(marker.getAbsolutePath())
                        + " && chmod -R a+rX " + shq(dir.getAbsolutePath()) + "; fi; echo rc=$rc";
                Payload.Result r = Payload.sh(cmd, 120);
                dex.delete();
                if (!marker.isFile() && (r.out == null || r.out.indexOf("rc=0") < 0)) {
                    out.put("error", "garlic falhou (" + (r.out == null ? "" : r.out.trim()) + " "
                            + (r.err == null ? "" : r.err.trim()) + ")");
                    return out.toString();
                }
            }

            String ext = smali ? ".smali" : ".java";
            File f = new File(dir, cls.replace('.', '/') + ext);
            if (!f.isFile()) f = findBySimple(dir, cls.substring(cls.lastIndexOf('.') + 1) + ext);
            if (f == null || !f.isFile()) {
                out.put("error", "classe não encontrada no resultado do garlic");
                return out.toString();
            }
            String text = readText(f, MAX_TEXT);
            out.put("ok", true);
            out.put("cls", cls);
            out.put("entry", cacheEntry);
            out.put("lang", lang);
            out.put("cached", cached);
            out.put("ms", System.currentTimeMillis() - t0);
            out.put("text", text);
            out.put("truncated", text.length() >= MAX_TEXT);
            return out.toString();
        } catch (Throwable t) {
            try { out.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return out.toString();
        }
    }
}
