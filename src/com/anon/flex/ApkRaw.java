// [MAHI68] ApkRaw — edição crua do APK: escrever binário base64, find/replace em bytes,
// busca em todas as entradas e troca de strings em massa nas dex.
package com.anon.flex;

import android.app.Activity;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

final class ApkRaw {
    private ApkRaw() {}

    private static final int SCAN_CAP = 16 * 1024 * 1024;

    private static String validEntry(String n) {
        if (n == null) return null;
        n = n.trim();
        if (n.length() == 0 || n.length() > 300 || n.startsWith("/") || n.contains("..")) return null;
        return n;
    }

    private static String shq(String s) {
        return "'" + (s == null ? "" : s.replace("'", "'\\''")) + "'";
    }

    static byte[] decode(String s, String enc) throws Exception {
        String e = enc == null ? "utf8" : enc.trim().toLowerCase(Locale.US);
        if (s == null) s = "";
        if ("hex".equals(e)) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                if (c == ' ' || c == '\n' || c == '\r' || c == '\t' || c == ':' || c == ',' || c == '-') continue;
                if (c == 'x' || c == 'X') { if (sb.length() > 0 && sb.charAt(sb.length() - 1) == '0') sb.setLength(sb.length() - 1); continue; }
                sb.append(c);
            }
            if ((sb.length() & 1) != 0) throw new Exception("hex com quantidade ímpar de dígitos");
            byte[] out = new byte[sb.length() / 2];
            for (int i = 0; i < out.length; i++) {
                int hi = Character.digit(sb.charAt(i * 2), 16);
                int lo = Character.digit(sb.charAt(i * 2 + 1), 16);
                if (hi < 0 || lo < 0) throw new Exception("hex inválido em " + (i * 2));
                out[i] = (byte) ((hi << 4) | lo);
            }
            return out;
        }
        if ("b64".equals(e) || "base64".equals(e)) return Base64.decode(s, Base64.DEFAULT);
        if ("utf16le".equals(e) || "utf16".equals(e)) return s.getBytes("UTF-16LE");
        return s.getBytes("UTF-8");
    }

    private static byte[] readEntry(File zip, String name, int cap) throws Exception {
        ZipFile z = new ZipFile(zip);
        try {
            ZipEntry e = z.getEntry(name);
            if (e == null) return null;
            InputStream in = z.getInputStream(e);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[32768];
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

    private static int find(byte[] hay, byte[] needle, int from) {
        if (needle == null || needle.length == 0 || from >= hay.length) return -1;
        outer:
        for (int i = from; i <= hay.length - needle.length; i++) {
            for (int k = 0; k < needle.length; k++) if (hay[i + k] != needle[k]) continue outer;
            return i;
        }
        return -1;
    }

    private static boolean strictEntry(String en) {
        String n = en.toLowerCase(Locale.US);
        return n.endsWith(".dex") || n.equals("resources.arsc") || n.endsWith(".so") || n.equals("androidmanifest.xml");
    }

    static String writeBinary(Activity a, String pkg, String name, String b64) {
        JSONObject out = new JSONObject();
        try {
            if (!ApkWork.validPkg(pkg)) { out.put("error", "pacote inválido"); return out.toString(); }
            String en = validEntry(name);
            if (en == null) { out.put("error", "entrada inválida"); return out.toString(); }
            File wk = ApkWork.workFile(a, pkg);
            if (!wk.isFile()) { out.put("error", "abra o APK primeiro"); return out.toString(); }
            byte[] data = Base64.decode(b64 == null ? "" : b64, Base64.DEFAULT);
            if (data.length > 96 * 1024 * 1024) { out.put("error", "dados grandes demais (>96MB)"); return out.toString(); }
            boolean existed;
            ZipFile z = new ZipFile(wk);
            try { existed = z.getEntry(en) != null; } finally { try { z.close(); } catch (Throwable ignored) {} }
            ApkWork.rewriteZip(wk, wk, en, data, false, false);
            out.put("ok", true);
            out.put("name", en);
            out.put("size", data.length);
            out.put("created", !existed);
            return out.toString();
        } catch (Throwable t) {
            try { out.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return out.toString();
        }
    }

    static String patch(Activity a, String pkg, String name, String findS, String replS, String enc) {
        JSONObject out = new JSONObject();
        try {
            if (!ApkWork.validPkg(pkg)) { out.put("error", "pacote inválido"); return out.toString(); }
            String en = validEntry(name);
            if (en == null) { out.put("error", "entrada inválida"); return out.toString(); }
            File wk = ApkWork.workFile(a, pkg);
            if (!wk.isFile()) { out.put("error", "abra o APK primeiro"); return out.toString(); }
            byte[] findB = decode(findS, enc);
            byte[] replB = decode(replS, enc);
            if (findB.length == 0) { out.put("error", "padrão de busca vazio"); return out.toString(); }
            if (strictEntry(en) && findB.length != replB.length) {
                out.put("error", "entrada estruturada (" + en + ") exige substituição do mesmo tamanho: " + findB.length + " != " + replB.length);
                return out.toString();
            }
            byte[] data = readEntry(wk, en, 96 * 1024 * 1024);
            if (data == null) { out.put("error", "entrada não encontrada: " + en); return out.toString(); }
            ByteArrayOutputStream bos = new ByteArrayOutputStream(data.length + 1024);
            int hits = 0, pos = 0;
            while (true) {
                int at = find(data, findB, pos);
                if (at < 0) break;
                bos.write(data, pos, at - pos);
                bos.write(replB);
                pos = at + findB.length;
                hits++;
            }
            if (hits == 0) { out.put("error", "padrão não encontrado em " + en); return out.toString(); }
            bos.write(data, pos, data.length - pos);
            byte[] patched = bos.toByteArray();
            ApkWork.rewriteZip(wk, wk, en, patched, false, false);
            out.put("ok", true);
            out.put("name", en);
            out.put("hits", hits);
            out.put("size", patched.length);
            out.put("delta", patched.length - data.length);
            return out.toString();
        } catch (Throwable t) {
            try { out.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return out.toString();
        }
    }

    static String search(Activity a, String pkg, String query, String enc) {
        JSONObject out = new JSONObject();
        try {
            if (!ApkWork.validPkg(pkg)) { out.put("error", "pacote inválido"); return out.toString(); }
            File wk = ApkWork.workFile(a, pkg);
            if (!wk.isFile()) { out.put("error", "abra o APK primeiro"); return out.toString(); }
            byte[] needle = decode(query, enc);
            if (needle.length == 0) { out.put("error", "busca vazia"); return out.toString(); }
            JSONArray hits = new JSONArray();
            int scanned = 0;
            long scannedBytes = 0;
            ZipFile z = new ZipFile(wk);
            try {
                Enumeration<? extends ZipEntry> en = z.entries();
                while (en.hasMoreElements() && hits.length() < 80) {
                    ZipEntry e = en.nextElement();
                    if (e.isDirectory()) continue;
                    if (e.getSize() > SCAN_CAP) continue;
                    scanned++;
                    InputStream in = z.getInputStream(e);
                    ByteArrayOutputStream bos = new ByteArrayOutputStream();
                    byte[] buf = new byte[32768];
                    int n;
                    while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
                    in.close();
                    byte[] data = bos.toByteArray();
                    scannedBytes += data.length;
                    if (scannedBytes > 400L * 1024 * 1024) break;
                    int pos = 0, cnt = 0, first = -1;
                    while (true) {
                        int at = find(data, needle, pos);
                        if (at < 0) break;
                        if (first < 0) first = at;
                        cnt++;
                        pos = at + needle.length;
                    }
                    if (cnt == 0) continue;
                    JSONObject h = new JSONObject();
                    h.put("name", e.getName());
                    h.put("count", cnt);
                    h.put("size", e.getSize());
                    String snip = "";
                    if (first >= 0) {
                        int s0 = Math.max(0, first - 24), s1 = Math.min(data.length, first + needle.length + 40);
                        StringBuilder sb = new StringBuilder();
                        for (int i = s0; i < s1; i++) {
                            int b = data[i] & 0xff;
                            sb.append(b >= 32 && b < 127 ? (char) b : '.');
                        }
                        snip = sb.toString();
                    }
                    h.put("snippet", snip);
                    hits.put(h);
                }
            } finally {
                try { z.close(); } catch (Throwable ignored) {}
            }
            out.put("ok", true);
            out.put("pkg", pkg);
            out.put("query", query);
            out.put("enc", enc == null ? "utf8" : enc);
            out.put("scanned", scanned);
            out.put("hits", hits);
            return out.toString();
        } catch (Throwable t) {
            try { out.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return out.toString();
        }
    }

    static String dexReplaceAll(Activity a, String pkg, String from, String to) {
        JSONObject out = new JSONObject();
        try {
            if (!ApkWork.validPkg(pkg)) { out.put("error", "pacote inválido"); return out.toString(); }
            File wk = ApkWork.workFile(a, pkg);
            if (!wk.isFile()) { out.put("error", "abra o APK primeiro"); return out.toString(); }
            if (from == null || from.length() == 0) { out.put("error", "string de busca vazia"); return out.toString(); }
            List<String> dexNames = new ArrayList<String>();
            ZipFile z = new ZipFile(wk);
            try {
                Enumeration<? extends ZipEntry> en = z.entries();
                while (en.hasMoreElements()) {
                    ZipEntry e = en.nextElement();
                    String n = e.getName();
                    if (!e.isDirectory() && n.startsWith("classes") && n.endsWith(".dex")) dexNames.add(n);
                }
            } finally { try { z.close(); } catch (Throwable ignored) {} }
            JSONArray changed = new JSONArray();
            String lastErr = null;
            for (String dn : dexNames) {
                byte[] dex = readEntry(wk, dn, 96 * 1024 * 1024);
                if (dex == null) continue;
                try {
                    byte[] patched = DexPatch.replaceString(dex, from, to);
                    ApkWork.rewriteZip(wk, wk, dn, patched, false, false);
                    changed.put(dn);
                } catch (Throwable t) {
                    String m = String.valueOf(t.getMessage());
                    if (!m.contains("não encontrada")) lastErr = dn + ": " + m;
                }
            }
            if (changed.length() == 0) {
                out.put("error", lastErr != null ? lastErr : ("string não encontrada nas dex: '" + from + "'"));
                return out.toString();
            }
            out.put("ok", true);
            out.put("pkg", pkg);
            out.put("from", from);
            out.put("to", to);
            out.put("replaced", changed);
            return out.toString();
        } catch (Throwable t) {
            try { out.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return out.toString();
        }
    }
}
