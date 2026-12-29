// [MAHI68] MemScan — scanner de memoria do proprio processo via /proc/self/maps + /proc/self/mem (estilo Cheat Engine/GameGuardian).
package com.anon.flex;

import android.system.Os;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.RandomAccessFile;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

final class MemScan {
    private MemScan() {}

    // apps nao-debuggable rodam com PR_SET_DUMPABLE=0: abrir /proc/self/mem da EACCES.
    // liga dumpable no proprio processo e reabre (mesmo uid; nao expoe a outros apps).
    private static final int PR_GET_DUMPABLE = 3;
    private static final int PR_SET_DUMPABLE = 4;
    private static volatile boolean sDumpableFixed = false;

    private static RandomAccessFile openSelfMem(String mode) throws IOException {
        if (!sDumpableFixed) {
            try {
                if (Os.prctl(PR_GET_DUMPABLE, 0L, 0L, 0L, 0L) == 0) {
                    if (Os.prctl(PR_SET_DUMPABLE, 1L, 0L, 0L, 0L) == 0) sDumpableFixed = true;
                }
            } catch (Throwable ignored) {}
        }
        try {
            return new RandomAccessFile("/proc/self/mem", mode);
        } catch (IOException e) {
            // ultima tentativa apos ligar dumpable (caso outra thread tenha mudado)
            try {
                Os.prctl(PR_SET_DUMPABLE, 1L, 0L, 0L, 0L);
            } catch (Throwable ignored) {}
            return new RandomAccessFile("/proc/self/mem", mode);
        }
    }

    private static final int MAX_MATCHES = 1500000;
    private static final long MAX_SCAN_BYTES = 256L * 1024L * 1024L;
    private static final int CHUNK = 262144;

    private static long[] sAddr = new long[65536];
    private static long[] sBits = new long[65536];
    private static int sCount = 0;
    private static volatile String sType = "i32";
    private static volatile byte[] sPat = null;
    private static volatile byte[] sMask = null;
    private static int sIndex = -1;
    private static boolean sTruncated = false;
    private static int sLimit = MAX_MATCHES;
    private static long sPtrTarget = 0L;
    private static final Map<Long, Frozen> sFrozen = new ConcurrentHashMap<Long, Frozen>();
    private static final Object FREEZE_LOCK = new Object();
    private static volatile Thread sFreezeThread = null;

    private static final class Reg {
        long start;
        long end;
        String cls = "";
        String name = "";
    }

    private static final class Pat {
        byte[] bytes;
        byte[] mask;
    }

    private static final class Frozen {
        final byte key;
        final long bits;
        final byte[] pat;

        Frozen(byte key, long bits, byte[] pat) {
            this.key = key;
            this.bits = bits;
            this.pat = pat;
        }
    }

    private static final class Win {
        private final RandomAccessFile raf;
        private final byte[] buf = new byte[65536];
        private long base = Long.MIN_VALUE;
        private int len = 0;

        Win(RandomAccessFile r) {
            this.raf = r;
        }

        boolean read(long addr, int need, byte[] out) {
            if (need <= 0) return false;
            long b = addr & ~0xFFFFL;
            if (b != base) {
                base = b;
                len = 0;
                try {
                    raf.seek(b);
                    raf.readFully(buf, 0, 65536);
                    len = 65536;
                } catch (Throwable t) {
                    len = -1;
                }
            }
            if (len > 0) {
                long off = addr - b;
                if (off >= 0 && off + need <= (long) len) {
                    System.arraycopy(buf, (int) off, out, 0, need);
                    return true;
                }
            }
            try {
                raf.seek(addr);
                raf.readFully(out, 0, need);
                return true;
            } catch (Throwable t) {
                return false;
            }
        }
    }

    private static String err(String msg) {
        try {
            return new JSONObject().put("ok", false).put("error", msg == null ? "erro" : msg).toString();
        } catch (Throwable t) {
            return "{\"ok\":false,\"error\":\"erro\"}";
        }
    }

    private static String normType(String t) {
        if (t == null) return "i32";
        String s = t.trim().toLowerCase(Locale.US);
        if (s.length() == 0) return "i32";
        if ("i32".equals(s) || "i64".equals(s) || "f32".equals(s) || "f64".equals(s)
                || "i16".equals(s) || "i8".equals(s)) return s;
        if ("aob".equals(s) || "bytes".equals(s)) return "aob";
        if ("utf8".equals(s) || "utf16".equals(s)) return s;
        return null;
    }

    private static boolean isPatType(String ty) {
        return "aob".equals(ty) || "utf8".equals(ty) || "utf16".equals(ty);
    }

    private static int sizeOf(String type) {
        if ("i64".equals(type) || "f64".equals(type)) return 8;
        if ("i16".equals(type)) return 2;
        if ("i8".equals(type)) return 1;
        return 4;
    }

    private static byte typeKey(String ty) {
        if ("i8".equals(ty)) return 0;
        if ("i16".equals(ty)) return 1;
        if ("i32".equals(ty)) return 2;
        if ("i64".equals(ty)) return 3;
        if ("f32".equals(ty)) return 4;
        if ("f64".equals(ty)) return 5;
        if ("aob".equals(ty)) return 6;
        if ("utf8".equals(ty)) return 7;
        if ("utf16".equals(ty)) return 8;
        return 2;
    }

    private static String keyType(byte k) {
        if (k == 0) return "i8";
        if (k == 1) return "i16";
        if (k == 2) return "i32";
        if (k == 3) return "i64";
        if (k == 4) return "f32";
        if (k == 5) return "f64";
        if (k == 6) return "aob";
        if (k == 7) return "utf8";
        if (k == 8) return "utf16";
        return "i32";
    }

    private static int sizeForKey(byte k) {
        if (k == 0) return 1;
        if (k == 1) return 2;
        if (k == 2 || k == 4) return 4;
        if (k == 3 || k == 5) return 8;
        return 0;
    }

    private static int hexVal(char c) {
        if (c >= '0' && c <= '9') return c - '0';
        if (c >= 'a' && c <= 'f') return c - 'a' + 10;
        if (c >= 'A' && c <= 'F') return c - 'A' + 10;
        return -1;
    }

    private static byte[] allOnes(int n) {
        byte[] m = new byte[n];
        Arrays.fill(m, (byte) 1);
        return m;
    }

    private static Pat parseAob(String value) {
        if (value == null) throw new IllegalArgumentException("valor obrigatorio");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (!Character.isWhitespace(c)) sb.append(c);
        }
        String h = sb.toString();
        if (h.length() == 0 || (h.length() & 1) != 0) {
            throw new IllegalArgumentException("padrao invalido");
        }
        int n = h.length() / 2;
        if (n < 1 || n > 256) throw new IllegalArgumentException("padrao invalido");
        byte[] bytes = new byte[n];
        byte[] mask = new byte[n];
        for (int i = 0; i < n; i++) {
            char c1 = h.charAt(i * 2);
            char c2 = h.charAt(i * 2 + 1);
            if (c1 == '?' && c2 == '?') {
                bytes[i] = 0;
                mask[i] = 0;
            } else {
                int a = hexVal(c1);
                int b = hexVal(c2);
                if (a < 0 || b < 0) throw new IllegalArgumentException("padrao invalido");
                bytes[i] = (byte) ((a << 4) | b);
                mask[i] = 1;
            }
        }
        Pat p = new Pat();
        p.bytes = bytes;
        p.mask = mask;
        return p;
    }

    private static Pat parseStringPat(String ty, String value) {
        if (value == null || value.length() == 0) {
            throw new IllegalArgumentException("valor obrigatorio");
        }
        if (value.length() > 256) throw new IllegalArgumentException("texto muito longo");
        byte[] bytes;
        if ("utf16".equals(ty)) {
            bytes = new byte[value.length() * 2];
            for (int i = 0; i < value.length(); i++) {
                char c = value.charAt(i);
                bytes[i * 2] = (byte) (c & 0xff);
                bytes[i * 2 + 1] = (byte) ((c >>> 8) & 0xff);
            }
        } else {
            try {
                bytes = value.getBytes("UTF-8");
            } catch (Throwable t) {
                throw new IllegalArgumentException("texto invalido");
            }
            if (bytes.length == 0) throw new IllegalArgumentException("valor obrigatorio");
        }
        Pat p = new Pat();
        p.bytes = bytes;
        p.mask = allOnes(bytes.length);
        return p;
    }

    private static Pat parsePattern(String ty, String value) {
        if ("aob".equals(ty)) return parseAob(value);
        if ("utf8".equals(ty) || "utf16".equals(ty)) return parseStringPat(ty, value);
        throw new IllegalArgumentException("tipo invalido");
    }

    private static boolean matchPattern(byte[] data, int off, byte[] pat, byte[] mask) {
        int n = pat.length;
        for (int i = 0; i < n; i++) {
            if (mask[i] != 0 && data[off + i] != pat[i]) return false;
        }
        return true;
    }

    private static String hexBytes(byte[] b, int off, int n) {
        if (b == null || n <= 0) return "";
        StringBuilder sb = new StringBuilder(n * 3);
        for (int i = 0; i < n; i++) {
            if (i > 0) sb.append(' ');
            int v = b[off + i] & 0xff;
            if (v < 16) sb.append('0');
            sb.append(Integer.toHexString(v).toUpperCase(Locale.US));
        }
        return sb.toString();
    }

    private static boolean isFloat(String type) {
        return "f32".equals(type) || "f64".equals(type);
    }

    private static long parseLongFlexible(String s) {
        s = s.trim();
        boolean neg = false;
        if (s.startsWith("-")) {
            neg = true;
            s = s.substring(1);
        } else if (s.startsWith("+")) {
            s = s.substring(1);
        }
        if (s.length() == 0) throw new NumberFormatException("numero invalido");
        long v;
        if (s.startsWith("0x") || s.startsWith("0X")) {
            if (s.length() <= 2) throw new NumberFormatException("numero invalido");
            v = Long.parseUnsignedLong(s.substring(2), 16);
        } else {
            try {
                v = Long.parseLong(s);
            } catch (NumberFormatException e) {
                v = Long.parseUnsignedLong(s, 10);
            }
        }
        return neg ? -v : v;
    }

    private static long parseBits(String type, String value) {
        if (value == null) throw new NumberFormatException("valor invalido");
        String t = value.trim();
        if (t.length() == 0) throw new NumberFormatException("valor invalido");
        if ("f32".equals(type)) {
            return ((long) Float.floatToRawIntBits(Float.parseFloat(t))) & 0xFFFFFFFFL;
        }
        if ("f64".equals(type)) {
            return Double.doubleToRawLongBits(Double.parseDouble(t));
        }
        long v = parseLongFlexible(t);
        if ("i32".equals(type)) return v & 0xFFFFFFFFL;
        if ("i16".equals(type)) return v & 0xFFFFL;
        if ("i8".equals(type)) return v & 0xFFL;
        return v;
    }

    private static long parseAddr(String s) {
        if (s == null) throw new NumberFormatException("endereco invalido");
        String t = s.trim();
        if (t.length() == 0) throw new NumberFormatException("endereco invalido");
        try {
            if (t.startsWith("0x") || t.startsWith("0X")) {
                if (t.length() <= 2) throw new NumberFormatException("endereco invalido");
                return Long.parseUnsignedLong(t.substring(2), 16);
            }
            if (t.startsWith("-")) return Long.parseLong(t);
            try {
                return Long.parseLong(t);
            } catch (NumberFormatException e) {
                return Long.parseUnsignedLong(t, 10);
            }
        } catch (NumberFormatException e) {
            throw new NumberFormatException("endereco invalido");
        }
    }

    private static long numLong(String type, long bits) {
        if ("i32".equals(type)) return (int) bits;
        if ("i16".equals(type)) return (short) bits;
        if ("i8".equals(type)) return (byte) bits;
        return bits;
    }

    private static double numDouble(String type, long bits) {
        if ("f32".equals(type)) return (double) Float.intBitsToFloat((int) bits);
        if ("f64".equals(type)) return Double.longBitsToDouble(bits);
        return (double) numLong(type, bits);
    }

    private static String valueToString(String type, long bits) {
        if ("f32".equals(type)) return Float.toString(Float.intBitsToFloat((int) bits));
        if ("f64".equals(type)) return Double.toString(Double.longBitsToDouble(bits));
        return Long.toString(numLong(type, bits));
    }

    private static long leToLong(byte[] b, int off, int n) {
        long v = 0L;
        for (int i = n - 1; i >= 0; i--) {
            v = (v << 8) | (b[off + i] & 0xffL);
        }
        return v;
    }

    private static byte[] leBytes(long bits, int size) {
        byte[] b = new byte[size];
        for (int i = 0; i < size; i++) {
            b[i] = (byte) ((bits >>> (8 * i)) & 0xffL);
        }
        return b;
    }

    private static long alignUp(long addr, int size) {
        long m = size - 1L;
        return (addr + m) & ~m;
    }

    // ---- regioes ----

    private static String cls(String name) {
        String n = name == null ? "" : name;
        if (n.indexOf("dalvik") >= 0) return "java";
        if (n.equals("[heap]") || n.indexOf("scudo") >= 0 || n.indexOf("libc_malloc") >= 0
                || n.indexOf("/dev/ashmem") >= 0 || n.indexOf("memfd") >= 0
                || n.indexOf("GWP-ASan") >= 0) return "native";
        if (n.indexOf("[stack]") >= 0 || n.indexOf("anon:stack") >= 0) return "stack";
        if (n.startsWith("/")) return "file";
        return "anon";
    }

    private static int clsIndex(String c) {
        if ("java".equals(c)) return 0;
        if ("native".equals(c)) return 1;
        if ("anon".equals(c)) return 2;
        if ("stack".equals(c)) return 3;
        if ("file".equals(c)) return 4;
        return -1;
    }

    private static int clsPriority(String c) {
        int i = clsIndex(c);
        return i < 0 ? 4 : i;
    }

    private static List<Reg> rwRegions() throws Exception {
        List<Reg> list = new ArrayList<Reg>();
        BufferedReader br = new BufferedReader(new InputStreamReader(
                new FileInputStream("/proc/self/maps"), "UTF-8"));
        try {
            String line;
            while ((line = br.readLine()) != null) {
                String t = line.trim();
                if (t.length() == 0) continue;
                String[] p = t.split("\\s+", 6);
                if (p.length < 2) continue;
                String range = p[0];
                int dash = range.indexOf('-');
                if (dash <= 0 || dash + 1 >= range.length()) continue;
                long start;
                long end;
                try {
                    start = Long.parseUnsignedLong(range.substring(0, dash), 16);
                    end = Long.parseUnsignedLong(range.substring(dash + 1), 16);
                } catch (Throwable e) {
                    continue;
                }
                if (!p[1].startsWith("rw")) continue;
                String name = p.length >= 6 ? p[5].trim() : "";
                Reg r = new Reg();
                r.start = start;
                r.end = end;
                r.name = name;
                r.cls = cls(name);
                list.add(r);
            }
        } finally {
            try { br.close(); } catch (Throwable ignored) {}
        }
        return list;
    }

    private static void sortByStart(List<Reg> list) {
        Collections.sort(list, new Comparator<Reg>() {
            public int compare(Reg x, Reg y) {
                if (x.start != y.start) return x.start < y.start ? -1 : 1;
                if (x.end != y.end) return x.end < y.end ? -1 : 1;
                return 0;
            }
        });
    }

    static String regions() {
        JSONObject out = new JSONObject();
        try {
            List<Reg> all = rwRegions();
            sortByStart(all);
            List<Reg> merged = new ArrayList<Reg>();
            for (int i = 0; i < all.size(); i++) {
                Reg r = all.get(i);
                if (r.end <= r.start) continue;
                if (!merged.isEmpty()) {
                    Reg last = merged.get(merged.size() - 1);
                    if ("anon".equals(last.cls) && "anon".equals(r.cls)
                            && last.name.equals(r.name) && last.end == r.start) {
                        last.end = r.end;
                        continue;
                    }
                }
                merged.add(r);
            }
            JSONArray arr = new JSONArray();
            int lim = Math.min(500, merged.size());
            for (int i = 0; i < lim; i++) {
                Reg r = merged.get(i);
                JSONObject o = new JSONObject();
                o.put("start", "0x" + Long.toHexString(r.start));
                o.put("end", "0x" + Long.toHexString(r.end));
                o.put("size", r.end - r.start);
                o.put("cls", r.cls);
                o.put("name", r.name);
                o.put("rw", true);
                arr.put(o);
            }
            out.put("ok", true);
            out.put("count", merged.size());
            out.put("regions", arr);
            return out.toString();
        } catch (Throwable t) {
            return err(String.valueOf(t));
        }
    }

    // ---- scan ----

    private static boolean[] parseRegionFilter(String region) {
        String s = region == null ? "" : region.trim().toLowerCase(Locale.US);
        boolean[] allow = new boolean[5];
        if (s.length() == 0 || "default".equals(s)) {
            allow[0] = true;
            allow[1] = true;
            allow[2] = true;
            allow[3] = true;
            return allow;
        }
        if ("all".equals(s)) {
            allow[0] = true;
            allow[1] = true;
            allow[2] = true;
            allow[3] = true;
            allow[4] = true;
            return allow;
        }
        String[] toks = s.split(",");
        int n = 0;
        for (int i = 0; i < toks.length; i++) {
            String x = toks[i].trim();
            if (x.length() == 0) continue;
            int idx = clsIndex(x);
            if (idx < 0) throw new IllegalArgumentException("regiao invalida: " + x);
            allow[idx] = true;
            n++;
        }
        if (n == 0) throw new IllegalArgumentException("regiao invalida");
        return allow;
    }

    private static List<Reg> selectRegions(String region, int minSize) throws Exception {
        boolean[] allow = parseRegionFilter(region);
        List<Reg> all = rwRegions();
        final List<Reg> regs = new ArrayList<Reg>();
        for (int i = 0; i < all.size(); i++) {
            Reg r = all.get(i);
            int ci = clsIndex(r.cls);
            if (ci < 0 || !allow[ci]) continue;
            if (r.end <= r.start || r.end - r.start < minSize) continue;
            regs.add(r);
        }
        Collections.sort(regs, new Comparator<Reg>() {
            public int compare(Reg x, Reg y) {
                int px = clsPriority(x.cls);
                int py = clsPriority(y.cls);
                if (px != py) return px - py;
                return x.start < y.start ? -1 : (x.start > y.start ? 1 : 0);
            }
        });
        return regs;
    }

    private static long parseRange(String s, long dflt) {
        if (s == null || s.trim().length() == 0) return dflt;
        try {
            long v = parseLongFlexible(s.trim());
            if (v < 0) v = -v;
            if (v > 0x100000L) v = 0x100000L;
            return v;
        } catch (Throwable t) {
            return dflt;
        }
    }

    private static int ptrSize() {
        try { return android.os.Process.is64Bit() ? 8 : 4; } catch (Throwable t) { return 8; }
    }

    private static long broadcastByte(int b, int size) {
        long x = 0L;
        for (int i = 0; i < size; i++) x |= ((long) (b & 0xff)) << (8 * i);
        return x;
    }

    private static void addMatch(long addr, long bits) {
        if (sCount >= sLimit) return;
        if (sCount >= sAddr.length) {
            long nl = (long) sAddr.length * 2L;
            if (nl > sLimit) nl = sLimit;
            int ncap = (int) Math.max((long) sCount + 1L, nl);
            if (ncap > sLimit) ncap = sLimit;
            if (ncap <= sCount) return;
            sAddr = Arrays.copyOf(sAddr, ncap);
            sBits = Arrays.copyOf(sBits, ncap);
        }
        sAddr[sCount] = addr;
        sBits[sCount] = bits;
        sCount++;
    }

    private static void scanBlock(long cur, byte[] buf, int len, int size, long target) {
        if (size == 1) {
            for (int i = 0; i + 1 <= len; i++) {
                long v = buf[i] & 0xffL;
                if (v == target) {
                    addMatch(cur + i, v);
                    if (sCount >= MAX_MATCHES) {
                        sTruncated = true;
                        return;
                    }
                }
            }
        } else if (size == 2) {
            for (int i = 0; i + 2 <= len; i += 2) {
                long v = (buf[i] & 0xffL) | ((buf[i + 1] & 0xffL) << 8);
                if (v == target) {
                    addMatch(cur + i, v);
                    if (sCount >= MAX_MATCHES) {
                        sTruncated = true;
                        return;
                    }
                }
            }
        } else if (size == 4) {
            for (int i = 0; i + 4 <= len; i += 4) {
                long v = (buf[i] & 0xffL) | ((buf[i + 1] & 0xffL) << 8)
                        | ((buf[i + 2] & 0xffL) << 16) | ((buf[i + 3] & 0xffL) << 24);
                if (v == target) {
                    addMatch(cur + i, v);
                    if (sCount >= MAX_MATCHES) {
                        sTruncated = true;
                        return;
                    }
                }
            }
        } else {
            for (int i = 0; i + 8 <= len; i += 8) {
                long v = (buf[i] & 0xffL) | ((buf[i + 1] & 0xffL) << 8)
                        | ((buf[i + 2] & 0xffL) << 16) | ((buf[i + 3] & 0xffL) << 24)
                        | ((buf[i + 4] & 0xffL) << 32) | ((buf[i + 5] & 0xffL) << 40)
                        | ((buf[i + 6] & 0xffL) << 48) | ((buf[i + 7] & 0xffL) << 56);
                if (v == target) {
                    addMatch(cur + i, v);
                    if (sCount >= MAX_MATCHES) {
                        sTruncated = true;
                        return;
                    }
                }
            }
        }
    }

    private static void scanPatternBlock(long cur, byte[] buf, int len, byte[] pat, byte[] mask) {
        int plen = pat.length;
        if (plen <= 0 || len < plen) return;
        int anchor = -1;
        for (int i = 0; i < plen; i++) {
            if (mask[i] != 0) {
                anchor = i;
                break;
            }
        }
        int limit = len - plen;
        if (anchor >= 0) {
            byte av = pat[anchor];
            for (int i = 0; i <= limit; i++) {
                if (buf[i + anchor] != av) continue;
                boolean ok = true;
                for (int j = 0; j < plen; j++) {
                    if (mask[j] != 0 && buf[i + j] != pat[j]) {
                        ok = false;
                        break;
                    }
                }
                if (ok) {
                    addMatch(cur + i, 0L);
                    if (sCount >= MAX_MATCHES) {
                        sTruncated = true;
                        return;
                    }
                }
            }
        } else {
            for (int i = 0; i <= limit; i++) {
                addMatch(cur + i, 0L);
                if (sCount >= MAX_MATCHES) {
                    sTruncated = true;
                    return;
                }
            }
        }
    }

    private static long scanPatternRange(RandomAccessFile raf, byte[] buf, long start, long end,
            int chunkSize, byte[] pat, byte[] mask, long maxRead) {
        int plen = pat.length;
        if (plen <= 0 || end - start < plen || maxRead < plen) {
            if (end - start >= plen && maxRead < plen) sTruncated = true;
            return 0L;
        }
        long cur = start;
        long used = 0L;
        while (cur + plen <= end && sCount < MAX_MATCHES) {
            long left = maxRead - used;
            if (left < plen) {
                sTruncated = true;
                break;
            }
            long avail = end - cur;
            long wantL = Math.min((long) chunkSize, Math.min(avail, left));
            int want = (int) wantL;
            if (want < plen) break;
            if (!tryRead(raf, cur, buf, want)) {
                if (chunkSize > 4096) {
                    used += scanPatternRange(raf, buf, cur, end, 4096, pat, mask, maxRead - used);
                    break;
                }
                long adv = (long) want - (long) (plen - 1);
                if (adv < 1L) adv = 1L;
                cur += adv;
                continue;
            }
            scanPatternBlock(cur, buf, want, pat, mask);
            used += want;
            if (sCount >= MAX_MATCHES) break;
            if (cur + want >= end) break;
            long step = (long) want - (long) (plen - 1);
            if (step < 1L) step = 1L;
            cur += step;
        }
        return used;
    }

    private static boolean tryRead(RandomAccessFile raf, long pos, byte[] buf, int len) {
        try {
            raf.seek(pos);
            raf.readFully(buf, 0, len);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    static String scan(String type, String value, String region) {
        JSONObject out = new JSONObject();
        long t0 = System.currentTimeMillis();
        try {
            String ty = normType(type);
            if (ty == null) return err("tipo invalido");
            boolean patType = isPatType(ty);
            int size;
            long target = 0L;
            Pat pp = null;
            if (patType) {
                pp = parsePattern(ty, value);
                size = pp.bytes.length;
            } else {
                size = sizeOf(ty);
                target = parseBits(ty, value);
            }
            boolean[] allow = parseRegionFilter(region);
            List<Reg> all = rwRegions();
            final List<Reg> regs = new ArrayList<Reg>();
            for (int i = 0; i < all.size(); i++) {
                Reg r = all.get(i);
                int ci = clsIndex(r.cls);
                if (ci < 0 || !allow[ci]) continue;
                if (r.end <= r.start || r.end - r.start < size) continue;
                regs.add(r);
            }
            Collections.sort(regs, new Comparator<Reg>() {
                public int compare(Reg x, Reg y) {
                    int px = clsPriority(x.cls);
                    int py = clsPriority(y.cls);
                    if (px != py) return px - py;
                    return x.start < y.start ? -1 : (x.start > y.start ? 1 : 0);
                }
            });
            sCount = 0;
            sTruncated = false;
            sIndex = -1;
            sLimit = MAX_MATCHES;
            sType = ty;
            if (patType) {
                sPat = pp.bytes;
                sMask = pp.mask;
            } else {
                sPat = null;
                sMask = null;
            }
            long bytesScanned = 0L;
            int regionCount = 0;
            RandomAccessFile raf = openSelfMem("r");
            try {
                byte[] buf = new byte[CHUNK];
                if (patType) {
                    int plen = pp.bytes.length;
                    for (int ri = 0; ri < regs.size(); ri++) {
                        if (sCount >= MAX_MATCHES) {
                            sTruncated = true;
                            break;
                        }
                        if (bytesScanned >= MAX_SCAN_BYTES) {
                            sTruncated = true;
                            break;
                        }
                        Reg reg = regs.get(ri);
                        if (reg.end - reg.start < plen) continue;
                        long remaining = MAX_SCAN_BYTES - bytesScanned;
                        if (remaining < plen) {
                            sTruncated = true;
                            break;
                        }
                        regionCount++;
                        long used = scanPatternRange(raf, buf, reg.start, reg.end, CHUNK,
                                pp.bytes, pp.mask, remaining);
                        bytesScanned += used;
                    }
                } else {
                for (int ri = 0; ri < regs.size(); ri++) {
                    if (sCount >= MAX_MATCHES) {
                        sTruncated = true;
                        break;
                    }
                    if (bytesScanned >= MAX_SCAN_BYTES) {
                        sTruncated = true;
                        break;
                    }
                    Reg reg = regs.get(ri);
                    long cur = alignUp(reg.start, size);
                    long end = reg.end;
                    if (cur + size > end) continue;
                    long avail = MAX_SCAN_BYTES - bytesScanned;
                    long maxEnd = cur + avail;
                    boolean limited = false;
                    if (maxEnd < end) {
                        end = maxEnd;
                        limited = true;
                    }
                    regionCount++;
                    while (cur + size <= end && sCount < MAX_MATCHES) {
                        int want = (int) Math.min((long) CHUNK, end - cur);
                        want = (want / size) * size;
                        if (want < size) break;
                        if (tryRead(raf, cur, buf, want)) {
                            scanBlock(cur, buf, want, size, target);
                            bytesScanned += want;
                        } else {
                            int done = 0;
                            while (done + size <= want && sCount < MAX_MATCHES) {
                                int n = Math.min(4096, want - done);
                                n = (n / size) * size;
                                if (n < size) break;
                                if (tryRead(raf, cur + done, buf, n)) {
                                    scanBlock(cur + done, buf, n, size, target);
                                    bytesScanned += n;
                                }
                                done += n;
                            }
                        }
                        cur += want;
                        if (sCount >= MAX_MATCHES) {
                            sTruncated = true;
                            break;
                        }
                        if (bytesScanned >= MAX_SCAN_BYTES) {
                            sTruncated = true;
                            break;
                        }
                    }
                    if (sCount >= MAX_MATCHES) break;
                    if (limited) {
                        sTruncated = true;
                        break;
                    }
                    if (bytesScanned >= MAX_SCAN_BYTES) {
                        sTruncated = true;
                        break;
                    }
                }
                }
            } finally {
                try { raf.close(); } catch (Throwable ignored) {}
            }
            double mb = Math.round(bytesScanned * 10.0 / 1048576.0) / 10.0;
            out.put("ok", true);
            out.put("type", ty);
            out.put("count", sCount);
            out.put("truncated", sTruncated);
            out.put("ms", System.currentTimeMillis() - t0);
            out.put("scannedMb", mb);
            out.put("regions", regionCount);
            return out.toString();
        } catch (Throwable t) {
            return err(String.valueOf(t));
        }
    }

    // ---- fuzzy seed (unknown initial value) ----

    private static void scanAllBlock(long cur, byte[] buf, int len, int size) {
        for (int i = 0; i + size <= len; i += size) {
            if (sCount >= sLimit) { sTruncated = true; return; }
            addMatch(cur + i, leToLong(buf, i, size));
        }
    }

    static String scanAll(String type, String region, String maxStr) {
        JSONObject out = new JSONObject();
        long t0 = System.currentTimeMillis();
        try {
            String ty = normType(type);
            if (ty == null || isPatType(ty)) return err("tipo numerico obrigatorio");
            int size = sizeOf(ty);
            int lim = MAX_MATCHES;
            if (maxStr != null && maxStr.trim().length() > 0) {
                try {
                    int v = Integer.parseInt(maxStr.trim());
                    if (v >= 1000 && v <= 4000000) lim = v;
                } catch (Throwable ignored) {}
            }
            List<Reg> regs = selectRegions(region, size);
            sLimit = lim;
            sCount = 0;
            sTruncated = false;
            sIndex = -1;
            sType = ty;
            sPat = null;
            sMask = null;
            long bytesScanned = 0L;
            int regionCount = 0;
            RandomAccessFile raf = openSelfMem("r");
            try {
                byte[] buf = new byte[CHUNK];
                for (int ri = 0; ri < regs.size(); ri++) {
                    if (sCount >= lim) { sTruncated = true; break; }
                    if (bytesScanned >= MAX_SCAN_BYTES) { sTruncated = true; break; }
                    Reg reg = regs.get(ri);
                    long cur = alignUp(reg.start, size);
                    long end = Math.min(reg.end, cur + (MAX_SCAN_BYTES - bytesScanned));
                    if (cur + size > end) continue;
                    regionCount++;
                    while (cur + size <= end && sCount < lim) {
                        int want = (int) Math.min((long) CHUNK, end - cur);
                        want = (want / size) * size;
                        if (want < size) break;
                        if (tryRead(raf, cur, buf, want)) {
                            scanAllBlock(cur, buf, want, size);
                            bytesScanned += want;
                        } else {
                            int done = 0;
                            while (done + size <= want && sCount < lim) {
                                int n = Math.min(4096, want - done);
                                n = (n / size) * size;
                                if (n < size) break;
                                if (tryRead(raf, cur + done, buf, n)) {
                                    scanAllBlock(cur + done, buf, n, size);
                                    bytesScanned += n;
                                }
                                done += n;
                            }
                        }
                        cur += want;
                    }
                }
            } finally {
                try { raf.close(); } catch (Throwable ignored) {}
            }
            if (sCount >= lim) sTruncated = true;
            double mb = Math.round(bytesScanned * 10.0 / 1048576.0) / 10.0;
            out.put("ok", true);
            out.put("type", ty);
            out.put("mode", "all");
            out.put("count", sCount);
            out.put("truncated", sTruncated);
            out.put("ms", System.currentTimeMillis() - t0);
            out.put("scannedMb", mb);
            out.put("regions", regionCount);
            return out.toString();
        } catch (Throwable t) {
            return err(String.valueOf(t));
        }
    }

    // ---- group scan (adjacent values, * = wildcard) ----

    private static void scanGroupBlock(long cur, byte[] buf, int len, int size,
            long[] vals, boolean[] wild, int total, long firstBits) {
        for (int i = 0; i + total <= len; i += size) {
            boolean ok = true;
            for (int k = 0; k < vals.length; k++) {
                if (wild[k]) continue;
                if (leToLong(buf, i + k * size, size) != vals[k]) { ok = false; break; }
            }
            if (ok) {
                addMatch(cur + i, firstBits);
                if (sCount >= sLimit) { sTruncated = true; return; }
            }
        }
    }

    static String scanGroup(String type, String value, String region) {
        JSONObject out = new JSONObject();
        long t0 = System.currentTimeMillis();
        try {
            String ty = normType(type);
            if (ty == null || isPatType(ty)) return err("tipo numerico obrigatorio");
            if (value == null || value.trim().length() == 0) return err("informe os valores separados por virgula");
            String[] toks = value.split(",");
            if (toks.length < 2) return err("use pelo menos 2 valores (ex.: 100,50,25)");
            if (toks.length > 32) return err("maximo 32 valores");
            int size = sizeOf(ty);
            long[] vals = new long[toks.length];
            boolean[] wild = new boolean[toks.length];
            long firstBits = 0L;
            boolean hasFirst = false;
            for (int i = 0; i < toks.length; i++) {
                String x = toks[i].trim();
                if ("*".equals(x) || x.length() == 0) { wild[i] = true; continue; }
                vals[i] = parseBits(ty, x);
                if (!hasFirst) { firstBits = vals[i]; hasFirst = true; }
            }
            if (!hasFirst) return err("pelo menos um valor concreto");
            final int total = toks.length * size;
            List<Reg> regs = selectRegions(region, total);
            sLimit = MAX_MATCHES;
            sCount = 0;
            sTruncated = false;
            sIndex = -1;
            sType = "group:" + ty;
            sPat = null;
            sMask = null;
            long bytesScanned = 0L;
            int regionCount = 0;
            RandomAccessFile raf = openSelfMem("r");
            try {
                byte[] buf = new byte[CHUNK];
                for (int ri = 0; ri < regs.size(); ri++) {
                    if (sCount >= sLimit) { sTruncated = true; break; }
                    if (bytesScanned >= MAX_SCAN_BYTES) { sTruncated = true; break; }
                    Reg reg = regs.get(ri);
                    long cur = alignUp(reg.start, size);
                    long end = Math.min(reg.end, cur + (MAX_SCAN_BYTES - bytesScanned));
                    if (cur + total > end) continue;
                    regionCount++;
                    while (cur + total <= end && sCount < sLimit) {
                        int want = (int) Math.min((long) CHUNK, end - cur);
                        want = (want / size) * size;
                        if (want < total) break;
                        if (tryRead(raf, cur, buf, want)) {
                            scanGroupBlock(cur, buf, want, size, vals, wild, total, firstBits);
                            int adv = want - total + size;
                            if (adv < size) adv = size;
                            bytesScanned += Math.min(want, adv);
                            cur += adv;
                        } else {
                            int step = 4096;
                            if (want > step) want = step;
                            want = (want / size) * size;
                            if (want < total) break;
                            if (tryRead(raf, cur, buf, want)) {
                                scanGroupBlock(cur, buf, want, size, vals, wild, total, firstBits);
                                int adv = want - total + size;
                                if (adv < size) adv = size;
                                bytesScanned += Math.min(want, adv);
                                cur += adv;
                            } else {
                                cur += size;
                            }
                        }
                    }
                }
            } finally {
                try { raf.close(); } catch (Throwable ignored) {}
            }
            if (sCount >= sLimit) sTruncated = true;
            double mb = Math.round(bytesScanned * 10.0 / 1048576.0) / 10.0;
            out.put("ok", true);
            out.put("type", sType);
            out.put("mode", "group");
            out.put("count", sCount);
            out.put("truncated", sTruncated);
            out.put("ms", System.currentTimeMillis() - t0);
            out.put("scannedMb", mb);
            out.put("regions", regionCount);
            return out.toString();
        } catch (Throwable t) {
            return err(String.valueOf(t));
        }
    }

    // ---- xor scan (single byte key XOR over all bytes of the value) ----

    private static void scanXorBlock(long cur, byte[] buf, int len, int size, long target) {
        for (int i = 0; i + size <= len; i += size) {
            long v = leToLong(buf, i, size);
            long d = v ^ target;
            int b0 = (int) (d & 0xff);
            if (d == broadcastByte(b0, size)) {
                addMatch(cur + i, b0);
                if (sCount >= sLimit) { sTruncated = true; return; }
            }
        }
    }

    static String scanXor(String type, String value, String region) {
        JSONObject out = new JSONObject();
        long t0 = System.currentTimeMillis();
        try {
            String ty = normType(type);
            if (ty == null || isPatType(ty)) return err("tipo numerico obrigatorio");
            long target = parseBits(ty, value);
            int size = sizeOf(ty);
            List<Reg> regs = selectRegions(region, size);
            sLimit = MAX_MATCHES;
            sCount = 0;
            sTruncated = false;
            sIndex = -1;
            sType = "xor:" + ty;
            sPat = null;
            sMask = null;
            long bytesScanned = 0L;
            int regionCount = 0;
            RandomAccessFile raf = openSelfMem("r");
            try {
                byte[] buf = new byte[CHUNK];
                for (int ri = 0; ri < regs.size(); ri++) {
                    if (sCount >= sLimit) { sTruncated = true; break; }
                    if (bytesScanned >= MAX_SCAN_BYTES) { sTruncated = true; break; }
                    Reg reg = regs.get(ri);
                    long cur = alignUp(reg.start, size);
                    long end = Math.min(reg.end, cur + (MAX_SCAN_BYTES - bytesScanned));
                    if (cur + size > end) continue;
                    regionCount++;
                    while (cur + size <= end && sCount < sLimit) {
                        int want = (int) Math.min((long) CHUNK, end - cur);
                        want = (want / size) * size;
                        if (want < size) break;
                        if (tryRead(raf, cur, buf, want)) {
                            scanXorBlock(cur, buf, want, size, target);
                            bytesScanned += want;
                        } else {
                            int done = 0;
                            while (done + size <= want && sCount < sLimit) {
                                int n = Math.min(4096, want - done);
                                n = (n / size) * size;
                                if (n < size) break;
                                if (tryRead(raf, cur + done, buf, n)) {
                                    scanXorBlock(cur + done, buf, n, size, target);
                                    bytesScanned += n;
                                }
                                done += n;
                            }
                        }
                        cur += want;
                    }
                }
            } finally {
                try { raf.close(); } catch (Throwable ignored) {}
            }
            if (sCount >= sLimit) sTruncated = true;
            double mb = Math.round(bytesScanned * 10.0 / 1048576.0) / 10.0;
            out.put("ok", true);
            out.put("type", sType);
            out.put("mode", "xor");
            out.put("count", sCount);
            out.put("truncated", sTruncated);
            out.put("ms", System.currentTimeMillis() - t0);
            out.put("scannedMb", mb);
            out.put("regions", regionCount);
            return out.toString();
        } catch (Throwable t) {
            return err(String.valueOf(t));
        }
    }

    // ---- pointer scan (find pointers that land in [addr-range, addr+range]) ----

    private static void scanPtrBlock(long cur, byte[] buf, int len, int ps, long lo, long hi) {
        for (int i = 0; i + ps <= len; i += ps) {
            long v = leToLong(buf, i, ps);
            if (v >= lo && v <= hi) {
                addMatch(cur + i, v);
                if (sCount >= sLimit) { sTruncated = true; return; }
            }
        }
    }

    static String scanPointer(String addrStr, String rangeStr, String region) {
        JSONObject out = new JSONObject();
        long t0 = System.currentTimeMillis();
        try {
            long target = parseAddr(addrStr);
            long range = parseRange(rangeStr, 0L);
            long lo = target - range;
            long hi = target + range;
            if (lo < 0) lo = 0;
            int ps = ptrSize();
            String reg = (region == null || region.trim().length() == 0) ? "all" : region;
            List<Reg> regs = selectRegions(reg, ps);
            sLimit = MAX_MATCHES;
            sCount = 0;
            sTruncated = false;
            sIndex = -1;
            sType = "ptr";
            sPtrTarget = target;
            sPat = null;
            sMask = null;
            long bytesScanned = 0L;
            int regionCount = 0;
            RandomAccessFile raf = openSelfMem("r");
            try {
                byte[] buf = new byte[CHUNK];
                for (int ri = 0; ri < regs.size(); ri++) {
                    if (sCount >= sLimit) { sTruncated = true; break; }
                    if (bytesScanned >= MAX_SCAN_BYTES) { sTruncated = true; break; }
                    Reg r = regs.get(ri);
                    long cur = alignUp(r.start, ps);
                    long end = Math.min(r.end, cur + (MAX_SCAN_BYTES - bytesScanned));
                    if (cur + ps > end) continue;
                    regionCount++;
                    while (cur + ps <= end && sCount < sLimit) {
                        int want = (int) Math.min((long) CHUNK, end - cur);
                        want = (want / ps) * ps;
                        if (want < ps) break;
                        if (tryRead(raf, cur, buf, want)) {
                            scanPtrBlock(cur, buf, want, ps, lo, hi);
                            bytesScanned += want;
                        } else {
                            int done = 0;
                            while (done + ps <= want && sCount < sLimit) {
                                int n = Math.min(4096, want - done);
                                n = (n / ps) * ps;
                                if (n < ps) break;
                                if (tryRead(raf, cur + done, buf, n)) {
                                    scanPtrBlock(cur + done, buf, n, ps, lo, hi);
                                    bytesScanned += n;
                                }
                                done += n;
                            }
                        }
                        cur += want;
                    }
                }
            } finally {
                try { raf.close(); } catch (Throwable ignored) {}
            }
            if (sCount >= sLimit) sTruncated = true;
            double mb = Math.round(bytesScanned * 10.0 / 1048576.0) / 10.0;
            out.put("ok", true);
            out.put("type", "ptr");
            out.put("mode", "pointer");
            out.put("target", "0x" + Long.toHexString(target));
            out.put("range", range);
            out.put("count", sCount);
            out.put("truncated", sTruncated);
            out.put("ms", System.currentTimeMillis() - t0);
            out.put("scannedMb", mb);
            out.put("regions", regionCount);
            return out.toString();
        } catch (Throwable t) {
            return err(String.valueOf(t));
        }
    }

    // ---- pointer chain (bounded pointer map + BFS up to 4 levels) ----

    private static final int PMAP_CAP = 2000000;

    private static final class PNode {
        final long addr;
        final int parent;
        final long delta;
        PNode(long addr, int parent, long delta) { this.addr = addr; this.parent = parent; this.delta = delta; }
    }

    private static boolean inAnyRegion(Reg[] sorted, long v) {
        int lo = 0, hi = sorted.length - 1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            Reg r = sorted[mid];
            if (v < r.start) hi = mid - 1;
            else if (v >= r.end) lo = mid + 1;
            else return true;
        }
        return false;
    }

    private static Reg regionAt(List<Reg> all, long addr) {
        for (int i = 0; i < all.size(); i++) {
            Reg r = all.get(i);
            if (addr >= r.start && addr < r.end) return r;
        }
        return null;
    }

    private static int nearestTarget(long[] addrs, int[] idx, long v, long range) {
        int lo = 0, hi = addrs.length - 1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            long a = addrs[mid];
            if (a < v) lo = mid + 1;
            else if (a > v) hi = mid - 1;
            else return idx[mid];
        }
        int best = -1;
        long bestD = Long.MAX_VALUE;
        if (lo < addrs.length) {
            long d = addrs[lo] - v;
            if (d >= 0 && d <= range && d < bestD) { bestD = d; best = idx[lo]; }
        }
        if (lo - 1 >= 0) {
            long d = v - addrs[lo - 1];
            if (d >= 0 && d <= range && d < bestD) { bestD = d; best = idx[lo - 1]; }
        }
        return best;
    }

    private static int rankCls(String c) {
        if ("file".equals(c)) return 0;
        if ("anon".equals(c)) return 1;
        if ("stack".equals(c)) return 2;
        if ("native".equals(c)) return 3;
        if ("java".equals(c)) return 4;
        return 5;
    }

    static String pointerChain(String addrStr, String depthStr, String rangeStr, String regionStr) {
        JSONObject out = new JSONObject();
        long t0 = System.currentTimeMillis();
        try {
            long target = parseAddr(addrStr);
            int depth = 3;
            if (depthStr != null && depthStr.trim().length() > 0) {
                try { depth = Integer.parseInt(depthStr.trim()); } catch (Throwable ignored) { depth = 3; }
            }
            if (depth < 1) depth = 1;
            if (depth > 4) depth = 4;
            long range = parseRange(rangeStr, 0x100L);
            String region = (regionStr == null || regionStr.trim().length() == 0) ? "all" : regionStr;
            int ps = ptrSize();

            final List<Reg> all = rwRegions();
            Reg[] sortedAll = all.toArray(new Reg[all.size()]);
            Arrays.sort(sortedAll, new Comparator<Reg>() {
                public int compare(Reg x, Reg y) { return x.start < y.start ? -1 : (x.start > y.start ? 1 : 0); }
            });
            if (sortedAll.length == 0) return err("sem regioes rw");
            List<Reg> regs = selectRegions(region, ps);

            long[] loc = new long[65536];
            long[] val = new long[65536];
            int n = 0;
            boolean pmapTrunc = false;
            long bytesScanned = 0L;
            RandomAccessFile raf = openSelfMem("r");
            try {
                byte[] buf = new byte[CHUNK];
                for (int ri = 0; ri < regs.size(); ri++) {
                    if (n >= PMAP_CAP) { pmapTrunc = true; break; }
                    if (bytesScanned >= MAX_SCAN_BYTES) { pmapTrunc = true; break; }
                    Reg reg = regs.get(ri);
                    long cur = alignUp(reg.start, ps);
                    long end = Math.min(reg.end, cur + (MAX_SCAN_BYTES - bytesScanned));
                    if (cur + ps > end) continue;
                    while (cur + ps <= end && n < PMAP_CAP) {
                        int want = (int) Math.min((long) CHUNK, end - cur);
                        want = (want / ps) * ps;
                        if (want < ps) break;
                        if (!tryRead(raf, cur, buf, want)) {
                            if (want > 4096) {
                                want = 4096;
                                want = (want / ps) * ps;
                                if (want < ps || !tryRead(raf, cur, buf, want)) { cur += want; continue; }
                            } else {
                                cur += want;
                                continue;
                            }
                        }
                        for (int i = 0; i + ps <= want; i += ps) {
                            long v = leToLong(buf, i, ps);
                            if (!inAnyRegion(sortedAll, v)) continue;
                            if (n >= PMAP_CAP) { pmapTrunc = true; break; }
                            if (n >= loc.length) {
                                int cap = loc.length * 2;
                                if (cap > PMAP_CAP) cap = PMAP_CAP;
                                loc = Arrays.copyOf(loc, cap);
                                val = Arrays.copyOf(val, cap);
                            }
                            loc[n] = cur + i;
                            val[n] = v;
                            n++;
                        }
                        bytesScanned += want;
                        cur += want;
                    }
                }
            } finally {
                try { raf.close(); } catch (Throwable ignored) {}
            }

            ArrayList<PNode> nodes = new ArrayList<PNode>();
            nodes.add(new PNode(target, -1, 0L));
            int levelStart = 0;
            int levelEnd = 1;
            int chainStart = 1;
            int chainEnd = 1;
            boolean chainTrunc = false;
            final int PER_LEVEL = 4000;
            for (int lvl = 1; lvl <= depth; lvl++) {
                int cnt = levelEnd - levelStart;
                if (cnt <= 0) break;
                long[][] pairs = new long[cnt][2];
                for (int i = 0; i < cnt; i++) {
                    pairs[i][0] = nodes.get(levelStart + i).addr;
                    pairs[i][1] = levelStart + i;
                }
                Arrays.sort(pairs, new Comparator<long[]>() {
                    public int compare(long[] a, long[] b) { return a[0] < b[0] ? -1 : (a[0] > b[0] ? 1 : 0); }
                });
                long[] tAddrs = new long[cnt];
                int[] tIdx = new int[cnt];
                for (int i = 0; i < cnt; i++) { tAddrs[i] = pairs[i][0]; tIdx[i] = (int) pairs[i][1]; }
                java.util.HashSet<Long> seen = new java.util.HashSet<Long>();
                int added = 0;
                for (int i = 0; i < n; i++) {
                    int ti = nearestTarget(tAddrs, tIdx, val[i], range);
                    if (ti < 0) continue;
                    long owner = loc[i];
                    if (owner == target) continue;
                    Long boxed = Long.valueOf(owner);
                    if (seen.contains(boxed)) continue;
                    seen.add(boxed);
                    nodes.add(new PNode(owner, ti, nodes.get(ti).addr - val[i]));
                    added++;
                    if (added >= PER_LEVEL) { chainTrunc = true; break; }
                }
                if (added == 0) break;
                int nextStart = levelEnd;
                int nextEnd = nodes.size();
                levelStart = nextStart;
                levelEnd = nextEnd;
                chainStart = nextStart;
                chainEnd = nextEnd;
            }

            JSONArray chains = new JSONArray();
            if (chainEnd > chainStart) {
                ArrayList<Integer> order = new ArrayList<Integer>();
                for (int i = chainStart; i < chainEnd; i++) order.add(Integer.valueOf(i));
                Collections.sort(order, new Comparator<Integer>() {
                    public int compare(Integer ia, Integer ib) {
                        Reg ra = regionAt(all, nodes.get(ia.intValue()).addr);
                        Reg rb = regionAt(all, nodes.get(ib.intValue()).addr);
                        int pa = rankCls(ra == null ? "" : ra.cls);
                        int pb = rankCls(rb == null ? "" : rb.cls);
                        if (pa != pb) return pa - pb;
                        return ia.intValue() - ib.intValue();
                    }
                });
                int limit = Math.min(100, order.size());
                for (int k = 0; k < limit; k++) {
                    int ni = order.get(k).intValue();
                    PNode head = nodes.get(ni);
                    PNode cur = head;
                    JSONArray offs = new JSONArray();
                    int guard = 0;
                    while (cur.parent >= 0 && guard++ < 8) {
                        offs.put(cur.delta);
                        cur = nodes.get(cur.parent);
                    }
                    Reg rr = regionAt(all, head.addr);
                    JSONObject c = new JSONObject();
                    c.put("base", "0x" + Long.toHexString(head.addr));
                    c.put("offsets", offs);
                    c.put("levels", offs.length());
                    c.put("cls", rr == null ? "?" : rr.cls);
                    c.put("region", rr == null ? "" : rr.name);
                    chains.put(c);
                }
            }
            double mb = Math.round(bytesScanned * 10.0 / 1048576.0) / 10.0;
            out.put("ok", true);
            out.put("mode", "chain");
            out.put("target", "0x" + Long.toHexString(target));
            out.put("depth", depth);
            out.put("range", range);
            out.put("pointers", n);
            out.put("scannedMb", mb);
            out.put("pmapTruncated", pmapTrunc);
            out.put("chainsTruncated", chainTrunc);
            out.put("totalChains", Math.max(0, chainEnd - chainStart));
            out.put("count", chains.length());
            out.put("chains", chains);
            out.put("ms", System.currentTimeMillis() - t0);
            return out.toString();
        } catch (Throwable t) {
            return err(String.valueOf(t));
        }
    }

    // ---- filter ----

    static String filter(String op, String value) {
        JSONObject out = new JSONObject();
        long t0 = System.currentTimeMillis();
        try {
            String st = sType;
            if (st != null && (st.startsWith("xor:") || st.startsWith("group:") || "ptr".equals(st))) {
                return err("filtro indisponivel para o modo atual — refaca a busca");
            }
            String o = op == null ? "" : op.trim().toLowerCase(Locale.US);
            if (o.length() == 0) o = "eq";
            boolean needVal = "eq".equals(o) || "ne".equals(o) || "gt".equals(o)
                    || "lt".equals(o) || "ge".equals(o) || "le".equals(o);
            boolean noVal = "changed".equals(o) || "unchanged".equals(o)
                    || "inc".equals(o) || "dec".equals(o);
            if (!needVal && !noVal) return err("op invalido");
            String ty = sType;
            if (isPatType(ty)) {
                if (!("eq".equals(o) || "ne".equals(o) || "changed".equals(o) || "unchanged".equals(o))) {
                    return err("op invalido para tipo " + ty);
                }
                if (sPat == null || sPat.length == 0) return err("sem padrao");
                byte[] fPat = sPat;
                byte[] fMask = (sMask != null && sMask.length == fPat.length)
                        ? sMask : allOnes(fPat.length);
                boolean newPat = false;
                if ("eq".equals(o) || "ne".equals(o)) {
                    if (value != null && value.trim().length() > 0) {
                        Pat np = parsePattern(ty, value);
                        fPat = np.bytes;
                        fMask = np.mask;
                        newPat = true;
                    }
                }
                int before = sCount;
                if (before == 0) {
                    out.put("ok", true);
                    out.put("op", o);
                    out.put("before", 0);
                    out.put("count", 0);
                    out.put("ms", System.currentTimeMillis() - t0);
                    return out.toString();
                }
                int plen = fPat.length;
                byte[] cur = new byte[plen];
                int w = 0;
                RandomAccessFile raf = openSelfMem("r");
                try {
                    Win win = new Win(raf);
                    for (int k = 0; k < before; k++) {
                        long addr = sAddr[k];
                        if (!win.read(addr, plen, cur)) continue;
                        boolean same = matchPattern(cur, 0, fPat, fMask);
                        boolean m;
                        if ("changed".equals(o)) m = !same;
                        else if ("unchanged".equals(o)) m = same;
                        else if ("eq".equals(o)) m = same;
                        else m = !same;
                        if (m) {
                            sAddr[w] = addr;
                            sBits[w] = 0L;
                            w++;
                        }
                    }
                    sCount = w;
                    sIndex = -1;
                    if (newPat) {
                        sPat = fPat;
                        sMask = fMask;
                    }
                } finally {
                    try { raf.close(); } catch (Throwable ignored) {}
                }
                out.put("ok", true);
                out.put("op", o);
                out.put("before", before);
                out.put("count", sCount);
                out.put("ms", System.currentTimeMillis() - t0);
                return out.toString();
            }
            long targetBits = 0L;
            if (needVal) {
                if (value == null || value.trim().length() == 0) return err("valor obrigatorio");
                targetBits = parseBits(ty, value);
            }
            int before = sCount;
            if (before == 0) {
                out.put("ok", true);
                out.put("op", o);
                out.put("before", 0);
                out.put("count", 0);
                out.put("ms", System.currentTimeMillis() - t0);
                return out.toString();
            }
            int size = sizeOf(ty);
            boolean flt = isFloat(ty);
            long tLong = flt ? 0L : numLong(ty, targetBits);
            double tDbl = flt ? numDouble(ty, targetBits) : 0.0;
            RandomAccessFile raf = openSelfMem("r");
            try {
                Win win = new Win(raf);
                byte[] cur = new byte[size];
                int w = 0;
                for (int k = 0; k < before; k++) {
                    long addr = sAddr[k];
                    long oldBits = sBits[k];
                    if (!win.read(addr, size, cur)) continue;
                    long curBits = leToLong(cur, 0, size);
                    boolean m;
                    if ("changed".equals(o)) {
                        m = curBits != oldBits;
                    } else if ("unchanged".equals(o)) {
                        m = curBits == oldBits;
                    } else if ("inc".equals(o)) {
                        m = flt ? (numDouble(ty, curBits) > numDouble(ty, oldBits))
                                : (numLong(ty, curBits) > numLong(ty, oldBits));
                    } else if ("dec".equals(o)) {
                        m = flt ? (numDouble(ty, curBits) < numDouble(ty, oldBits))
                                : (numLong(ty, curBits) < numLong(ty, oldBits));
                    } else if (flt) {
                        double c = numDouble(ty, curBits);
                        if ("eq".equals(o)) m = c == tDbl;
                        else if ("ne".equals(o)) m = c != tDbl;
                        else if ("gt".equals(o)) m = c > tDbl;
                        else if ("lt".equals(o)) m = c < tDbl;
                        else if ("ge".equals(o)) m = c >= tDbl;
                        else m = c <= tDbl;
                    } else {
                        long c = numLong(ty, curBits);
                        if ("eq".equals(o)) m = c == tLong;
                        else if ("ne".equals(o)) m = c != tLong;
                        else if ("gt".equals(o)) m = c > tLong;
                        else if ("lt".equals(o)) m = c < tLong;
                        else if ("ge".equals(o)) m = c >= tLong;
                        else m = c <= tLong;
                    }
                    if (m) {
                        sAddr[w] = addr;
                        sBits[w] = curBits;
                        w++;
                    }
                }
                sCount = w;
                sIndex = -1;
            } finally {
                try { raf.close(); } catch (Throwable ignored) {}
            }
            out.put("ok", true);
            out.put("op", o);
            out.put("before", before);
            out.put("count", sCount);
            out.put("ms", System.currentTimeMillis() - t0);
            return out.toString();
        } catch (Throwable t) {
            return err(String.valueOf(t));
        }
    }

    // ---- list ----

    static String list(String offsetStr, String limitStr) {
        JSONObject out = new JSONObject();
        try {
            int off = 0;
            try {
                if (offsetStr != null && offsetStr.trim().length() > 0) {
                    off = Integer.parseInt(offsetStr.trim());
                }
            } catch (Throwable ignored) {
                off = 0;
            }
            if (off < 0) off = 0;
            int lim = 100;
            try {
                if (limitStr != null && limitStr.trim().length() > 0) {
                    lim = Integer.parseInt(limitStr.trim());
                }
            } catch (Throwable ignored) {
                lim = 100;
            }
            if (lim < 1) lim = 1;
            if (lim > 500) lim = 500;
            int count = sCount;
            if (off > count) off = count;
            int end = Math.min(count, off + lim);
            String ty = sType;
            boolean patType = isPatType(ty);
            boolean xorType = ty != null && ty.startsWith("xor:");
            boolean groupType = ty != null && ty.startsWith("group:");
            boolean ptrType = "ptr".equals(ty);
            String elemTy = xorType ? ty.substring(4) : (groupType ? ty.substring(6) : ty);
            RandomAccessFile raf = null;
            byte[] tmp = null;
            if ((patType || xorType) && end > off) {
                try {
                    raf = openSelfMem("r");
                } catch (Throwable t) {
                    raf = null;
                }
                tmp = new byte[16];
            }
            JSONArray arr = new JSONArray();
            try {
                for (int i = off; i < end; i++) {
                    JSONObject it = new JSONObject();
                    it.put("i", i);
                    it.put("a", "0x" + Long.toHexString(sAddr[i]));
                    if (patType) {
                        String hx = "";
                        if (raf != null) {
                            int got = readBestEffort(raf, sAddr[i], tmp, 16);
                            if (got > 0) hx = hexBytes(tmp, 0, got);
                        }
                        it.put("v", hx);
                    } else if (xorType) {
                        String xv = "key=0x" + String.format(Locale.US, "%02X", sBits[i] & 0xff);
                        if (raf != null) {
                            int es = sizeOf(elemTy);
                            int got = readBestEffort(raf, sAddr[i], tmp, es);
                            if (got == es) xv += " raw=" + valueToString(elemTy, leToLong(tmp, 0, es));
                        }
                        it.put("v", xv);
                    } else if (groupType) {
                        it.put("v", valueToString(elemTy, sBits[i]));
                    } else if (ptrType) {
                        long pv = sBits[i];
                        long d = sPtrTarget - pv;
                        String pvs = "0x" + Long.toHexString(pv);
                        if (d != 0) {
                            pvs += " (off " + (d > 0 ? "+" : "-") + "0x" + Long.toHexString(d < 0 ? -d : d) + ")";
                        }
                        it.put("v", pvs);
                    } else {
                        it.put("v", valueToString(ty, sBits[i]));
                    }
                    arr.put(it);
                }
            } finally {
                if (raf != null) {
                    try { raf.close(); } catch (Throwable ignored) {}
                }
            }
            out.put("ok", true);
            out.put("type", sType);
            out.put("count", count);
            out.put("offset", off);
            out.put("more", end < count);
            out.put("items", arr);
            return out.toString();
        } catch (Throwable t) {
            return err(String.valueOf(t));
        }
    }

    // ---- write ----

    private static long readBits(RandomAccessFile raf, long addr, int size) throws IOException {
        byte[] b = new byte[size];
        raf.seek(addr);
        raf.readFully(b, 0, size);
        return leToLong(b, 0, size);
    }

    private static int readBestEffort(RandomAccessFile raf, long addr, byte[] buf, int max) {
        if (max <= 0) return 0;
        try {
            raf.seek(addr);
            raf.readFully(buf, 0, max);
            return max;
        } catch (Throwable t) {
            int got = 0;
            for (int i = 0; i < max; i++) {
                try {
                    raf.seek(addr + i);
                    int b = raf.read();
                    if (b < 0) break;
                    buf[i] = (byte) b;
                    got++;
                } catch (Throwable e) {
                    break;
                }
            }
            return got;
        }
    }

    private static byte[] resolvePatternWrite(Pat pp, RandomAccessFile raf, long addr) {
        byte[] out = Arrays.copyOf(pp.bytes, pp.bytes.length);
        boolean hasWild = false;
        if (pp.mask != null) {
            for (int i = 0; i < out.length; i++) {
                if (pp.mask[i] == 0) {
                    hasWild = true;
                    break;
                }
            }
        }
        if (!hasWild) return out;
        byte[] cur = new byte[out.length];
        int got = readBestEffort(raf, addr, cur, out.length);
        for (int i = 0; i < out.length; i++) {
            if (pp.mask != null && pp.mask[i] == 0) {
                out[i] = i < got ? cur[i] : (byte) 0;
            }
        }
        return out;
    }

    static String write(String addr, String value) {
        JSONObject out = new JSONObject();
        long t0 = System.currentTimeMillis();
        try {
            long a = parseAddr(addr);
            String ty = sType;
            if (ty != null && ty.startsWith("xor:")) ty = ty.substring(4);
            else if (ty != null && ty.startsWith("group:")) ty = ty.substring(6);
            else if ("ptr".equals(ty)) ty = "i64";
            Long key = Long.valueOf(a);
            if (isPatType(ty)) {
                Pat pp = parsePattern(ty, value);
                byte[] buf;
                RandomAccessFile raf = openSelfMem("rw");
                try {
                    buf = resolvePatternWrite(pp, raf, a);
                    raf.seek(a);
                    raf.write(buf, 0, buf.length);
                } finally {
                    try { raf.close(); } catch (Throwable ignored) {}
                }
                for (int i = 0; i < sCount; i++) {
                    if (sAddr[i] == a) sBits[i] = 0L;
                }
                if (sFrozen.containsKey(key)) {
                    sFrozen.put(key, new Frozen(typeKey(ty), 0L, buf));
                }
                out.put("ok", true);
                out.put("addr", "0x" + Long.toHexString(a));
                out.put("v", hexBytes(buf, 0, buf.length));
                out.put("ms", System.currentTimeMillis() - t0);
                return out.toString();
            }
            int size = sizeOf(ty);
            long bits = parseBits(ty, value);
            byte[] buf = leBytes(bits, size);
            RandomAccessFile raf = openSelfMem("rw");
            try {
                raf.seek(a);
                raf.write(buf, 0, size);
            } finally {
                try { raf.close(); } catch (Throwable ignored) {}
            }
            for (int i = 0; i < sCount; i++) {
                if (sAddr[i] == a) sBits[i] = bits;
            }
            if (sFrozen.containsKey(key)) {
                sFrozen.put(key, new Frozen(typeKey(ty), bits, null));
            }
            out.put("ok", true);
            out.put("addr", "0x" + Long.toHexString(a));
            out.put("v", valueToString(ty, bits));
            out.put("ms", System.currentTimeMillis() - t0);
            return out.toString();
        } catch (Throwable t) {
            return err(String.valueOf(t));
        }
    }

    // ---- follow pointer chain: addr = *(addr)+off1; ... ----

    static String follow(String baseStr, String offsetsCsv) {
        JSONObject out = new JSONObject();
        try {
            long addr = parseAddr(baseStr);
            int ps = ptrSize();
            RandomAccessFile raf = openSelfMem("r");
            try {
                if (offsetsCsv != null && offsetsCsv.trim().length() > 0) {
                    String[] toks = offsetsCsv.split(",");
                    for (int i = 0; i < toks.length; i++) {
                        String t = toks[i].trim();
                        long off = t.length() == 0 ? 0L : parseLongFlexible(t);
                        byte[] b = new byte[ps];
                        raf.seek(addr);
                        raf.readFully(b, 0, ps);
                        addr = leToLong(b, 0, ps) + off;
                    }
                }
            } finally {
                try { raf.close(); } catch (Throwable ignored) {}
            }
            out.put("ok", true);
            out.put("addr", "0x" + Long.toHexString(addr));
            return out.toString();
        } catch (Throwable t) {
            return err(String.valueOf(t));
        }
    }

    // ---- reset ----

    static String reset() {
        JSONObject out = new JSONObject();
        try {
            sCount = 0;
            sTruncated = false;
            sIndex = -1;
            sFrozen.clear();
            out.put("ok", true);
            return out.toString();
        } catch (Throwable t) {
            return err(String.valueOf(t));
        }
    }

    // ---- freeze ----

    private static boolean inRwRegion(List<Reg> regions, long addr, int len) {
        if (regions == null || regions.isEmpty() || len <= 0) return false;
        long end = addr + len;
        if (end < addr) return false;
        int lo = 0;
        int hi = regions.size() - 1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            Reg r = regions.get(mid);
            if (addr < r.start) hi = mid - 1;
            else if (addr >= r.end) lo = mid + 1;
            else return end <= r.end;
        }
        return false;
    }

    private static void ensureFreezeThread() {
        synchronized (FREEZE_LOCK) {
            if (sFreezeThread != null && sFreezeThread.isAlive()) return;
            Thread t = new Thread(new Runnable() {
                public void run() {
                    RandomAccessFile raf = null;
                    byte[] buf = new byte[8];
                    List<Reg> regions = null;
                    long mapsAt = 0L;
                    while (true) {
                        try {
                            if (sFrozen.isEmpty()) {
                                if (raf != null) {
                                    try { raf.close(); } catch (Throwable ignored) {}
                                    raf = null;
                                }
                            } else {
                                long now = System.currentTimeMillis();
                                if (regions == null || now - mapsAt >= 2000L) {
                                    mapsAt = now;
                                    try {
                                        List<Reg> nr = rwRegions();
                                        sortByStart(nr);
                                        regions = nr;
                                    } catch (Throwable e) {
                                        if (regions == null) regions = new ArrayList<Reg>();
                                    }
                                }
                                if (regions != null && !regions.isEmpty()) {
                                    for (Map.Entry<Long, Frozen> en : sFrozen.entrySet()) {
                                        Long k = en.getKey();
                                        Frozen fz = en.getValue();
                                        if (k == null || fz == null) continue;
                                        long a = k.longValue();
                                        byte[] pbytes = null;
                                        int len = 0;
                                        if (fz.key >= 6) {
                                            pbytes = fz.pat;
                                            if (pbytes == null) continue;
                                            len = pbytes.length;
                                            if (len <= 0) continue;
                                        } else {
                                            len = sizeForKey(fz.key);
                                            if (len <= 0 || len > buf.length) continue;
                                        }
                                        if (!inRwRegion(regions, a, len)) continue;
                                        if (raf == null) {
                                            try {
                                                raf = openSelfMem("rw");
                                            } catch (Throwable e) {
                                                raf = null;
                                            }
                                            if (raf == null) break;
                                        }
                                        try {
                                            if (pbytes != null) {
                                                raf.seek(a);
                                                raf.write(pbytes, 0, len);
                                            } else {
                                                long bits = fz.bits;
                                                for (int i = 0; i < len; i++) {
                                                    buf[i] = (byte) ((bits >>> (8 * i)) & 0xffL);
                                                }
                                                raf.seek(a);
                                                raf.write(buf, 0, len);
                                            }
                                        } catch (Throwable e) {
                                            try { raf.close(); } catch (Throwable ignored) {}
                                            raf = null;
                                        }
                                    }
                                }
                            }
                        } catch (Throwable ignored) {}
                        try {
                            Thread.sleep(100L);
                        } catch (Throwable ignored) {}
                    }
                }
            }, "anon-memfreeze");
            t.setDaemon(true);
            sFreezeThread = t;
            t.start();
        }
    }

    static String freeze(String addr) {
        JSONObject out = new JSONObject();
        try {
            long a = parseAddr(addr);
            String ty = sType;
            Long key = Long.valueOf(a);
            if (isPatType(ty)) {
                if (sPat == null || sPat.length == 0) return err("sem padrao");
                int plen = sPat.length;
                byte[] frozenPat;
                RandomAccessFile raf = openSelfMem("r");
                try {
                    byte[] cur = new byte[plen];
                    int got = readBestEffort(raf, a, cur, plen);
                    if (got == plen) {
                        frozenPat = cur;
                    } else {
                        frozenPat = Arrays.copyOf(sPat, plen);
                        if (sMask != null && sMask.length == plen) {
                            for (int i = 0; i < plen; i++) {
                                if (sMask[i] == 0) frozenPat[i] = 0;
                            }
                        }
                    }
                } finally {
                    try { raf.close(); } catch (Throwable ignored) {}
                }
                sFrozen.put(key, new Frozen(typeKey(ty), 0L, frozenPat));
            } else {
                int size = sizeOf(ty);
                long bits = 0L;
                boolean found = false;
                for (int i = sCount - 1; i >= 0; i--) {
                    if (sAddr[i] == a) {
                        bits = sBits[i];
                        found = true;
                        break;
                    }
                }
                if (!found) {
                    RandomAccessFile raf = openSelfMem("r");
                    try {
                        bits = readBits(raf, a, size);
                    } finally {
                        try { raf.close(); } catch (Throwable ignored) {}
                    }
                }
                sFrozen.put(key, new Frozen(typeKey(ty), bits, null));
            }
            ensureFreezeThread();
            out.put("ok", true);
            out.put("frozen", sFrozen.size());
            return out.toString();
        } catch (Throwable t) {
            return err(String.valueOf(t));
        }
    }

    static String unfreeze(String addr) {
        JSONObject out = new JSONObject();
        try {
            long a = parseAddr(addr);
            sFrozen.remove(Long.valueOf(a));
            out.put("ok", true);
            out.put("frozen", sFrozen.size());
            return out.toString();
        } catch (Throwable t) {
            return err(String.valueOf(t));
        }
    }

    static String unfreezeAll() {
        JSONObject out = new JSONObject();
        try {
            sFrozen.clear();
            out.put("ok", true);
            return out.toString();
        } catch (Throwable t) {
            return err(String.valueOf(t));
        }
    }

    private static String frozenValue(Frozen f) {
        if (f == null) return "";
        String t = keyType(f.key);
        if (f.key >= 6) {
            return f.pat == null ? "" : hexBytes(f.pat, 0, f.pat.length);
        }
        return valueToString(t, f.bits);
    }

    static String frozen() {
        JSONObject out = new JSONObject();
        try {
            List<Long> keys = new ArrayList<Long>(sFrozen.keySet());
            Collections.sort(keys);
            JSONArray arr = new JSONArray();
            for (int i = 0; i < keys.size(); i++) {
                Long k = keys.get(i);
                Frozen v = sFrozen.get(k);
                if (k == null || v == null) continue;
                JSONObject it = new JSONObject();
                it.put("a", "0x" + Long.toHexString(k.longValue()));
                it.put("v", frozenValue(v));
                it.put("t", keyType(v.key));
                arr.put(it);
            }
            out.put("ok", true);
            out.put("count", arr.length());
            out.put("items", arr);
            return out.toString();
        } catch (Throwable t) {
            return err(String.valueOf(t));
        }
    }

    // ---- dex dump em memoria ----
    private static final byte[] DEX_MAGIC = new byte[]{'d', 'e', 'x', '\n'};

    private static long readLe32(byte[] b, int off) {
        return ((long) (b[off] & 0xff))
                | ((long) (b[off + 1] & 0xff) << 8)
                | ((long) (b[off + 2] & 0xff) << 16)
                | ((long) (b[off + 3] & 0xff) << 24);
    }

    private static String sha256Hex(byte[] data) {
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
            byte[] h = md.digest(data);
            StringBuilder sb = new StringBuilder(h.length * 2);
            for (int i = 0; i < h.length; i++) sb.append(String.format(Locale.US, "%02x", h[i] & 0xff));
            return sb.toString();
        } catch (Throwable t) {
            return "";
        }
    }

    static String dumpDex(String dirStr, String maxMbStr) {
        return dumpDex(dirStr, maxMbStr, false);
    }

    // so aceita magic+versao plausiveis: "dex\n035\0" .. "dex\n041\0"
    private static boolean isDexMagicAt(byte[] b, int i) {
        return b[i] == 'd' && b[i + 1] == 'e' && b[i + 2] == 'x' && b[i + 3] == '\n'
                && b[i + 4] == '0' && b[i + 7] == 0
                && ((b[i + 5] == '3' && (b[i + 6] == '5' || b[i + 6] == '7'
                        || b[i + 6] == '8' || b[i + 6] == '9'))
                    || (b[i + 5] == '4' && (b[i + 6] == '0' || b[i + 6] == '1')));
    }

    static String dumpDex(String dirStr, String maxMbStr, boolean onlyHeap) {
        long t0 = System.nanoTime();
        JSONObject out = new JSONObject();
        String dirPath = dirStr == null || dirStr.trim().length() == 0
                ? "/data/data/com.anon.flex/files/dexdump" : dirStr.trim();
        long maxScan = 512L * 1024L * 1024L;
        try {
            long mb = Long.parseLong(maxMbStr == null ? "" : maxMbStr.trim());
            if (mb > 0) maxScan = Math.min(1024L, mb) * 1024L * 1024L;
        } catch (Throwable ignored) {}
        RandomAccessFile raf = null;
        try {
            File dir = new File(dirPath);
            if (!dir.exists() && !dir.mkdirs()) return err("nao cria " + dirPath);
            // limpa dumps antigos desta mesma pasta (somente arquivos dex_*.dex)
            File[] old = dir.listFiles();
            if (old != null) {
                for (int oi = 0; oi < old.length; oi++) {
                    File of = old[oi];
                    if (of == null || !of.isFile()) continue;
                    String on = of.getName();
                    if (on.startsWith("dex_") && on.endsWith(".dex")) {
                        try { of.delete(); } catch (Throwable ignored) {}
                    }
                }
            }
            List<Reg> all = new ArrayList<Reg>();
            int skippedRegions = 0;
            BufferedReader br = new BufferedReader(new InputStreamReader(
                    new FileInputStream("/proc/self/maps"), "UTF-8"));
            try {
                String line;
                while ((line = br.readLine()) != null) {
                    String t = line.trim();
                    if (t.length() == 0) continue;
                    String[] p = t.split("\\s+", 6);
                    if (p.length < 2 || !p[1].startsWith("r")) continue;
                    String range = p[0];
                    int dash = range.indexOf('-');
                    if (dash <= 0 || dash + 1 >= range.length()) continue;
                    long start, end;
                    try {
                        start = Long.parseUnsignedLong(range.substring(0, dash), 16);
                        end = Long.parseUnsignedLong(range.substring(dash + 1), 16);
                    } catch (Throwable e) { continue; }
                    String name = p.length >= 6 ? p[5].trim() : "";
                    // pula regioes gigantes de arquivo sem chance de dex (ex.: .so/.oat data)
                    if (name.endsWith(".so") || name.endsWith(".oat") || name.endsWith(".art")
                            || name.startsWith("/system/fonts")) continue;
                    // a free list pequena nao tem objeto vivo; o "large object space" TEM
                    // (byte[] grandes ficam la), entao so pula a free list exata
                    if (name.equals("[anon:dalvik-free list]")) continue;
                    Reg r = new Reg();
                    r.start = start;
                    r.end = end;
                    r.name = name;
                    r.cls = cls(name);
                    // onlyHeap: ignora mapeamentos de arquivo (dex/vdex/apk) e stack;
                    // fica so com heap java (dalvik/DEX data) e memoria anon/native
                    if (onlyHeap && ("file".equals(r.cls) || "stack".equals(r.cls))) {
                        skippedRegions++;
                        continue;
                    }
                    all.add(r);
                }
            } finally { try { br.close(); } catch (Throwable ignored) {} }
            sortByStart(all);
            // prioridade: dalvik-DEX data (dex ja carregados) > large object space
            // (byte[] grandes) > demais java > anon/stack > .dex/.vdex do app >
            // arquivos do sistema
            Collections.sort(all, new Comparator<Reg>() {
                private int prio(Reg r) {
                    if (r.name.indexOf("dalvik-DEX data") >= 0) return 0;
                    if (r.name.indexOf("large object space") >= 0) return 1;
                    if ("java".equals(r.cls)) return 2;
                    if ("anon".equals(r.cls) || "stack".equals(r.cls)) return 3;
                    if (r.name.endsWith(".dex") || r.name.endsWith(".vdex")
                            || r.name.contains("com.anon.flex")) return 4;
                    return 5;
                }
                public int compare(Reg x, Reg y) {
                    int px = prio(x), py = prio(y);
                    if (px != py) return px < py ? -1 : 1;
                    long sx = x.end - x.start, sy = y.end - y.start;
                    return sx < sy ? -1 : (sx > sy ? 1 : 0);
                }
            });
            raf = openSelfMem("r");
            java.util.Set<String> seen = new java.util.HashSet<String>();
            JSONArray files = new JSONArray();
            int CAP = 262144; // 256 KB chunk
            long scanned = 0, totalOut = 0;
            int nFiles = 0, readFails = 0, magicHits = 0, badHdr = 0;
            for (int ri = 0; ri < all.size() && nFiles < 64 && totalOut < 128L * 1024L * 1024L; ri++) {
                Reg r = all.get(ri);
                long pos = r.start;
                int regionFails = 0;
                while (pos + 8 < r.end && scanned < maxScan
                        && nFiles < 64 && totalOut < 128L * 1024L * 1024L) {
                    int want = (int) Math.min(CAP, r.end - pos);
                    byte[] buf = new byte[want];
                    boolean okRead = true;
                    try {
                        raf.seek(pos);
                        raf.readFully(buf, 0, want);
                    } catch (Throwable e) { okRead = false; }
                    if (!okRead) {
                        // nao aborta a regiao inteira na primeira falha (ex.: pagina
                        // desmapeada por outra thread); avanca o chunk e continua
                        readFails++;
                        regionFails++;
                        if (regionFails >= 32) break;
                        long adv = (long) want - 8L;
                        if (adv <= 0) break;
                        pos += adv;
                        continue;
                    }
                    regionFails = 0;
                    scanned += want;
                    int from = 0;
                    while (from < want - 8) {
                        int at = -1;
                        for (int i = from; i <= want - 8; i++) {
                            if (isDexMagicAt(buf, i)) { at = i; break; }
                        }
                        if (at < 0) break;
                        long addr = pos + at;
                        magicHits++;
                        String ver = new String(buf, at + 4, 3, "US-ASCII");
                        // le cabecalho completo; se ja esta dentro do chunk, usa o proprio buf
                        byte[] hdr;
                        boolean hdrOk = true;
                        if (at + 0x70 <= want) {
                            hdr = buf;
                        } else {
                            hdr = new byte[0x70];
                            try {
                                raf.seek(addr);
                                raf.readFully(hdr, 0, 0x70);
                            } catch (Throwable e) { hdrOk = false; }
                        }
                        if (!hdrOk) { from = at + 8; continue; }
                        int ho = hdr == buf ? at : 0;
                        long fsz = readLe32(hdr, ho + 0x20);
                        long hsz = readLe32(hdr, ho + 0x24);
                        long endian = readLe32(hdr, ho + 0x28);
                        boolean valid = fsz >= 0x70 && fsz <= 64L * 1024L * 1024L
                                && hsz == 0x70 && endian == 0x12345678L;
                        if (!valid) { badHdr++; from = at + 8; continue; }
                        // socorre quando o header esta na borda do chunk: le direto por addr
                        byte[] dex = new byte[(int) fsz];
                        boolean dexOk = true;
                        try {
                            raf.seek(addr);
                            raf.readFully(dex, 0, (int) fsz);
                        } catch (Throwable e) { dexOk = false; }
                        if (dexOk) {
                            String sha = sha256Hex(dex);
                            if (!seen.contains(sha)) {
                                seen.add(sha);
                                String fn = "dex_" + Long.toHexString(addr) + ".dex";
                                File f = new File(dir, fn);
                                java.io.FileOutputStream fo = new java.io.FileOutputStream(f);
                                try { fo.write(dex); } finally { fo.close(); }
                                totalOut += dex.length;
                                nFiles++;
                                JSONObject it = new JSONObject();
                                it.put("name", fn);
                                it.put("path", f.getAbsolutePath());
                                it.put("size", dex.length);
                                it.put("addr", "0x" + Long.toHexString(addr));
                                it.put("version", ver);
                                it.put("sha256", sha);
                                it.put("region", r.cls);
                                it.put("map", r.name);
                                files.put(it);
                            }
                        }
                        from = at + 8;
                    }
                    // avanca mantendo 8 bytes de sobreposicao para achar magic na borda
                    long step = want - 8;
                    if (step <= 0) break;
                    pos += step;
                }
            }
            long ms = (System.nanoTime() - t0) / 1000000L;
            out.put("ok", true);
            out.put("dir", dir.getAbsolutePath());
            out.put("count", files.length());
            out.put("totalBytes", totalOut);
            out.put("scannedMb", scanned / (1024L * 1024L));
            out.put("regions", all.size());
            out.put("onlyHeap", onlyHeap);
            out.put("skippedRegions", skippedRegions);
            out.put("readFails", readFails);
            out.put("magicHits", magicHits);
            out.put("badHdr", badHdr);
            out.put("ms", ms);
            out.put("files", files);
            return out.toString();
        } catch (Throwable t) {
            return err(String.valueOf(t));
        } finally {
            if (raf != null) { try { raf.close(); } catch (Throwable ignored) {} }
        }
    }
}
