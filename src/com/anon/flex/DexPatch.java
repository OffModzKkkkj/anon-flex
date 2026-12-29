// [MAHI68] DexPatch — in-place DEX string constant patch (same-length ASCII) without rebuilding dex.
package com.anon.flex;

final class DexPatch {
    private DexPatch() {}

    private static boolean ascii(String s) {
        if (s == null || s.length() == 0) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < 0x20 || c > 0x7e) return false;
        }
        return true;
    }

    private static int ulebSize(int v) {
        int n = 1;
        while ((v >>>= 7) != 0) n++;
        return n;
    }

    private static int writeUleb(byte[] out, int p, int v) {
        do {
            int b = v & 0x7f;
            v >>>= 7;
            if (v != 0) b |= 0x80;
            out[p++] = (byte) b;
        } while (v != 0);
        return p;
    }

    private static boolean prefixMatch(byte[] d, int p, String from) {
        if (p < 0 || p + from.length() + 1 > d.length) return false;
        for (int i = 0; i < from.length(); i++) {
            if ((d[p + i] & 0xff) != from.charAt(i)) return false;
        }
        return true;
    }

    static byte[] replaceString(byte[] dex, String from, String to) throws Exception {
        if (dex == null) throw new Exception("dex vazio");
        if (!ascii(from) || !ascii(to)) throw new Exception("dexstr exige ASCII (sem acento/quebra)");
        if (from.length() != to.length()) throw new Exception("dexstr exige mesmo tamanho: " + from.length() + " != " + to.length());
        int len = from.length();
        int ul = ulebSize(len);
        byte[] fromB = from.getBytes("US-ASCII");
        byte[] toB = to.getBytes("US-ASCII");
        byte[] uleb = new byte[ul];
        writeUleb(uleb, 0, len);
        byte[] out = dex.clone();
        int hits = 0;
        for (int i = 0; i + ul + len + 1 <= dex.length; i++) {
            boolean ok = true;
            for (int k = 0; k < ul; k++) if ((dex[i + k] & 0xff) != (uleb[k] & 0xff)) { ok = false; break; }
            if (!ok) continue;
            if (dex[i + ul + len] != 0) continue;
            if (!prefixMatch(dex, i + ul, from)) continue;
            System.arraycopy(toB, 0, out, i + ul, len);
            hits++;
        }
        if (hits == 0) throw new Exception("string não encontrada no dex: '" + from + "'");
        return out;
    }
}
