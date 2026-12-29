// [MAHI68] DexClasses — pure-Java DEX class list (no hidden API) + reflection details.
package com.anon.flex;

import android.app.Activity;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

final class DexClasses {
    private DexClasses() {}

    private static volatile List<String> sCache = null;

    private static String typeName(Class<?> t) {
        if (t == null) return "?";
        if (t.isArray()) return typeName(t.getComponentType()) + "[]";
        return t.getName();
    }

    private static String readString(ByteBuffer buf, int stringIdsOff, int idx) {
        int size = buf.limit();
        int strIdxOff = stringIdsOff + idx * 4;
        if (strIdxOff < 0 || strIdxOff + 4 > size) return null;
        int dataOff = buf.getInt(strIdxOff);
        if (dataOff < 0 || dataOff >= size) return null;
        int p = dataOff;
        // uleb128 utf16 size
        int shift = 0;
        while (p < size) {
            int b = buf.get(p++) & 0xff;
            if ((b & 0x80) == 0) break;
            shift += 7;
            if (shift > 28) return null;
        }
        ByteArrayOutputStream bos = new ByteArrayOutputStream(64);
        while (p < size) {
            int b = buf.get(p++) & 0xff;
            if (b == 0) break;
            bos.write(b);
        }
        try {
            return new String(bos.toByteArray(), "UTF-8");
        } catch (Throwable t) {
            return null;
        }
    }

    private static void parseDex(byte[] data, List<String> out) {
        try {
            if (data.length < 0x70) return;
            if (data[0] != 'd' || data[1] != 'e' || data[2] != 'x' || data[3] != '\n') return;
            ByteBuffer buf = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
            int stringIdsSize = buf.getInt(0x38);
            int stringIdsOff = buf.getInt(0x3C);
            int typeIdsSize = buf.getInt(0x40);
            int typeIdsOff = buf.getInt(0x44);
            int classDefsSize = buf.getInt(0x60);
            int classDefsOff = buf.getInt(0x64);
            if (stringIdsSize < 0 || typeIdsSize < 0 || classDefsSize < 0) return;
            if (stringIdsOff < 0 || typeIdsOff < 0 || classDefsOff < 0) return;
            if ((long) stringIdsOff + (long) stringIdsSize * 4 > data.length) return;
            if ((long) typeIdsOff + (long) typeIdsSize * 4 > data.length) return;
            if ((long) classDefsOff + (long) classDefsSize * 32 > data.length) return;
            for (int i = 0; i < classDefsSize; i++) {
                int classIdx = buf.getInt(classDefsOff + i * 32);
                if (classIdx < 0 || classIdx >= typeIdsSize) continue;
                int descStrIdx = buf.getInt(typeIdsOff + classIdx * 4);
                if (descStrIdx < 0 || descStrIdx >= stringIdsSize) continue;
                String desc = readString(buf, stringIdsOff, descStrIdx);
                if (desc == null) continue;
                if (desc.startsWith("L") && desc.endsWith(";") && desc.length() > 2) {
                    String name = desc.substring(1, desc.length() - 1).replace('/', '.');
                    out.add(name);
                }
            }
        } catch (Throwable ignored) {}
    }

    private static void readApk(String path, List<String> out) {
        ZipFile z = null;
        try {
            z = new ZipFile(path);
            Enumeration<? extends ZipEntry> en = z.entries();
            while (en.hasMoreElements()) {
                ZipEntry e = en.nextElement();
                String n = e.getName();
                if (n.equals("classes.dex") || (n.startsWith("classes") && n.endsWith(".dex"))) {
                    InputStream in = z.getInputStream(e);
                    ByteArrayOutputStream bos = new ByteArrayOutputStream((int) Math.max(1024, Math.min(e.getSize(), 8 * 1024 * 1024)));
                    byte[] buf = new byte[16384];
                    int r;
                    while ((r = in.read(buf)) > 0) bos.write(buf, 0, r);
                    in.close();
                    parseDex(bos.toByteArray(), out);
                }
            }
        } catch (Throwable ignored) {
        } finally {
            try {
                if (z != null) z.close();
            } catch (Throwable ignored) {}
        }
    }

    static int dexClassCount(byte[] data) {
        if (data == null || data.length < 0x70) return 0;
        try {
            ByteBuffer buf = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
            return buf.getInt(0x60);
        } catch (Throwable t) { return 0; }
    }

    static List<String> dexClasses(byte[] data) {
        List<String> out = new ArrayList<String>();
        parseDex(data, out);
        return out;
    }

    static String fileSearch(java.io.File apk, String query) {
        try {
            List<String> all = new ArrayList<String>();
            readApk(apk.getAbsolutePath(), all);
            Collections.sort(all);
            String q = query == null ? "" : query.trim().toLowerCase(Locale.US);
            JSONObject out = new JSONObject();
            out.put("total", all.size());
            JSONArray arr = new JSONArray();
            int matched = 0;
            for (String n : all) {
                if (q.length() >= 2 && !n.toLowerCase(Locale.US).contains(q)) continue;
                matched++;
                if (arr.length() < 400) arr.put(n);
            }
            out.put("matched", matched);
            out.put("classes", arr);
            out.put("truncated", matched > arr.length());
            return out.toString();
        } catch (Throwable t) {
            try {
                return new JSONObject().put("error", String.valueOf(t)).toString();
            } catch (Throwable ignored) {
                return "{\"error\":\"class search failed\"}";
            }
        }
    }

    static synchronized List<String> list(Activity a) {
        if (sCache != null) return sCache;
        List<String> out = new ArrayList<String>();
        try {
            PackageInfo pi = a.getPackageManager().getPackageInfo(a.getPackageName(), 0);
            ApplicationInfo ai = pi.applicationInfo;
            if (ai.sourceDir != null) readApk(ai.sourceDir, out);
            if (ai.splitSourceDirs != null) {
                for (String s : ai.splitSourceDirs) {
                    if (s != null) readApk(s, out);
                }
            }
        } catch (Throwable ignored) {}
        Collections.sort(out);
        sCache = out;
        return out;
    }

    static String search(Activity a, String query) {
        try {
            List<String> all = list(a);
            String q = query == null ? "" : query.trim().toLowerCase(Locale.US);
            JSONObject out = new JSONObject();
            out.put("total", all.size());
            JSONArray arr = new JSONArray();
            int matched = 0;
            if (q.length() >= 2) {
                for (String n : all) {
                    if (n.toLowerCase(Locale.US).contains(q)) {
                        matched++;
                        if (arr.length() < 300) arr.put(n);
                    }
                }
            }
            out.put("matched", matched);
            out.put("classes", arr);
            out.put("truncated", matched > arr.length());
            return out.toString();
        } catch (Throwable t) {
            try {
                return new JSONObject().put("error", String.valueOf(t)).toString();
            } catch (Throwable ignored) {
                return "{\"error\":\"class search failed\"}";
            }
        }
    }

    static String detail(Activity a, String name) {
        try {
            if (name == null || name.length() == 0) return "{\"error\":\"empty class\"}";
            ClassLoader cl = a.getClassLoader();
            if (cl == null) cl = Thread.currentThread().getContextClassLoader();
            Class<?> c = Class.forName(name, false, cl);
            JSONObject out = new JSONObject();
            out.put("name", c.getName());
            Class<?> sup = c.getSuperclass();
            out.put("super", sup == null ? "null" : sup.getName());
            JSONArray ifs = new JSONArray();
            Class<?>[] itf = c.getInterfaces();
            if (itf != null) for (Class<?> i : itf) ifs.put(i.getName());
            out.put("interfaces", ifs);
            out.put("modifiers", Modifier.toString(c.getModifiers()));
            out.put("enum", c.isEnum());
            out.put("interface", c.isInterface());

            JSONArray fields = new JSONArray();
            try {
                for (Field f : c.getDeclaredFields()) {
                    if (f.isSynthetic() || fields.length() >= 250) continue;
                    JSONObject fo = new JSONObject();
                    fo.put("name", f.getName());
                    fo.put("type", typeName(f.getType()));
                    fo.put("mods", Modifier.toString(f.getModifiers()));
                    fields.put(fo);
                }
            } catch (Throwable ignored) {}
            out.put("fields", fields);

            JSONArray methods = new JSONArray();
            try {
                for (Method m : c.getDeclaredMethods()) {
                    if (m.isSynthetic() || methods.length() >= 500) continue;
                    JSONObject mo = new JSONObject();
                    mo.put("name", m.getName());
                    mo.put("ret", typeName(m.getReturnType()));
                    mo.put("mods", Modifier.toString(m.getModifiers()));
                    JSONArray ps = new JSONArray();
                    Class<?>[] pt = m.getParameterTypes();
                    if (pt != null) for (Class<?> p : pt) ps.put(typeName(p));
                    mo.put("params", ps);
                    methods.put(mo);
                }
                for (Constructor<?> ctor : c.getDeclaredConstructors()) {
                    if (ctor.isSynthetic() || methods.length() >= 520) continue;
                    JSONObject mo = new JSONObject();
                    mo.put("name", "<init>");
                    mo.put("ret", c.getName());
                    mo.put("mods", Modifier.toString(ctor.getModifiers()));
                    JSONArray ps = new JSONArray();
                    Class<?>[] pt = ctor.getParameterTypes();
                    if (pt != null) for (Class<?> p : pt) ps.put(typeName(p));
                    mo.put("params", ps);
                    methods.put(mo);
                }
            } catch (Throwable ignored) {}
            out.put("methods", methods);
            return out.toString();
        } catch (Throwable t) {
            try {
                return new JSONObject().put("error", String.valueOf(t)).toString();
            } catch (Throwable ignored) {
                return "{\"error\":\"class detail failed\"}";
            }
        }
    }
}
