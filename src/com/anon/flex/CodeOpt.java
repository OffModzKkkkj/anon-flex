// [MAHI68] CodeOpt — gerenciador de compilacao/otimizacao ART/DEX (status, compile, reset, baseline, plano, lote e bg-dexopt).
package com.anon.flex;

import android.app.Activity;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

final class CodeOpt {
    private CodeOpt() {}

    private static final String[] GAME = {
            "game", "jogo", "minecraft", "roblox", "free fire", "ff", "pubg",
            "standoff", "clash", "lol", "guardian", "garena", "supercell"
    };

    private static final class Item {
        String pkg = "";
        String status = "";
        String reason = "";
        String location = "";
        String abi = "";
    }

    private static String shq(String s) {
        return "'" + (s == null ? "" : s.replace("'", "'\\''")) + "'";
    }

    private static String err(String msg) {
        try {
            return new JSONObject().put("ok", false).put("error", msg == null ? "erro" : msg).toString();
        } catch (Throwable t) {
            return "{\"ok\":false,\"error\":\"erro\"}";
        }
    }

    private static boolean validPkg(String pkg) {
        return pkg != null && pkg.matches("[A-Za-z0-9_.]+");
    }

    private static String normMode(String mode) {
        String m = mode == null ? "" : mode.trim().toLowerCase(Locale.US);
        if (m.length() == 0) return "speed-profile";
        if ("speed-profile".equals(m) || "speed".equals(m) || "verify".equals(m)) return m;
        return null;
    }

    private static String cut(String s, int n) {
        if (s == null) return "";
        return s.length() <= n ? s : s.substring(0, n);
    }

    private static String tail(String s, int n) {
        if (s == null) return "";
        return s.length() <= n ? s : s.substring(s.length() - n);
    }

    private static String joinOut(Payload.Result r) {
        String o = r == null || r.out == null ? "" : r.out.trim();
        String e = r == null || r.err == null ? "" : r.err.trim();
        if (o.length() == 0) return e;
        if (e.length() == 0) return o;
        return o + " " + e;
    }

    private static List<Item> parseDexopt(String text) {
        Map<String, Item> byPkg = new LinkedHashMap<String, Item>();
        if (text == null) return new ArrayList<Item>();
        String currentPkg = null;
        Item awaiting = null;
        String[] lines = text.split("\n");
        for (int li = 0; li < lines.length; li++) {
            String ln = lines[li].trim();
            if (ln.length() == 0) continue;
            if (ln.startsWith("[") && ln.endsWith("]") && ln.indexOf(' ') < 0 && ln.indexOf(':') < 0 && ln.length() > 2) {
                String p = ln.substring(1, ln.length() - 1);
                if (p.matches("[A-Za-z0-9_.]+")) {
                    currentPkg = p;
                    awaiting = null;
                }
                continue;
            }
            if (currentPkg == null) continue;
            if (ln.startsWith("[location is ")) {
                if (awaiting != null && awaiting.pkg.equals(currentPkg)) {
                    int rb = ln.lastIndexOf(']');
                    if (rb > 13) awaiting.location = ln.substring(13, rb).trim();
                    awaiting = null;
                }
                continue;
            }
            int si = ln.indexOf("[status=");
            if (si >= 0) {
                if (byPkg.containsKey(currentPkg)) {
                    awaiting = null;
                    continue;
                }
                Item it = new Item();
                it.pkg = currentPkg;
                String a = ln.substring(0, si).trim();
                int colon = a.indexOf(':');
                if (colon >= 0) a = a.substring(0, colon).trim();
                it.abi = a;
                int se = ln.indexOf(']', si);
                if (se < 0) se = ln.length();
                it.status = ln.substring(si + 8, se).trim();
                int ri = ln.indexOf("[reason=");
                if (ri >= 0) {
                    int re = ln.indexOf(']', ri);
                    if (re < 0) re = ln.length();
                    it.reason = ln.substring(ri + 8, re).trim();
                }
                byPkg.put(currentPkg, it);
                awaiting = it;
            }
        }
        return new ArrayList<Item>(byPkg.values());
    }

    private static void sortByPkg(List<Item> items) {
        Collections.sort(items, new Comparator<Item>() {
            public int compare(Item x, Item y) {
                return x.pkg.compareTo(y.pkg);
            }
        });
    }

    private static String statusCat(String st) {
        if ("speed".equals(st)) return "speed";
        if ("speed-profile".equals(st)) return "speed-profile";
        if ("verify".equals(st)) return "verify";
        return "other";
    }

    static String status(Activity a, String filter) {
        JSONObject out = new JSONObject();
        try {
            Payload.Result r = Payload.sh("dumpsys package dexopt", 30);
            List<Item> all = parseDexopt(r == null ? "" : r.out);
            sortByPkg(all);
            int speed = 0;
            int sp = 0;
            int ver = 0;
            int other = 0;
            String f = filter == null ? "" : filter.trim().toLowerCase(Locale.US);
            JSONArray arr = new JSONArray();
            for (int i = 0; i < all.size(); i++) {
                Item it = all.get(i);
                String cat = statusCat(it.status);
                if ("speed".equals(cat)) speed++;
                else if ("speed-profile".equals(cat)) sp++;
                else if ("verify".equals(cat)) ver++;
                else other++;
                if (f.length() > 0 && it.pkg.toLowerCase(Locale.US).indexOf(f) < 0) continue;
                JSONObject o = new JSONObject();
                o.put("pkg", it.pkg);
                o.put("status", it.status);
                o.put("reason", it.reason);
                o.put("location", it.location);
                o.put("abi", it.abi);
                arr.put(o);
            }
            JSONObject sum = new JSONObject();
            sum.put("speed", speed);
            sum.put("speed-profile", sp);
            sum.put("verify", ver);
            sum.put("other", other);
            out.put("ok", true);
            out.put("count", arr.length());
            out.put("items", arr);
            out.put("summary", sum);
            return out.toString();
        } catch (Throwable t) {
            return err(String.valueOf(t));
        }
    }

    private static JSONObject compileOne(String pkg, String mode, int timeoutSec) {
        JSONObject it = new JSONObject();
        long t0 = System.currentTimeMillis();
        try {
            Payload.Result r = Payload.sh("cmd package compile -m " + mode + " -f " + shq(pkg) + " 2>&1", timeoutSec);
            long ms = System.currentTimeMillis() - t0;
            boolean ok = r != null && r.code == 0 && r.out != null && r.out.indexOf("Success") >= 0;
            it.put("pkg", pkg);
            it.put("ok", ok);
            it.put("ms", ms);
            it.put("code", r == null ? -1 : r.code);
            it.put("out", cut(joinOut(r), 400));
        } catch (Throwable t) {
            try {
                it.put("pkg", pkg);
                it.put("ok", false);
                it.put("ms", System.currentTimeMillis() - t0);
                it.put("code", -1);
                it.put("out", cut(String.valueOf(t), 400));
            } catch (Throwable ignored) {}
        }
        return it;
    }

    static String compile(Activity a, String pkg, String mode) {
        JSONObject out = new JSONObject();
        try {
            String p = pkg == null ? "" : pkg.trim();
            if (!validPkg(p)) return err("pacote invalido");
            String m = normMode(mode);
            if (m == null) return err("modo invalido");
            JSONObject it = compileOne(p, m, 180);
            out.put("ok", it.optBoolean("ok", false));
            out.put("pkg", p);
            out.put("mode", m);
            out.put("ms", it.optLong("ms", 0L));
            out.put("code", it.optInt("code", -1));
            out.put("out", it.optString("out", ""));
            return out.toString();
        } catch (Throwable t) {
            return err(String.valueOf(t));
        }
    }

    static String reset(Activity a, String pkg) {
        JSONObject out = new JSONObject();
        try {
            String p = pkg == null ? "" : pkg.trim();
            if (!validPkg(p)) return err("pacote invalido");
            long t0 = System.currentTimeMillis();
            Payload.Result r = Payload.sh("cmd package compile --reset " + shq(p) + " 2>&1", 120);
            long ms = System.currentTimeMillis() - t0;
            boolean ok = r != null && r.code == 0 && r.out != null && r.out.indexOf("Success") >= 0;
            out.put("ok", ok);
            out.put("pkg", p);
            out.put("ms", ms);
            out.put("code", r == null ? -1 : r.code);
            out.put("out", cut(joinOut(r), 400));
            return out.toString();
        } catch (Throwable t) {
            return err(String.valueOf(t));
        }
    }

    // [0] = existe baseline (0/1), [1] = soma dos tamanhos descomprimidos
    private static long[] baselineInfo(String apk) throws Exception {
        long[] res = new long[2];
        ZipFile z = new ZipFile(apk);
        try {
            String[] names = {"assets/dexopt/baseline.prof", "assets/dexopt/baseline.profm"};
            for (int i = 0; i < names.length; i++) {
                ZipEntry e = z.getEntry(names[i]);
                if (e == null) continue;
                res[0] = 1;
                long sz = e.getSize();
                if (sz < 0) {
                    InputStream in = z.getInputStream(e);
                    try {
                        byte[] b = new byte[8192];
                        sz = 0;
                        int n;
                        while ((n = in.read(b)) > 0) sz += n;
                    } finally {
                        try { in.close(); } catch (Throwable ignored) {}
                    }
                }
                res[1] += sz;
            }
        } finally {
            try { z.close(); } catch (Throwable ignored) {}
        }
        return res;
    }

    static String baseline(Activity a, String pkg) {
        JSONObject out = new JSONObject();
        try {
            String p = pkg == null ? "" : pkg.trim();
            if (!validPkg(p)) return err("pacote invalido");
            String apk = "";
            if (a != null) {
                try {
                    ApplicationInfo ai = a.getPackageManager().getApplicationInfo(p, 0);
                    if (ai != null && ai.sourceDir != null) apk = ai.sourceDir;
                } catch (Throwable ignored) {}
            }
            if (apk.length() == 0) {
                Payload.Result r = Payload.sh("pm path " + shq(p) + " 2>/dev/null", 15);
                if (r != null && r.out != null) {
                    String[] lines = r.out.split("\n");
                    for (int i = 0; i < lines.length; i++) {
                        String t = lines[i].trim();
                        if (t.startsWith("package:")) {
                            apk = t.substring(8).trim();
                            break;
                        }
                    }
                }
            }
            if (apk.length() == 0) return err("apk nao encontrado");
            try {
                long[] bi = baselineInfo(apk);
                out.put("ok", true);
                out.put("pkg", p);
                out.put("has", bi[0] != 0);
                out.put("size", bi[1]);
                out.put("apk", apk);
                return out.toString();
            } catch (Throwable t) {
                return err("falha ao abrir apk: " + t);
            }
        } catch (Throwable t) {
            return err(String.valueOf(t));
        }
    }

    private static boolean looksGame(String label, String pkg) {
        String s = ((label == null ? "" : label) + " " + (pkg == null ? "" : pkg)).toLowerCase(Locale.US);
        for (int i = 0; i < GAME.length; i++) {
            if (s.indexOf(GAME[i]) >= 0) return true;
        }
        return false;
    }

    static String plan(Activity a) {
        JSONObject out = new JSONObject();
        try {
            if (a == null) return err("sem contexto");
            PackageManager pm = a.getPackageManager();
            if (pm == null) return err("sem package manager");
            List<ApplicationInfo> apps = pm.getInstalledApplications(0);
            if (apps == null) apps = new ArrayList<ApplicationInfo>();
            Payload.Result dr = Payload.sh("dumpsys package dexopt", 30);
            List<Item> parsed = parseDexopt(dr == null ? "" : dr.out);
            Map<String, Item> byPkg = new LinkedHashMap<String, Item>();
            for (int i = 0; i < parsed.size(); i++) byPkg.put(parsed.get(i).pkg, parsed.get(i));
            // tamanho do perfil ART (cur/0 tem prioridade sobre ref) — speed-profile sem perfil compila pouco
            Map<String, Long> profByPkg = new LinkedHashMap<String, Long>();
            try {
                Payload.Result pr = Payload.sh("ls -l /data/misc/profiles/cur/0/*/primary.prof /data/misc/profiles/ref/*/primary.prof 2>/dev/null", 15);
                if (pr != null && pr.out != null) {
                    String[] plines = pr.out.split("\n");
                    for (int pi = 0; pi < plines.length; pi++) {
                        String ln = plines[pi].trim();
                        if (ln.length() == 0) continue;
                        int curIdx = ln.indexOf("/profiles/cur/0/");
                        int refIdx = ln.indexOf("/profiles/ref/");
                        boolean isCur = curIdx >= 0;
                        int suffIdx = isCur ? curIdx + 16 : (refIdx >= 0 ? refIdx + 14 : -1);
                        if (suffIdx < 0) continue;
                        int endIdx = ln.indexOf("/primary.prof", suffIdx);
                        if (endIdx <= suffIdx) continue;
                        String pp = ln.substring(suffIdx, endIdx);
                        if (pp.indexOf('/') >= 0) continue;
                        String[] toks = ln.split("\\s+");
                        long sz = 0;
                        if (toks.length >= 5) {
                            try { sz = Long.parseLong(toks[4]); } catch (Throwable ignored) {}
                        }
                        Long old = profByPkg.get(pp);
                        if (old == null || isCur) profByPkg.put(pp, sz);
                    }
                }
            } catch (Throwable ignored) {}
            List<JSONObject> items = new ArrayList<JSONObject>();
            for (int i = 0; i < apps.size(); i++) {
                ApplicationInfo ai = apps.get(i);
                if (ai == null || ai.packageName == null) continue;
                if ((ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0) continue;
                String pkg = ai.packageName;
                if ("com.anon.flex".equals(pkg) || "com.anon.flex.lab".equals(pkg)) continue;
                String label;
                try {
                    CharSequence cs = ai.loadLabel(pm);
                    label = cs == null ? pkg : cs.toString();
                } catch (Throwable t) {
                    label = pkg;
                }
                if (label == null) label = "";
                Item di = byPkg.get(pkg);
                String st = di == null ? "" : di.status;
                String rs = di == null ? "" : di.reason;
                boolean hasBase = false;
                String apk = ai.sourceDir == null ? "" : ai.sourceDir;
                if (apk.length() > 0) {
                    try {
                        long[] bi = baselineInfo(apk);
                        hasBase = bi[0] != 0;
                    } catch (Throwable ignored) {}
                }
                JSONObject it = new JSONObject();
                it.put("pkg", pkg);
                it.put("label", label);
                it.put("status", st);
                it.put("reason", rs);
                it.put("baseline", hasBase);
                Long profSz = profByPkg.get(pkg);
                it.put("prof", profSz == null ? 0L : profSz.longValue());
                it.put("profiled", profSz != null && profSz.longValue() > 0);
                it.put("suggest", "speed-profile".equals(st) ? "" : "speed-profile");
                it.put("game", looksGame(label, pkg));
                items.add(it);
            }
            Collections.sort(items, new Comparator<JSONObject>() {
                public int compare(JSONObject x, JSONObject y) {
                    boolean sx = x.optString("suggest", "").length() > 0;
                    boolean sy = y.optString("suggest", "").length() > 0;
                    if (sx != sy) return sx ? -1 : 1;
                    boolean gx = x.optBoolean("game", false);
                    boolean gy = y.optBoolean("game", false);
                    if (gx != gy) return gx ? -1 : 1;
                    int c = x.optString("label", "").compareToIgnoreCase(y.optString("label", ""));
                    if (c != 0) return c;
                    return x.optString("pkg", "").compareTo(y.optString("pkg", ""));
                }
            });
            JSONArray arr = new JSONArray();
            int sug = 0;
            for (int i = 0; i < items.size(); i++) {
                JSONObject it = items.get(i);
                if (it.optString("suggest", "").length() > 0) sug++;
                arr.put(it);
            }
            out.put("ok", true);
            out.put("count", arr.length());
            out.put("suggestCount", sug);
            out.put("items", arr);
            return out.toString();
        } catch (Throwable t) {
            return err(String.valueOf(t));
        }
    }

    static String compileMany(Activity a, String pkgsCsv, String mode) {
        JSONObject out = new JSONObject();
        try {
            String m = normMode(mode);
            if (m == null) return err("modo invalido");
            Set<String> pkgs = new LinkedHashSet<String>();
            if (pkgsCsv != null) {
                String[] parts = pkgsCsv.split(",");
                for (int i = 0; i < parts.length && pkgs.size() < 40; i++) {
                    String p = parts[i].trim();
                    if (p.length() == 0 || !validPkg(p)) continue;
                    pkgs.add(p);
                }
            }
            if (pkgs.isEmpty()) return err("sem pacotes");
            JSONArray items = new JSONArray();
            int okCount = 0;
            long totalMs = 0;
            for (String p : pkgs) {
                JSONObject r = compileOne(p, m, 180);
                boolean ok = r.optBoolean("ok", false);
                if (ok) okCount++;
                totalMs += r.optLong("ms", 0L);
                JSONObject it = new JSONObject();
                it.put("pkg", p);
                it.put("ok", ok);
                it.put("ms", r.optLong("ms", 0L));
                it.put("out", cut(r.optString("out", ""), 200));
                items.put(it);
            }
            int total = items.length();
            out.put("ok", okCount == total && total > 0);
            out.put("mode", m);
            out.put("total", total);
            out.put("okCount", okCount);
            out.put("failCount", total - okCount);
            out.put("ms", totalMs);
            out.put("items", items);
            return out.toString();
        } catch (Throwable t) {
            return err(String.valueOf(t));
        }
    }

    static String bgJob(Activity a) {
        JSONObject out = new JSONObject();
        try {
            long t0 = System.currentTimeMillis();
            Payload.Result r = Payload.sh("cmd package bg-dexopt-job 2>&1", 240);
            long ms = System.currentTimeMillis() - t0;
            out.put("ok", r != null && r.code == 0);
            out.put("ms", ms);
            out.put("code", r == null ? -1 : r.code);
            out.put("out", tail(joinOut(r), 300));
            return out.toString();
        } catch (Throwable t) {
            return err(String.valueOf(t));
        }
    }
}
