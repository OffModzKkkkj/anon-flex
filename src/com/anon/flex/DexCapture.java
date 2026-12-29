// [MAHI68] DexCapture — captura DEX no carregamento via hooks Xposed (in-process).
// Inspirado em: BlackDex/newBlackDex (hook dump + active call), clsdumper (classloader/dexfile hooks),
// FRIDA-DEXDump (magic/headers) e Mod-Menu/Lwb (scanner/freezer). Sem NDK, Java puro.
package com.anon.flex;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

final class DexCapture {
    private DexCapture() {}

    private static final String TAG = "AnonFlex/DexCapture";
    private static final int MAX_FILES = 64;
    private static final long MAX_BYTES = 128L * 1024L * 1024L;
    private static final int MAX_DEX_BYTES = 64 * 1024 * 1024;

    private static final Set<String> sSeen = Collections.newSetFromMap(
            new java.util.concurrent.ConcurrentHashMap<String, Boolean>());
    private static final Object sLock = new Object();
    private static int sCount = 0;
    private static long sBytes = 0;
    private static volatile String sDir = null;
    private static volatile boolean sInstalled = false;

    // aceita "dex\n0xx\0" e CompactDex "cdex001\0"
    static boolean isDex(byte[] d, int len) {
        if (d == null || len < 8 || d.length < 8) return false;
        if (d[0] == 'd' && d[1] == 'e' && d[2] == 'x' && d[3] == '\n') {
            return d[4] == '0' && d[7] == 0;
        }
        return d[0] == 'c' && d[1] == 'd' && d[2] == 'e' && d[3] == 'x'
                && d[4] == '0' && d[5] == '0' && d[6] == '1' && d[7] == 0;
    }

    static String sha256(byte[] data) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] h = md.digest(data);
            StringBuilder sb = new StringBuilder(h.length * 2);
            for (int i = 0; i < h.length; i++) sb.append(String.format(Locale.US, "%02x", h[i] & 0xff));
            return sb.toString();
        } catch (Throwable t) {
            return "";
        }
    }

    // salva bytes de um dex/cdex em dirPath com dedupe por sha256 (e por arquivo ja existente)
    static JSONObject saveBytes(String dirPath, byte[] data, String source) {
        JSONObject out = new JSONObject();
        try {
            if (data == null || data.length < 8 || data.length > MAX_DEX_BYTES) {
                out.put("ok", false);
                out.put("error", "tamanho invalido");
                return out;
            }
            if (!isDex(data, data.length)) {
                out.put("ok", false);
                out.put("error", "magic invalido");
                return out;
            }
            String sha = sha256(data);
            if (sha.length() < 12) {
                out.put("ok", false);
                out.put("error", "sha falhou");
                return out;
            }
            String fn = "cap_" + sha.substring(0, 12) + "_" + data.length + ".dex";
            synchronized (sLock) {
                File dir = new File(dirPath == null || dirPath.length() == 0 ? "." : dirPath);
                File f = new File(dir, fn);
                if (sSeen.contains(sha) || f.exists()) {
                    sSeen.add(sha);
                    out.put("ok", true);
                    out.put("dedup", true);
                    out.put("name", fn);
                    out.put("path", f.getAbsolutePath());
                    out.put("size", data.length);
                    out.put("sha256", sha);
                    out.put("source", source == null ? "" : source);
                    return out;
                }
                if (sCount >= MAX_FILES || sBytes + data.length > MAX_BYTES) {
                    out.put("ok", false);
                    out.put("error", "limite de captura");
                    return out;
                }
                if (!dir.exists() && !dir.mkdirs()) {
                    out.put("ok", false);
                    out.put("error", "nao cria dir");
                    return out;
                }
                FileOutputStream fo = new FileOutputStream(f);
                try { fo.write(data); } finally { fo.close(); }
                sSeen.add(sha);
                sCount++;
                sBytes += data.length;
                out.put("ok", true);
                out.put("dedup", false);
                out.put("name", fn);
                out.put("path", f.getAbsolutePath());
                out.put("size", data.length);
                out.put("sha256", sha);
                out.put("source", source == null ? "" : source);
                return out;
            }
        } catch (Throwable t) {
            try { out.put("ok", false); out.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return out;
        }
    }

    // captura o conteudo de um ByteBuffer sem consumir o original (duplicate)
    static JSONObject captureBuffer(ByteBuffer buf, String source) {
        try {
            if (buf == null || sDir == null) return null;
            ByteBuffer dup = buf.duplicate();
            int len = dup.remaining();
            if (len < 8 || len > MAX_DEX_BYTES) return null;
            byte[] data = new byte[len];
            dup.get(data);
            if (!isDex(data, len)) return null;
            return saveBytes(sDir, data, source);
        } catch (Throwable t) {
            return null;
        }
    }

    private static void captureFile(String path, String source) {
        try {
            if (path == null || sDir == null) return;
            int bang = path.indexOf('!');
            String p = bang > 0 ? path.substring(0, bang) : path;
            if (!p.endsWith(".dex")) return;
            // ignora dex do sistema/boot
            if (p.startsWith("/system/") || p.startsWith("/apex/")
                    || p.startsWith("/data/dalvik-cache/") || p.startsWith("/data/misc/apexdata/")) return;
            File f = new File(p);
            if (!f.isFile()) return;
            long fl = f.length();
            if (fl < 8 || fl > MAX_DEX_BYTES) return;
            byte[] data = new byte[(int) fl];
            FileInputStream in = new FileInputStream(f);
            try {
                int off = 0;
                while (off < data.length) {
                    int r = in.read(data, off, data.length - off);
                    if (r <= 0) break;
                    off += r;
                }
            } finally { in.close(); }
            if (!isDex(data, data.length)) return;
            JSONObject r = saveBytes(sDir, data, source);
            if (r != null && r.optBoolean("ok") && !r.optBoolean("dedup")) {
                XposedBridge.log(TAG + ": " + r.optString("name") + " (" + source + ")");
            }
        } catch (Throwable ignored) {}
    }

    private static void logSave(JSONObject r, String src) {
        if (r != null && r.optBoolean("ok") && !r.optBoolean("dedup")) {
            try { XposedBridge.log(TAG + ": " + r.optString("name") + " via " + src); } catch (Throwable ignored) {}
        }
    }

    // instala os hooks no processo alvo (chamado pelo FlexEntry por pacote)
    static void install(ClassLoader cl, String dataDir, String pkg) {
        if (sInstalled || dataDir == null || dataDir.length() == 0) return;
        synchronized (DexCapture.class) {
            if (sInstalled) return;
            sDir = new File(dataDir, "files/dexdump").getAbsolutePath();
            sInstalled = true;
        }
        try {
            Class<?> imcl = XposedHelpers.findClass("dalvik.system.InMemoryDexClassLoader", cl);
            XposedBridge.hookAllConstructors(imcl, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        if (param == null || param.args == null) return;
                        for (int i = 0; i < param.args.length; i++) {
                            Object a = param.args[i];
                            if (a instanceof ByteBuffer) {
                                logSave(captureBuffer((ByteBuffer) a, "InMemoryDexClassLoader"), "InMemoryDexClassLoader");
                            } else if (a instanceof ByteBuffer[]) {
                                ByteBuffer[] arr = (ByteBuffer[]) a;
                                if (arr != null) {
                                    for (int j = 0; j < arr.length; j++) {
                                        logSave(captureBuffer(arr[j], "InMemoryDexClassLoader"), "InMemoryDexClassLoader");
                                    }
                                }
                            }
                        }
                    } catch (Throwable t) {
                        try { XposedBridge.log(TAG + ": buffer hook " + t); } catch (Throwable ignored) {}
                    }
                }
            });
        } catch (Throwable t) {
            try { XposedBridge.log(TAG + ": hook InMemoryDexClassLoader falhou " + t); } catch (Throwable ignored) {}
        }
        try {
            Class<?> dexFile = XposedHelpers.findClass("dalvik.system.DexFile", cl);
            XposedBridge.hookAllMethods(dexFile, "loadDex", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        if (param != null && param.args != null && param.args.length > 0
                                && param.args[0] instanceof String) {
                            captureFile((String) param.args[0], "DexFile.loadDex");
                        }
                    } catch (Throwable ignored) {}
                }
            });
            XposedBridge.hookAllConstructors(dexFile, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        if (param == null || param.args == null || param.args.length == 0) return;
                        Object a = param.args[0];
                        if (a instanceof String) captureFile((String) a, "DexFile.<init>");
                        else if (a instanceof File) captureFile(((File) a).getAbsolutePath(), "DexFile.<init>");
                    } catch (Throwable ignored) {}
                }
            });
        } catch (Throwable t) {
            try { XposedBridge.log(TAG + ": hook DexFile falhou " + t); } catch (Throwable ignored) {}
        }
    }

    // extrai nomes de classes (descritores L...;) de um dex padrao via class_defs
    static List<String> classNames(byte[] dex, int max) {
        List<String> out = new ArrayList<String>();
        try {
            if (dex == null || dex.length < 0x70 || !(dex[0] == 'd' && dex[1] == 'e' && dex[2] == 'x' && dex[3] == '\n')) {
                return out;
            }
            ByteBuffer b = ByteBuffer.wrap(dex).order(ByteOrder.LITTLE_ENDIAN);
            int classDefsSize = b.getInt(0x60);
            int classDefsOff = b.getInt(0x64);
            int typeIdsOff = b.getInt(0x44);
            int stringIdsOff = b.getInt(0x3c);
            if (classDefsSize < 0 || classDefsSize > 200000) return out;
            for (int i = 0; i < classDefsSize && out.size() < max; i++) {
                int cdOff = classDefsOff + i * 32;
                if (cdOff < 0 || cdOff + 4 > dex.length) break;
                int classIdx = b.getInt(cdOff);
                int typeOff = typeIdsOff + classIdx * 4;
                if (typeOff < 0 || typeOff + 4 > dex.length) continue;
                int descIdx = b.getInt(typeOff);
                int strOff = stringIdsOff + descIdx * 4;
                if (strOff < 0 || strOff + 4 > dex.length) continue;
                int dataOff = b.getInt(strOff);
                if (dataOff <= 0 || dataOff >= dex.length) continue;
                int p = dataOff;
                int shift = 0;
                while (p < dex.length && shift < 35) {
                    int v = dex[p++] & 0xff;
                    shift += 7;
                    if ((v & 0x80) == 0) break;
                }
                int start = p;
                while (p < dex.length && dex[p] != 0) p++;
                if (p <= start) continue;
                String desc = new String(dex, start, p - start, "UTF-8");
                if (desc.length() > 2 && desc.charAt(0) == 'L' && desc.charAt(desc.length() - 1) == ';') {
                    out.add(desc.substring(1, desc.length() - 1).replace('/', '.'));
                }
            }
        } catch (Throwable ignored) {}
        return out;
    }

    private static byte[] readAll(File f) {
        try {
            long fl = f.length();
            if (fl < 8 || fl > MAX_DEX_BYTES) return null;
            byte[] data = new byte[(int) fl];
            FileInputStream in = new FileInputStream(f);
            try {
                int off = 0;
                while (off < data.length) {
                    int r = in.read(data, off, data.length - off);
                    if (r <= 0) break;
                    off += r;
                }
            } finally { in.close(); }
            return data;
        } catch (Throwable t) {
            return null;
        }
    }

    // lista cap_*.dex e dex_*.dex do diretorio (nome, tamanho, mtime) em JSON
    static String statusJson(File dir) {
        JSONObject out = new JSONObject();
        try {
            org.json.JSONArray files = new org.json.JSONArray();
            File[] list = dir == null ? null : dir.listFiles();
            int count = 0;
            if (list != null) {
                java.util.Arrays.sort(list, new java.util.Comparator<File>() {
                    public int compare(File x, File y) {
                        long mx = x.lastModified(), my = y.lastModified();
                        return mx < my ? 1 : (mx > my ? -1 : 0);
                    }
                });
                for (int i = 0; i < list.length; i++) {
                    File f = list[i];
                    if (f == null || !f.isFile()) continue;
                    String n = f.getName();
                    if (!n.endsWith(".dex")) continue;
                    if (!(n.startsWith("cap_") || n.startsWith("dex_"))) continue;
                    JSONObject it = new JSONObject();
                    it.put("name", n);
                    it.put("size", f.length());
                    it.put("mtime", f.lastModified());
                    files.put(it);
                    count++;
                }
            }
            out.put("ok", true);
            out.put("dir", dir == null ? "" : dir.getAbsolutePath());
            out.put("count", count);
            out.put("files", files);
        } catch (Throwable t) {
            try { out.put("ok", false); out.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
        }
        return out.toString();
    }

    // active call em todos os dex capturados/despejados no diretorio (cap 32 arquivos)
    static JSONObject activeCallDir(ClassLoader cl, File dir) {
        JSONObject out = new JSONObject();
        long t0 = System.nanoTime();
        try {
            org.json.JSONArray items = new org.json.JSONArray();
            int total = 0, loaded = 0, failed = 0, files = 0;
            File[] list = dir == null ? null : dir.listFiles();
            if (list != null) {
                for (int i = 0; i < list.length; i++) {
                    File f = list[i];
                    if (f == null || !f.isFile()) continue;
                    String n = f.getName();
                    if (!n.endsWith(".dex")) continue;
                    if (!(n.startsWith("cap_") || n.startsWith("dex_"))) continue;
                    if (files >= 32) break;
                    byte[] data = readAll(f);
                    if (data == null || !isDex(data, data.length)) continue;
                    JSONObject r = activeCall(cl, data);
                    JSONObject it = new JSONObject();
                    it.put("name", n);
                    it.put("total", r.optInt("total"));
                    it.put("loaded", r.optInt("loaded"));
                    it.put("failed", r.optInt("failed"));
                    items.put(it);
                    total += r.optInt("total");
                    loaded += r.optInt("loaded");
                    failed += r.optInt("failed");
                    files++;
                }
            }
            out.put("ok", true);
            out.put("files", files);
            out.put("total", total);
            out.put("loaded", loaded);
            out.put("failed", failed);
            out.put("ms", (System.nanoTime() - t0) / 1000000L);
            out.put("items", items);
        } catch (Throwable t) {
            try { out.put("ok", false); out.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
        }
        return out;
    }

    // "active call": carrega todas as classes do dex no ClassLoader alvo para forcar
    // shells de extracao a restaurar code items antes de um dump
    static JSONObject activeCall(ClassLoader cl, byte[] dex) {
        JSONObject out = new JSONObject();
        long t0 = System.nanoTime();
        try {
            List<String> names = classNames(dex, 5000);
            int loaded = 0, failed = 0;
            if (cl != null) {
                for (int i = 0; i < names.size(); i++) {
                    try {
                        cl.loadClass(names.get(i));
                        loaded++;
                    } catch (Throwable t) {
                        failed++;
                    }
                }
            }
            out.put("ok", true);
            out.put("total", names.size());
            out.put("loaded", loaded);
            out.put("failed", failed);
            out.put("ms", (System.nanoTime() - t0) / 1000000L);
        } catch (Throwable t) {
            try { out.put("ok", false); out.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
        }
        return out;
    }
}
