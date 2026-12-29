// [MAHI68] DexFind — busca de símbolos por string âncora dentro do DEX do app alvo (estilo DexKit, Java puro).
// acha classes/métodos que referenciam um texto (ex.: "ReadReceipts/sendDeliveryReadReceipt") via const-string.
package com.anon.flex;

import android.app.Activity;
import android.content.Context;
import android.content.pm.ApplicationInfo;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

final class DexFind {
    private DexFind() {}

    static final class Match {
        String cls;
        String method;
        String params;   // tipos separados por vírgula (formato do selectMethods)
        String sig;      // descritor bruto "(Landroid/net/Uri;)V"
        String str;      // string âncora encontrada
        boolean isStatic;
        int hits;
        String dex;
    }

    // largura de cada opcode Dalvik em code units (u16)
    private static final int[] OP_LEN = new int[256];

    static {
        for (int i = 0; i < 256; i++) OP_LEN[i] = 1;
        OP_LEN[0x01] = 1; OP_LEN[0x02] = 2; OP_LEN[0x03] = 3;
        OP_LEN[0x13] = 2; OP_LEN[0x14] = 3; OP_LEN[0x15] = 2; OP_LEN[0x16] = 2; OP_LEN[0x17] = 3;
        OP_LEN[0x18] = 5; OP_LEN[0x19] = 2;
        OP_LEN[0x1a] = 2; OP_LEN[0x1b] = 3; OP_LEN[0x1c] = 2; OP_LEN[0x1f] = 2; OP_LEN[0x20] = 2;
        OP_LEN[0x22] = 2; OP_LEN[0x23] = 2; OP_LEN[0x24] = 3; OP_LEN[0x25] = 3; OP_LEN[0x26] = 3;
        OP_LEN[0x29] = 2; OP_LEN[0x2a] = 3; OP_LEN[0x2b] = 3; OP_LEN[0x2c] = 3;
        for (int i = 0x2d; i <= 0x3d; i++) OP_LEN[i] = 2;
        for (int i = 0x44; i <= 0x6d; i++) OP_LEN[i] = 2;
        for (int i = 0x6e; i <= 0x72; i++) OP_LEN[i] = 3;
        for (int i = 0x74; i <= 0x78; i++) OP_LEN[i] = 3;
        for (int i = 0x90; i <= 0xaf; i++) OP_LEN[i] = 2;
        for (int i = 0xd0; i <= 0xee; i++) OP_LEN[i] = 2;
        OP_LEN[0xfa] = 4; OP_LEN[0xfb] = 4; OP_LEN[0xfc] = 3; OP_LEN[0xfd] = 3; OP_LEN[0xfe] = 2; OP_LEN[0xff] = 2;
    }

    private static int u16(ByteBuffer b, int off) {
        return b.getShort(off) & 0xffff;
    }

    private static int u32(ByteBuffer b, int off) {
        return b.getInt(off);
    }

    private static int uleb(ByteBuffer b, int[] cur, int limit) {
        int result = 0;
        int shift = 0;
        int p = cur[0];
        while (p < limit && shift <= 28) {
            int v = b.get(p++) & 0xff;
            result |= (v & 0x7f) << shift;
            if ((v & 0x80) == 0) break;
            shift += 7;
        }
        cur[0] = p;
        return result;
    }

    private static String readString(ByteBuffer b, int stringIdsOff, int idx) {
        int size = b.limit();
        int off = stringIdsOff + idx * 4;
        if (off < 0 || off + 4 > size) return null;
        int dataOff = b.getInt(off);
        if (dataOff < 0 || dataOff >= size) return null;
        int p = dataOff;
        int shift = 0;
        while (p < size && shift < 32) {
            int v = b.get(p++) & 0xff;
            if ((v & 0x80) == 0) break;
            shift += 7;
        }
        int start = p;
        while (p < size && b.get(p) != 0) p++;
        if (p <= start) return "";
        try {
            return new String(b.array(), start, p - start, "UTF-8");
        } catch (Throwable t) {
            return null;
        }
    }

    // comparação rápida direto nos bytes MUTF-8 (sem alocar String por string do dex)
    private static boolean rawStringMatches(byte[] data, int dataOff, byte[] ab, boolean exact) {
        if (dataOff <= 0 || dataOff >= data.length) return false;
        int p = dataOff;
        int shift = 0;
        while (p < data.length && shift < 32) {
            int v = data[p++] & 0xff;
            if ((v & 0x80) == 0) break;
            shift += 7;
        }
        int start = p;
        while (p < data.length && data[p] != 0) p++;
        int len = p - start;
        if (exact) {
            if (len != ab.length) return false;
            for (int i = 0; i < len; i++) {
                if ((data[start + i] & 0xff) != (ab[i] & 0xff)) return false;
            }
            return true;
        }
        if (len < ab.length) return false;
        int last = len - ab.length;
        outer:
        for (int i = 0; i <= last; i++) {
            for (int j = 0; j < ab.length; j++) {
                if ((data[start + i + j] & 0xff) != (ab[j] & 0xff)) continue outer;
            }
            return true;
        }
        return false;
    }

    private static String typeName(ByteBuffer b, int typeIdsOff, int typeIdsSize, int typeIdx,
                                   int stringIdsOff, int stringIdsSize) {
        if (typeIdx < 0 || typeIdx >= typeIdsSize) return null;
        int descIdx = b.getInt(typeIdsOff + typeIdx * 4);
        if (descIdx < 0 || descIdx >= stringIdsSize) return null;
        return readString(b, stringIdsOff, descIdx);
    }

    private static String dotted(String desc) {
        if (desc == null || desc.length() == 0) return "";
        if (desc.charAt(0) == 'L' && desc.endsWith(";")) {
            return desc.substring(1, desc.length() - 1).replace('/', '.');
        }
        if (desc.charAt(0) == '[') {
            return dotted(desc.substring(1)) + "[]";
        }
        if (desc.equals("V")) return "void";
        if (desc.equals("Z")) return "boolean";
        if (desc.equals("B")) return "byte";
        if (desc.equals("S")) return "short";
        if (desc.equals("C")) return "char";
        if (desc.equals("I")) return "int";
        if (desc.equals("J")) return "long";
        if (desc.equals("F")) return "float";
        if (desc.equals("D")) return "double";
        return desc;
    }

    private static String paramsDesc(ByteBuffer b, int typeIdsOff, int typeIdsSize, int paramsOff,
                                     int stringIdsOff, int stringIdsSize, int fileLen) {
        if (paramsOff <= 0 || paramsOff + 4 > fileLen) return "";
        int count = b.getInt(paramsOff);
        if (count < 0 || count > 64 || paramsOff + 4 + count * 2 > fileLen) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < count; i++) {
            int tidx = u16(b, paramsOff + 4 + i * 2);
            String d = typeName(b, typeIdsOff, typeIdsSize, tidx, stringIdsOff, stringIdsSize);
            if (d != null) sb.append(d);
        }
        return sb.toString();
    }

    private static String paramNames(ByteBuffer b, int typeIdsOff, int typeIdsSize, int paramsOff,
                                     int stringIdsOff, int stringIdsSize, int fileLen) {
        if (paramsOff <= 0 || paramsOff + 4 > fileLen) return "";
        int count = b.getInt(paramsOff);
        if (count < 0 || count > 64 || paramsOff + 4 + count * 2 > fileLen) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < count; i++) {
            int tidx = u16(b, paramsOff + 4 + i * 2);
            String desc = typeName(b, typeIdsOff, typeIdsSize, tidx, stringIdsOff, stringIdsSize);
            if (sb.length() > 0) sb.append(',');
            sb.append(dotted(desc));
        }
        return sb.toString();
    }

    private static void addMatch(List<Match> out, int limit, Match m) {
        for (int i = 0; i < out.size(); i++) {
            Match e = out.get(i);
            if (e.cls.equals(m.cls) && e.method.equals(m.method) && e.params.equals(m.params)) {
                e.hits++;
                return;
            }
        }
        if (out.size() < limit) {
            m.hits = 1;
            out.add(m);
        }
    }

    private static Match buildMatch(ByteBuffer b, int methodIdx, String cls, String dex, String str, boolean isStatic,
                                    int typeIdsOff, int typeIdsSize, int protoIdsOff, int protoIdsSize,
                                    int methodIdsOff, int methodIdsSize, int stringIdsOff, int stringIdsSize,
                                    int fileLen) {
        if (methodIdx < 0 || methodIdx >= methodIdsSize) return null;
        int mo = methodIdsOff + methodIdx * 8;
        if (mo < 0 || mo + 8 > fileLen) return null;
        int protoIdx = u16(b, mo + 2);
        int nameIdx = b.getInt(mo + 4);
        if (protoIdx < 0 || protoIdx >= protoIdsSize || nameIdx < 0 || nameIdx >= stringIdsSize) return null;
        int po = protoIdsOff + protoIdx * 12;
        if (po < 0 || po + 12 > fileLen) return null;
        int retIdx = b.getInt(po + 4);
        int paramsOff = b.getInt(po + 8);
        String retDesc = typeName(b, typeIdsOff, typeIdsSize, retIdx, stringIdsOff, stringIdsSize);
        String pn = paramNames(b, typeIdsOff, typeIdsSize, paramsOff, stringIdsOff, stringIdsSize, fileLen);
        String mname = readString(b, stringIdsOff, nameIdx);
        if (mname == null || mname.length() == 0) return null;
        Match m = new Match();
        m.cls = cls;
        m.method = mname;
        m.params = pn;
        m.sig = "(" + paramsDesc(b, typeIdsOff, typeIdsSize, paramsOff, stringIdsOff, stringIdsSize, fileLen) + ")"
                + (retDesc == null ? "V" : retDesc);
        m.str = str;
        m.dex = dex;
        m.isStatic = isStatic;
        return m;
    }

    // devolve as referências (classe/método) a partir de um code_item, procurando const-string
    // cujo índice de string pertença a algum anchor (owner[sidx] = índice do anchor, ou -1)
    private static void scanCode(ByteBuffer b, int codeOff, int minfoOff, String cls, String dex,
                                 int typeIdsOff, int typeIdsSize, int protoIdsOff, int protoIdsSize,
                                 int methodIdsOff, int methodIdsSize, int stringIdsOff, int stringIdsSize,
                                 int[] owner, String[] anchorStr, boolean isStatic,
                                 List<Match>[] outs, int[] counts, int limit, int fileLen) {
        if (codeOff < 0 || codeOff + 16 > fileLen) return;
        int insnsSize = u32(b, codeOff + 12);
        if (insnsSize <= 0) return;
        long startL = (long) codeOff + 16;
        long endL = startL + (long) insnsSize * 2;
        if (endL > fileLen) return;
        int start = (int) startL;
        int endI = (int) endL;
        byte[] raw = b.array();
        // pré-filtro barato: existe algum const-string casado no corpo deste método?
        boolean candidate = false;
        for (int q = start; q + 2 <= endI; q += 2) {
            int op = raw[q] & 0xff;
            if (op == 0x1a && q + 4 <= endI) {
                int sidx = (raw[q + 2] & 0xff) | ((raw[q + 3] & 0xff) << 8);
                if (sidx < owner.length && owner[sidx] >= 0) { candidate = true; break; }
            } else if (op == 0x1b && q + 6 <= endI) {
                int sidx = (raw[q + 2] & 0xff) | ((raw[q + 3] & 0xff) << 8)
                        | ((raw[q + 4] & 0xff) << 16) | ((raw[q + 5] & 0xff) << 24);
                if (sidx >= 0 && sidx < owner.length && owner[sidx] >= 0) { candidate = true; break; }
            }
        }
        if (!candidate) return;

        int p = start;
        while (p + 2 <= endI) {
            int unit = u16(b, p);
            if (unit == 0x0100) {
                if (p + 4 > endI) break;
                int size = u16(b, p + 2);
                p += (4 + size * 2) * 2;
                continue;
            }
            if (unit == 0x0200) {
                if (p + 4 > endI) break;
                int size = u16(b, p + 2);
                p += (2 + size * 4) * 2;
                continue;
            }
            if (unit == 0x0300) {
                if (p + 8 > endI) break;
                int w = u16(b, p + 2);
                long cnt = u32(b, p + 4) & 0xffffffffL;
                long units = 4 + ((cnt * w + 1) / 2);
                if (units < 4 || units > (long) insnsSize) break;
                p += (int) units * 2;
                continue;
            }
            int op = unit & 0xff;
            if (op == 0x1a && p + 4 <= endI) {
                int sidx = u16(b, p + 2);
                if (sidx < owner.length && owner[sidx] >= 0) {
                    int ai = owner[sidx];
                    if (counts[ai] < limit) {
                        Match m = buildMatch(b, minfoOff, cls, dex, anchorStr[ai], isStatic,
                                typeIdsOff, typeIdsSize, protoIdsOff, protoIdsSize,
                                methodIdsOff, methodIdsSize, stringIdsOff, stringIdsSize, fileLen);
                        if (m != null) {
                            int before = outs[ai].size();
                            addMatch(outs[ai], limit, m);
                            if (outs[ai].size() > before) counts[ai] = outs[ai].size();
                        }
                    }
                }
                p += 4;
                continue;
            }
            if (op == 0x1b && p + 6 <= endI) {
                int sidx = u32(b, p + 2);
                if (sidx >= 0 && sidx < owner.length && owner[sidx] >= 0) {
                    int ai = owner[sidx];
                    if (counts[ai] < limit) {
                        Match m = buildMatch(b, minfoOff, cls, dex, anchorStr[ai], isStatic,
                                typeIdsOff, typeIdsSize, protoIdsOff, protoIdsSize,
                                methodIdsOff, methodIdsSize, stringIdsOff, stringIdsSize, fileLen);
                        if (m != null) {
                            int before = outs[ai].size();
                            addMatch(outs[ai], limit, m);
                            if (outs[ai].size() > before) counts[ai] = outs[ai].size();
                        }
                    }
                }
                p += 6;
                continue;
            }
            int len = OP_LEN[op];
            if (len <= 0) break;
            p += len * 2;
        }
    }

    // devolve true se ainda falta achar mais matches (para os dex seguintes)
    private static boolean scanDex(byte[] data, String dexName, String[] anchors, boolean exact,
                                   int limit, List<Match>[] outs, int[] counts) {
        if (data == null || data.length < 0x70) return false;
        if (data[0] != 'd' || data[1] != 'e' || data[2] != 'x' || data[3] != '\n') return false;
        ByteBuffer b = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
        int stringIdsSize = b.getInt(0x38);
        int stringIdsOff = b.getInt(0x3c);
        int typeIdsSize = b.getInt(0x40);
        int typeIdsOff = b.getInt(0x44);
        int protoIdsSize = b.getInt(0x48);
        int protoIdsOff = b.getInt(0x4c);
        int methodIdsSize = b.getInt(0x58);
        int methodIdsOff = b.getInt(0x5c);
        int classDefsSize = b.getInt(0x60);
        int classDefsOff = b.getInt(0x64);
        int len = data.length;
        if (stringIdsSize <= 0 || stringIdsOff <= 0 || classDefsSize <= 0 || classDefsOff <= 0) return false;
        if ((long) stringIdsOff + (long) stringIdsSize * 4 > len) return false;
        if ((long) typeIdsOff + (long) typeIdsSize * 4 > len) return false;
        if ((long) classDefsOff + (long) classDefsSize * 32 > len) return false;

        // 1) para cada âncora, marca os índices de string que casam (owner[sidx] = anchor)
        int[] owner = new int[stringIdsSize];
        for (int i = 0; i < owner.length; i++) owner[i] = -1;
        int anchorsLeft = 0;
        for (int ai = 0; ai < anchors.length; ai++) {
            if (counts[ai] >= limit) continue;
            byte[] ab = anchors[ai].getBytes();
            if (ab.length == 0) continue;
            boolean any = false;
            for (int i = 0; i < stringIdsSize; i++) {
                if (owner[i] >= 0) continue;
                int off = stringIdsOff + i * 4;
                if (off + 4 > len) break;
                int dataOff = b.getInt(off);
                if (rawStringMatches(data, dataOff, ab, exact)) {
                    owner[i] = ai;
                    any = true;
                }
            }
            if (any) anchorsLeft++;
        }
        if (anchorsLeft == 0) return false;

        // 2) varre classes/métodos e procura const-string para os índices marcados
        boolean needMore = false;
        for (int ci = 0; ci < classDefsSize; ci++) {
            int cdo = classDefsOff + ci * 32;
            int classIdx = b.getInt(cdo);
            int classDataOff = b.getInt(cdo + 24);
            if (classDataOff <= 0 || classDataOff >= len) continue;
            String cls = typeName(b, typeIdsOff, typeIdsSize, classIdx, stringIdsOff, stringIdsSize);
            if (cls == null || cls.length() == 0) continue;
            String dottedCls = dotted(cls);
            int[] cur = new int[]{classDataOff};
            int sf = uleb(b, cur, len);
            int inf = uleb(b, cur, len);
            int dm = uleb(b, cur, len);
            int vm = uleb(b, cur, len);
            for (int i = 0; i < sf + inf; i++) {
                uleb(b, cur, len);
                uleb(b, cur, len);
                if (cur[0] <= 0 || cur[0] >= len) break;
            }
            for (int pass = 0; pass < 2; pass++) {
                int n = pass == 0 ? dm : vm;
                int mid = 0;
                for (int i = 0; i < n; i++) {
                    int diff = uleb(b, cur, len);
                    int access = uleb(b, cur, len);
                    int codeOff = uleb(b, cur, len);
                    mid += diff;
                    if (codeOff <= 0 || (codeOff & 3) != 0) continue;
                    scanCode(b, codeOff, mid, dottedCls, dexName,
                            typeIdsOff, typeIdsSize, protoIdsOff, protoIdsSize,
                            methodIdsOff, methodIdsSize, stringIdsOff, stringIdsSize,
                            owner, anchors, (access & 0x0008) != 0, outs, counts, limit, len);
                    if (cur[0] <= 0 || cur[0] >= len) break;
                }
            }
            // se tudo encheu, para (checa a cada classe é barato: anchors pequeno)
            boolean full = true;
            for (int ai = 0; ai < anchors.length; ai++) {
                if (counts[ai] < limit) { full = false; break; }
            }
            if (full) return false;
        }
        for (int ai = 0; ai < anchors.length; ai++) {
            if (counts[ai] < limit) { needMore = true; break; }
        }
        return needMore;
    }

    @SuppressWarnings("unchecked")
    static List<Match>[] findManyInApk(String apkPath, String[] anchors, boolean exact, int limit) {
        int n = anchors == null ? 0 : anchors.length;
        List<Match>[] outs = new List[n];
        int[] counts = new int[n];
        for (int i = 0; i < n; i++) {
            outs[i] = new ArrayList<Match>();
            if (anchors[i] == null) anchors[i] = "";
            else anchors[i] = anchors[i].trim();
        }
        if (apkPath == null || apkPath.length() == 0 || n == 0) return outs;
        if (limit <= 0 || limit > 64) limit = 12;
        ZipFile zf = null;
        try {
            zf = new ZipFile(apkPath);
            Enumeration<? extends ZipEntry> en = zf.entries();
            while (en.hasMoreElements()) {
                ZipEntry ze = en.nextElement();
                String nm = ze.getName();
                if (nm == null || !nm.startsWith("classes") || !nm.endsWith(".dex")) continue;
                if (nm.indexOf('/') >= 0) continue;
                InputStream in = null;
                try {
                    in = zf.getInputStream(ze);
                    ByteArrayOutputStream bos = new ByteArrayOutputStream(
                            Math.max(4096, (int) Math.min(ze.getSize(), 1 << 20)));
                    byte[] buf = new byte[65536];
                    int r;
                    while ((r = in.read(buf)) > 0) bos.write(buf, 0, r);
                    boolean more = scanDex(bos.toByteArray(), nm, anchors, exact, limit, outs, counts);
                    if (!more) {
                        // alguma âncora ainda vazia pode existir em outro dex; só para se todas cheias
                        boolean full = true;
                        for (int ai = 0; ai < n; ai++) if (counts[ai] < limit) { full = false; break; }
                        if (full) break;
                    }
                } catch (Throwable ignored) {
                } finally {
                    if (in != null) try { in.close(); } catch (Throwable ignored) {}
                }
            }
        } catch (Throwable ignored) {
        } finally {
            if (zf != null) try { zf.close(); } catch (Throwable ignored) {}
        }
        return outs;
    }

    static List<Match> findInApk(String apkPath, String anchor, boolean exact, int limit) {
        if (anchor == null || anchor.length() == 0) return new ArrayList<Match>();
        String[] anchors = new String[]{anchor};
        return findManyInApk(apkPath, anchors, exact, limit)[0];
    }

    static String json(List<Match> ms, String anchor, boolean exact) {
        JSONObject out = new JSONObject();
        try {
            out.put("ok", true);
            out.put("anchor", anchor);
            out.put("exact", exact);
            JSONArray arr = new JSONArray();
            for (int i = 0; i < ms.size(); i++) {
                Match m = ms.get(i);
                JSONObject o = new JSONObject();
                o.put("class", m.cls);
                o.put("method", m.method);
                o.put("params", m.params);
                o.put("sig", m.sig);
                o.put("static", m.isStatic);
                o.put("hits", m.hits);
                o.put("dex", m.dex == null ? "" : m.dex);
                o.put("str", m.str == null ? "" : m.str);
                arr.put(o);
            }
            out.put("count", arr.length());
            out.put("matches", arr);
        } catch (Throwable t) {
            try { out.put("ok", false); out.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
        }
        return out.toString();
    }

    static String findInApkJson(String apkPath, String anchor, boolean exact, int limit) {
        return json(findInApk(apkPath, anchor, exact, limit), anchor, exact);
    }

    static String findManyJson(String apkPath, String[] anchors, boolean exact, int limit) {
        List<Match>[] outs = findManyInApk(apkPath, anchors, exact, limit);
        JSONObject root = new JSONObject();
        try {
            root.put("ok", true);
            JSONObject res = new JSONObject();
            for (int i = 0; i < anchors.length; i++) {
                JSONArray arr = new JSONArray();
                for (int k = 0; k < outs[i].size(); k++) {
                    Match m = outs[i].get(k);
                    JSONObject o = new JSONObject();
                    o.put("class", m.cls);
                    o.put("method", m.method);
                    o.put("params", m.params);
                    o.put("sig", m.sig);
                    o.put("static", m.isStatic);
                    o.put("hits", m.hits);
                    o.put("str", m.str == null ? "" : m.str);
                    arr.put(o);
                }
                JSONObject ent = new JSONObject();
                ent.put("count", arr.length());
                ent.put("matches", arr);
                res.put(anchors[i], ent);
            }
            root.put("results", res);
            root.put("anchors", anchors.length);
        } catch (Throwable t) {
            try { root.put("ok", false); root.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
        }
        return root.toString();
    }

    static String apkPathOf(Context ctx, String pkg) {
        if (ctx == null || pkg == null || pkg.trim().length() == 0) return "";
        try {
            ApplicationInfo ai = ctx.getPackageManager().getApplicationInfo(pkg.trim(), 0);
            if (ai != null) {
                if (ai.sourceDir != null && ai.sourceDir.length() > 0) return ai.sourceDir;
                if (ai.publicSourceDir != null) return ai.publicSourceDir;
            }
        } catch (Throwable ignored) {}
        return "";
    }

    static String findPkg(Activity a, String pkg, String anchor, boolean exact) {
        String path = apkPathOf(a, pkg);
        if (path.length() == 0) {
            try {
                JSONObject o = new JSONObject();
                o.put("ok", false);
                o.put("error", "apk não encontrado: " + pkg);
                return o.toString();
            } catch (Throwable ignored) { return "{\"ok\":false}"; }
        }
        return findInApkJson(path, anchor, exact, 12);
    }

    static String findManyPkg(Activity a, String pkg, String anchorsJoined, boolean exact) {
        String path = apkPathOf(a, pkg);
        if (path.length() == 0) {
            try {
                JSONObject o = new JSONObject();
                o.put("ok", false);
                o.put("error", "apk não encontrado: " + pkg);
                return o.toString();
            } catch (Throwable ignored) { return "{\"ok\":false}"; }
        }
        String[] parts = anchorsJoined == null ? new String[0] : anchorsJoined.split("\\|\\|");
        List<String> clean = new ArrayList<String>();
        for (int i = 0; i < parts.length; i++) {
            String s = parts[i].trim();
            if (s.length() > 0) clean.add(s);
        }
        return findManyJson(path, clean.toArray(new String[clean.size()]), exact, 8);
    }
}
