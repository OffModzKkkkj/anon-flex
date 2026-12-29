// [MAHI68] Axml — compact Android binary XML patcher (set/add attributes in place, no aapt2).
package com.anon.flex;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

final class Axml {
    private Axml() {}

    private static final int RES_STRING_POOL = 0x0001;
    private static final int RES_RESOURCE_MAP = 0x0180;
    private static final int RES_START_ELEMENT = 0x0102;
    static final String ANDROID_NS = "http://schemas.android.com/apk/res/android";

    static final Map<String, Integer> ATTR_IDS = new HashMap<String, Integer>();
    static {
        ATTR_IDS.put("theme", 0x01010000);
        ATTR_IDS.put("label", 0x01010001);
        ATTR_IDS.put("icon", 0x01010002);
        ATTR_IDS.put("name", 0x01010003);
        ATTR_IDS.put("permission", 0x01010006);
        ATTR_IDS.put("enabled", 0x0101000e);
        ATTR_IDS.put("debuggable", 0x0101000f);
        ATTR_IDS.put("exported", 0x01010010);
        ATTR_IDS.put("process", 0x01010011);
        ATTR_IDS.put("taskAffinity", 0x01010012);
        ATTR_IDS.put("allowBackup", 0x01010280);
        ATTR_IDS.put("hardwareAccelerated", 0x010102d3);
        ATTR_IDS.put("largeHeap", 0x0101035a);
        ATTR_IDS.put("supportsRtl", 0x010103af);
        ATTR_IDS.put("extractNativeLibs", 0x010104ea);
        ATTR_IDS.put("usesCleartextTraffic", 0x010104ec);
        ATTR_IDS.put("resizeableActivity", 0x010104f6);
        ATTR_IDS.put("networkSecurityConfig", 0x01010527);
        ATTR_IDS.put("requestLegacyExternalStorage", 0x01010603);
        ATTR_IDS.put("versionCode", 0x0101021b);
        ATTR_IDS.put("versionName", 0x0101021c);
        ATTR_IDS.put("minSdkVersion", 0x0101020c);
        ATTR_IDS.put("targetSdkVersion", 0x01010270);
    }

    private static final class Chunk {
        int off;
        int type;
        int headerSize;
        int size;
    }

    private static final class Pool {
        final List<String> strings = new ArrayList<String>();
        boolean utf8;
    }

    private static final class Encoded {
        int type;
        int data;
        int raw = -1;
        String stringValue;
    }

    private static int u8(byte[] d, int p) { return d[p] & 0xff; }

    private static int u16(byte[] d, int p) {
        return (d[p] & 0xff) | ((d[p + 1] & 0xff) << 8);
    }

    private static int i32(byte[] d, int p) {
        return (d[p] & 0xff) | ((d[p + 1] & 0xff) << 8) | ((d[p + 2] & 0xff) << 16) | ((d[p + 3] & 0xff) << 24);
    }

    private static void put16(ByteArrayOutputStream o, int v) {
        o.write(v & 0xff);
        o.write((v >> 8) & 0xff);
    }

    private static void put32(ByteArrayOutputStream o, int v) {
        o.write(v & 0xff);
        o.write((v >> 8) & 0xff);
        o.write((v >> 16) & 0xff);
        o.write((v >> 24) & 0xff);
    }

    private static int readLen8(byte[] d, int p, int[] next) {
        int b0 = u8(d, p);
        if (b0 < 0x80) { next[0] = p + 1; return b0; }
        int b1 = u8(d, p + 1);
        next[0] = p + 2;
        return ((b0 & 0x7f) << 8) | b1;
    }

    private static void writeLen8(ByteArrayOutputStream o, int v) {
        if (v < 0x80) o.write(v);
        else { o.write(0x80 | (v >> 8)); o.write(v & 0xff); }
    }

    private static void writeUleb(ByteArrayOutputStream o, int v) {
        do {
            int b = v & 0x7f;
            v >>>= 7;
            if (v != 0) b |= 0x80;
            o.write(b);
        } while (v != 0);
    }

    private static int readUleb(byte[] d, int p, int[] next) {
        int v = 0, shift = 0;
        while (p < d.length && shift < 35) {
            int b = u8(d, p++);
            v |= (b & 0x7f) << shift;
            if ((b & 0x80) == 0) break;
            shift += 7;
        }
        next[0] = p;
        return v;
    }

    private static Pool parsePool(byte[] d, int off) {
        Pool p = new Pool();
        int count = i32(d, off + 8);
        int flags = i32(d, off + 16);
        int stringsStart = i32(d, off + 20);
        p.utf8 = (flags & 0x100) != 0;
        int[] n = new int[1];
        for (int i = 0; i < count; i++) {
            int o = i32(d, off + 28 + i * 4);
            int pos = off + stringsStart + o;
            String s;
            try {
                if (p.utf8) {
                    readUleb(d, pos, n);
                    int len = readUleb(d, n[0], n);
                    pos = n[0];
                    s = new String(d, pos, len, Charset.forName("UTF-8"));
                } else {
                    int len = u16(d, pos);
                    pos += 2;
                    if ((len & 0x8000) != 0) {
                        int hi = u16(d, pos);
                        pos += 2;
                        len = ((len & 0x7fff) << 16) | hi;
                    }
                    char[] cs = new char[len];
                    for (int k = 0; k < len; k++) cs[k] = (char) u16(d, pos + k * 2);
                    s = new String(cs);
                }
            } catch (Throwable t) {
                s = "";
            }
            p.strings.add(s);
        }
        return p;
    }

    private static byte[] buildPool(Pool p) throws Exception {
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        int[] offs = new int[p.strings.size()];
        for (int i = 0; i < p.strings.size(); i++) {
            offs[i] = data.size();
            String s = p.strings.get(i);
            if (p.utf8) {
                byte[] b = s.getBytes("UTF-8");
                writeUleb(data, s.length());
                writeUleb(data, b.length);
                data.write(b);
                data.write(0);
            } else {
                int len = s.length();
                if (len > 0x7fff) {
                    put16(data, 0x8000 | (len >> 16));
                    put16(data, len & 0xffff);
                } else {
                    put16(data, len);
                }
                for (int k = 0; k < len; k++) put16(data, s.charAt(k));
                put16(data, 0);
            }
        }
        byte[] strData = data.toByteArray();
        int headerSize = 28;
        int stringsStart = headerSize + offs.length * 4;
        int pad = (4 - ((stringsStart + strData.length) & 3)) & 3;
        if (pad > 0) {
            byte[] padded = new byte[strData.length + pad];
            System.arraycopy(strData, 0, padded, 0, strData.length);
            strData = padded;
        }
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        put16(o, RES_STRING_POOL);
        put16(o, headerSize);
        put32(o, stringsStart + strData.length);
        put32(o, offs.length);
        put32(o, 0);
        put32(o, p.utf8 ? 0x100 : 0);
        put32(o, stringsStart);
        put32(o, 0);
        for (int x : offs) put32(o, x);
        o.write(strData);
        return o.toByteArray();
    }

    static String typeName(int t) {
        switch (t) {
            case 0x01: return "reference";
            case 0x03: return "string";
            case 0x10: return "int";
            case 0x11: return "hex";
            case 0x12: return "boolean";
            default: return "0x" + Integer.toHexString(t);
        }
    }

    private static boolean knownBoolAttr(String name) {
        return "debuggable".equals(name) || "allowBackup".equals(name) || "usesCleartextTraffic".equals(name)
                || "extractNativeLibs".equals(name) || "hardwareAccelerated".equals(name)
                || "largeHeap".equals(name) || "supportsRtl".equals(name)
                || "resizeableActivity".equals(name) || "requestLegacyExternalStorage".equals(name)
                || "enabled".equals(name) || "exported".equals(name);
    }

    private static boolean isRef(String v) {
        if (v == null) return false;
        v = v.trim();
        return v.startsWith("@") || v.matches("0[xX][0-9a-fA-F]+") || (v.startsWith("#") && v.length() > 1);
    }

    private static int parseRef(String v) {
        v = v.trim();
        if (v.startsWith("@")) v = v.substring(1);
        if (v.startsWith("0x") || v.startsWith("0X")) return (int) Long.parseLong(v.substring(2), 16);
        if (v.startsWith("#")) return (int) Long.parseLong(v.substring(1), 16);
        if (v.startsWith("+")) v = v.substring(1);
        if (v.matches("[0-9]+")) return (int) Long.parseLong(v, 10);
        return (int) Long.parseLong(v, 16);
    }

    private static final class Sel {
        String elem;
        String condAttr;
        String condValue;
    }

    private static Sel parseSel(String spec) {
        Sel s = new Sel();
        spec = spec.trim();
        int br = spec.indexOf("[@");
        if (br > 0 && spec.endsWith("]")) {
            s.elem = spec.substring(0, br).trim();
            String cond = spec.substring(br + 2, spec.length() - 1);
            int eq = cond.indexOf('=');
            if (eq > 0) {
                s.condAttr = cond.substring(0, eq).trim();
                int c = s.condAttr.indexOf(':');
                if (c >= 0) s.condAttr = s.condAttr.substring(c + 1);
                String v = cond.substring(eq + 1).trim();
                if (v.startsWith("'") && v.endsWith("'") && v.length() >= 2) v = v.substring(1, v.length() - 1);
                else if (v.startsWith("\"") && v.endsWith("\"") && v.length() >= 2) v = v.substring(1, v.length() - 1);
                s.condValue = v;
            }
        } else {
            s.elem = spec;
        }
        return s;
    }

    private static boolean elemMatches(byte[] src, Pool pool, int co, Sel sel, int elemNameIdx) {
        if (!"*".equals(sel.elem)) {
            int nm = i32(src, co + 20);
            if (elemNameIdx < 0 || nm != elemNameIdx) return false;
        }
        if (sel.condAttr == null || sel.condAttr.length() == 0) return true;
        String want = sel.condValue == null ? "" : sel.condValue;
        int acount = u16(src, co + 28);
        int astart = u16(src, co + 24);
        int abase = co + 16 + astart;
        for (int i = 0; i < acount; i++) {
            int a = abase + i * 20;
            if (a + 20 > co + i32(src, co + 4)) break;
            int anm = i32(src, a + 4);
            if (anm < 0 || anm >= pool.strings.size()) continue;
            String name = pool.strings.get(anm);
            if (!name.equals(sel.condAttr)) continue;
            int type = u8(src, a + 15);
            int data = i32(src, a + 16);
            int raw = i32(src, a + 8);
            if (type == 0x03) {
                if (raw >= 0 && raw < pool.strings.size() && pool.strings.get(raw).equals(want)) return true;
                if (data >= 0 && data < pool.strings.size() && pool.strings.get(data).equals(want)) return true;
                return false;
            }
            try {
                long dv = want.startsWith("0x") || want.startsWith("0X") ? Long.parseLong(want.substring(2), 16) : Long.parseLong(want);
                if (type == 0x12) {
                    boolean wb = "true".equalsIgnoreCase(want) || "1".equals(want);
                    boolean ab = data != 0;
                    if (wb == ab && (want.equalsIgnoreCase("true") || want.equalsIgnoreCase("false") || want.equals("0") || want.equals("1"))) return true;
                }
                if ((type == 0x10 || type == 0x11 || type == 0x12 || type == 0x01) && (long) data == dv) return true;
            } catch (Throwable ignored) {}
            return false;
        }
        return false;
    }

    private static Encoded encode(Pool pool, String attrName, int existingType, String value) throws Exception {
        Encoded e = new Encoded();
        String v = value == null ? "" : value.trim();
        int t = existingType;
        if (t == 0) {
            if ("true".equalsIgnoreCase(v) || "false".equalsIgnoreCase(v)) t = 0x12;
            else if (v.startsWith("@")) t = 0x01;
            else if (v.matches("-?[0-9]+")) t = 0x10;
            else if (v.matches("0[xX][0-9a-fA-F]+") && (knownBoolAttr(attrName) || "versionCode".equals(attrName))) t = 0x11;
            else t = 0x03;
        }
        if (t == 0x01 && !isRef(v)) {
            t = 0x03;
        }
        if (t == 0x01) {
            e.type = 0x01;
            e.data = parseRef(v);
            e.raw = -1;
        } else if (t == 0x12) {
            e.type = 0x12;
            e.data = ("true".equalsIgnoreCase(v) || "1".equals(v)) ? -1 : 0;
            e.raw = -1;
        } else if (t == 0x10 || t == 0x11) {
            e.type = t;
            if (v.startsWith("0x") || v.startsWith("0X")) e.data = (int) Long.parseLong(v.substring(2), 16);
            else e.data = (int) Long.parseLong(v);
            e.raw = -1;
        } else {
            e.type = 0x03;
            e.stringValue = value == null ? "" : value;
            e.raw = -1;
        }
        return e;
    }

    private static void writeAttr(ByteArrayOutputStream o, int ns, int name, int raw, int type, int data) {
        put32(o, ns);
        put32(o, name);
        put32(o, raw);
        put16(o, 8);
        o.write(0);
        o.write(type & 0xff);
        put32(o, data);
    }

    static byte[] patch(byte[] src, String elem, String attr, String value) throws Exception {
        if (src == null || src.length < 8 || u16(src, 0) != 0x0003) throw new Exception("not AXML");
        if (elem == null || elem.trim().length() == 0) throw new Exception("elemento vazio");
        if (attr == null || attr.trim().length() == 0) throw new Exception("atributo vazio");
        elem = elem.trim();

        List<Chunk> chunks = new ArrayList<Chunk>();
        Pool pool = null;
        int resOff = -1;
        int resSize = 0;
        int off = u16(src, 2);
        while (off + 8 <= src.length) {
            Chunk c = new Chunk();
            c.off = off;
            c.type = u16(src, off);
            c.headerSize = u16(src, off + 2);
            c.size = i32(src, off + 4);
            if (c.size < 8 || off + c.size > src.length) break;
            chunks.add(c);
            if (c.type == RES_STRING_POOL && pool == null) pool = parsePool(src, off);
            if (c.type == RES_RESOURCE_MAP) { resOff = off; resSize = c.size; }
            off += c.size;
        }
        if (pool == null) throw new Exception("sem string pool");

        String attrSpec = attr.trim();
        String attrName = attrSpec;
        boolean androidNs = true;
        int colon = attrSpec.indexOf(':');
        if (colon >= 0) {
            String pre = attrSpec.substring(0, colon);
            attrName = attrSpec.substring(colon + 1);
            androidNs = "android".equals(pre) || ANDROID_NS.equals(pre);
        } else if (!ATTR_IDS.containsKey(attrName)) {
            androidNs = false;
        }
        if (!androidNs && attrSpec.startsWith("http")) {
            attrName = attrSpec.substring(attrSpec.lastIndexOf(':') + 1);
        }
        int nsIdx = -1;
        if (androidNs) {
            nsIdx = pool.strings.indexOf(ANDROID_NS);
            if (nsIdx < 0) { pool.strings.add(ANDROID_NS); nsIdx = pool.strings.size() - 1; }
        }
        int nameIdx = pool.strings.indexOf(attrName);
        if (nameIdx < 0) { pool.strings.add(attrName); nameIdx = pool.strings.size() - 1; }

        // find existing type on a matching element (to preserve type semantics)
        Sel sel = parseSel(elem);
        elem = sel.elem;
        int existingType = 0;
        int elemNameIdx = pool.strings.indexOf(elem);
        for (Chunk c : chunks) {
            if (c.type != RES_START_ELEMENT) continue;
            boolean match = elemMatches(src, pool, c.off, sel, elemNameIdx);
            if (!match) continue;
            int acount = u16(src, c.off + 28);
            int astart = u16(src, c.off + 24);
            int abase = c.off + 16 + astart;
            for (int i = 0; i < acount; i++) {
                int a = abase + i * 20;
                if (a + 20 > c.off + c.size) break;
                if (i32(src, a + 4) == nameIdx && (nsIdx < 0 || i32(src, a) == nsIdx || i32(src, a) == -1)) {
                    existingType = u8(src, a + 15);
                    break;
                }
            }
            if (existingType != 0) break;
        }

        Encoded enc = encode(pool, attrName, existingType, value);
        if (enc.stringValue != null) {
            int si = pool.strings.indexOf(enc.stringValue);
            // prefer an existing index only if it is the same string; safe to reuse
            if (si < 0) { pool.strings.add(enc.stringValue); si = pool.strings.size() - 1; }
            enc.data = si;
            enc.raw = si;
        }
        int finalNameIdx = pool.strings.indexOf(attrName);
        int finalNsIdx = nsIdx;

        // rebuild chunks, inserting the attribute into each matching start element
        // string indices are stable because new strings were appended at the end
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (Chunk c : chunks) {
            if (c.type == RES_START_ELEMENT) {
                boolean match = elemMatches(src, pool, c.off, sel, elemNameIdx);
                if (match) {
                    int acount = u16(src, c.off + 28);
                    int astart = u16(src, c.off + 24);
                    int abase = c.off + 16 + astart;
                    boolean replaced = false;
                    ByteArrayOutputStream attrs = new ByteArrayOutputStream();
                    for (int i = 0; i < acount; i++) {
                        int a = abase + i * 20;
                        if (a + 20 > c.off + c.size) break;
                        int ans = i32(src, a);
                        int anm = i32(src, a + 4);
                        boolean hit = anm == finalNameIdx && (finalNsIdx < 0 || ans == finalNsIdx || ans == -1);
                        if (hit && !replaced) {
                            writeAttr(attrs, finalNsIdx >= 0 ? finalNsIdx : ans, finalNameIdx, enc.raw, enc.type, enc.data);
                            replaced = true;
                        } else {
                            attrs.write(src, a, 20);
                        }
                    }
                    if (!replaced) {
                        writeAttr(attrs, finalNsIdx, finalNameIdx, enc.raw, enc.type, enc.data);
                    }
                    byte[] at = attrs.toByteArray();
                    int prefixLen = 36;
                    int newSize = prefixLen + at.length;
                    put16(out, RES_START_ELEMENT);
                    put16(out, u16(src, c.off + 2));
                    put32(out, newSize);
                    out.write(src, c.off + 8, prefixLen - 8);
                    // patch attrCount at absolute chunk offset 28 (u16) => within prefix at 28
                    byte[] chunk = out.toByteArray();
                    // easier rebuild prefix manually
                    out.reset();
                    put16(out, RES_START_ELEMENT);
                    put16(out, u16(src, c.off + 2));
                    put32(out, newSize);
                    out.write(src, c.off + 8, 8);            // lineNumber + comment (8..15)
                    out.write(src, c.off + 16, 8);           // ns + name (16..23)
                    put16(out, astart);
                    put16(out, 20);
                    put16(out, acount + (replaced ? 0 : 1));
                    out.write(src, c.off + 30, 6);           // id/class/style indices
                    // attributes
                    out.write(at);
                    continue;
                }
            }
            if (c.type == RES_STRING_POOL) continue;
            if (c.type == RES_RESOURCE_MAP) continue;
            out.write(src, c.off, c.size);
        }

        // final pool bytes + res map (built after chunk rewrite so new strings included)
        byte[] poolBytes = buildPool(pool);
        int[] oldRes = new int[0];
        if (resOff >= 0) {
            int n = (resSize - 8) / 4;
            oldRes = new int[n];
            for (int i = 0; i < n; i++) oldRes[i] = i32(src, resOff + 8 + i * 4);
        }
        int newCount = pool.strings.size();
        int[] resIds = new int[Math.max(oldRes.length, newCount)];
        System.arraycopy(oldRes, 0, resIds, 0, oldRes.length);
        for (Map.Entry<String, Integer> en : ATTR_IDS.entrySet()) {
            int idx = pool.strings.indexOf(en.getKey());
            if (idx >= 0 && resIds[idx] == 0) resIds[idx] = en.getValue();
        }
        ByteArrayOutputStream resChunk = new ByteArrayOutputStream();
        put16(resChunk, RES_RESOURCE_MAP);
        put16(resChunk, 8);
        put32(resChunk, 8 + resIds.length * 4);
        for (int id : resIds) put32(resChunk, id);
        byte[] resBytes = resChunk.toByteArray();

        byte[] body = out.toByteArray();
        // reinsert pool + map in original chunk order
        ByteArrayOutputStream finalOut = new ByteArrayOutputStream();
        put16(finalOut, 0x0003);
        put16(finalOut, 8);
        put32(finalOut, 0); // patched later
        boolean poolWritten = false, resWritten = false;
        for (Chunk c : chunks) {
            if (c.type == RES_STRING_POOL && !poolWritten) { finalOut.write(poolBytes); poolWritten = true; }
            if (c.type == RES_RESOURCE_MAP && !resWritten) { finalOut.write(resBytes); resWritten = true; }
        }
        // body currently lacks pool/map because they were skipped: rebuild correctly
        finalOut.reset();
        put16(finalOut, 0x0003);
        put16(finalOut, 8);
        put32(finalOut, 0);
        // rewalk original chunks, substituting pool/map and the modified start elements
        for (Chunk c : chunks) {
            if (c.type == RES_STRING_POOL) { finalOut.write(poolBytes); continue; }
            if (c.type == RES_RESOURCE_MAP) { finalOut.write(resBytes); continue; }
            if (c.type == RES_START_ELEMENT) {
                boolean match = elemMatches(src, pool, c.off, sel, elemNameIdx);
                if (match) {
                    int acount = u16(src, c.off + 28);
                    int astart = u16(src, c.off + 24);
                    int abase = c.off + 16 + astart;
                    boolean replaced = false;
                    ByteArrayOutputStream attrs = new ByteArrayOutputStream();
                    for (int i = 0; i < acount; i++) {
                        int a = abase + i * 20;
                        if (a + 20 > c.off + c.size) break;
                        int ans = i32(src, a);
                        int anm = i32(src, a + 4);
                        boolean hit = anm == finalNameIdx && (finalNsIdx < 0 || ans == finalNsIdx || ans == -1);
                        if (hit && !replaced) {
                            writeAttr(attrs, finalNsIdx >= 0 ? finalNsIdx : ans, finalNameIdx, enc.raw, enc.type, enc.data);
                            replaced = true;
                        } else {
                            attrs.write(src, a, 20);
                        }
                    }
                    if (!replaced) writeAttr(attrs, finalNsIdx, finalNameIdx, enc.raw, enc.type, enc.data);
                    byte[] at = attrs.toByteArray();
                    int newSize = 36 + at.length;
                    put16(finalOut, RES_START_ELEMENT);
                    put16(finalOut, u16(src, c.off + 2));
                    put32(finalOut, newSize);
                    finalOut.write(src, c.off + 8, 8);
                    finalOut.write(src, c.off + 16, 8);
                    put16(finalOut, astart);
                    put16(finalOut, 20);
                    put16(finalOut, acount + (replaced ? 0 : 1));
                    finalOut.write(src, c.off + 30, 6);
                    finalOut.write(at);
                    continue;
                }
            }
            finalOut.write(src, c.off, c.size);
        }
        byte[] res = finalOut.toByteArray();
        int total = res.length;
        res[4] = (byte) (total & 0xff);
        res[5] = (byte) ((total >> 8) & 0xff);
        res[6] = (byte) ((total >> 16) & 0xff);
        res[7] = (byte) ((total >> 24) & 0xff);
        return res;
    }

    static String describe(byte[] xml) {
        try {
            ByteBuffer b = ByteBuffer.wrap(xml).order(ByteOrder.LITTLE_ENDIAN);
            int off = b.getShort(2) & 0xffff;
            while (off + 8 <= xml.length) {
                int t = b.getShort(off) & 0xffff;
                int hs = b.getShort(off + 2) & 0xffff;
                int sz = b.getInt(off + 4);
                if (t == RES_STRING_POOL) {
                    Pool p = parsePool(xml, off);
                    return "strings=" + p.strings.size() + " utf8=" + p.utf8;
                }
                if (sz < 8) break;
                off += sz;
            }
        } catch (Throwable ignored) {}
        return "axml";
    }
}
