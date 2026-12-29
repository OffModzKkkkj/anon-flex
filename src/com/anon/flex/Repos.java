// [MAHI68] Repos — aba repositórios: KernelSU registry + catálogo LSPosed. Baixar sem ativar, auditar e aprender com o código.
package com.anon.flex;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

final class Repos {
    private Repos() {}

    static final String MOD = "/data/adb/modules/anon_phone";
    static final String DIR = "/data/adb/anon_phone";
    static final String STATE = "/data/local/tmp";
    static final String KS_REG = STATE + "/ks_registry.json";
    static final String LSP_CLEAN = STATE + "/lsp_catalog.clean.json";
    static final String LSP_RAW = STATE + "/lsp_catalog.json";
    static final String OUTDIR = "/sdcard/Download/anon-flex/repos";

    private static final int MAX_FIELD = 320;

    private static String readFile(String path, int max) {
        FileInputStream in = null;
        try {
            File f = new File(path);
            if (!f.isFile()) return null;
            in = new FileInputStream(f);
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] b = new byte[8192];
            int n, tot = 0;
            while (tot < max && (n = in.read(b)) > 0) {
                if (tot + n > max) n = max - tot;
                bo.write(b, 0, n);
                tot += n;
            }
            return new String(bo.toByteArray(), "UTF-8");
        } catch (Throwable t) {
            return null;
        } finally {
            if (in != null) try { in.close(); } catch (Throwable ignored) {}
        }
    }

    private static String clip(String s, int n) {
        s = s == null ? "" : s.replaceAll("\\s+", " ").trim();
        return s.length() <= n ? s : s.substring(0, n - 1) + "…";
    }

    private static String joinField(JSONObject o, String key) {
        if (o == null || !o.has(key) || o.isNull(key)) return "";
        Object v = o.opt(key);
        if (v instanceof JSONArray) {
            JSONArray a = (JSONArray) v;
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < a.length() && sb.length() < 200; i++) {
                if (sb.length() > 0) sb.append(", ");
                sb.append(a.optString(i, ""));
            }
            return sb.toString();
        }
        return String.valueOf(v);
    }

    private static boolean hit(String q, String... fields) {
        if (q == null || q.length() == 0) return true;
        for (String f : fields) if (f != null && f.toLowerCase(Locale.ROOT).contains(q)) return true;
        return false;
    }

    static final String KS_URL = "https://modules.kernelsu.org/search/en.json";
    static final String LSP_URL = "https://modules.lsposed.org/search.json";
    // catálogo próprio no site anon-flex (mods do app + módulos + presets)
    static final String FLEX_URL = "https://anonflex.surge.sh/mods.json";
    static final String FLEX_URL2 = "https://anonflex.surge.sh/mods.json";
    private static final long TTL_MS = 12L * 3600L * 1000L;
    private static volatile String sWork;
    private static volatile String sKsRaw;
    private static volatile long sKsAt;
    private static volatile String sLspRaw;
    private static volatile long sLspAt;
    private static volatile String sFlexRaw;
    private static volatile long sFlexAt;

    // o curl embutido é estático e resolve DNS por /etc/resolv.conf (vazio no Android);
    // aqui a busca sai pela pilha HTTP do app (DNS do sistema) e o parser é org.json.
    static String fetch(String url, int max) {
        HttpURLConnection c = null;
        InputStream in = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(15000);
            c.setReadTimeout(45000);
            c.setInstanceFollowRedirects(true);
            c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 15) ANONFlex/3.9");
            c.setRequestProperty("Accept", "application/json,text/plain,*/*");
            int code = c.getResponseCode();
            if (code < 200 || code >= 300) return null;
            in = c.getInputStream();
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] b = new byte[8192];
            int n, tot = 0;
            while (tot < max && (n = in.read(b)) > 0) {
                if (tot + n > max) n = max - tot;
                bo.write(b, 0, n);
                tot += n;
            }
            return new String(bo.toByteArray(), "UTF-8");
        } catch (Throwable t) {
            return null;
        } finally {
            if (in != null) try { in.close(); } catch (Throwable ignored) {}
            if (c != null) c.disconnect();
        }
    }

    static String list(String kind, String query, boolean refresh) {
        JSONObject out = new JSONObject();
        try {
            String k = "lsp".equalsIgnoreCase(String.valueOf(kind)) ? "lsp"
                    : ("flex".equalsIgnoreCase(String.valueOf(kind)) ? "flex" : "ksu");
            String q = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
            long now = System.currentTimeMillis();
            String fail = "";
            JSONArray items = new JSONArray();
            int total = 0;
            if ("flex".equals(k)) {
                String raw = null;
                if (!refresh && sFlexRaw != null && now - sFlexAt < TTL_MS) raw = sFlexRaw;
                if (raw == null) {
                    raw = fetch(FLEX_URL, 4 * 1024 * 1024);
                    if (raw == null) raw = fetch(FLEX_URL2, 4 * 1024 * 1024);
                    if (raw != null) { sFlexRaw = raw; sFlexAt = now; }
                    else fail = "catálogo anon-flex indisponível (rede/DNS)";
                }
                if (raw == null) {
                    out.put("ok", false);
                    out.put("error", fail.length() > 0 ? fail : "catálogo anon-flex sem dados");
                    return out.toString();
                }
                JSONObject root = new JSONObject(raw);
                JSONArray mods = root.optJSONArray("items");
                if (mods == null) mods = new JSONArray();
                for (int i = 0; i < mods.length(); i++) {
                    JSONObject m = mods.optJSONObject(i);
                    if (m == null) continue;
                    String id = m.optString("id", "");
                    if (id.length() == 0) continue;
                    String name = m.optString("name", id);
                    String desc = m.optString("desc", "");
                    String au = m.optString("authors", "ANON Flex");
                    String tg = joinField(m, "tags") + " " + m.optString("type", "");
                    if (hit(q, id, name, desc, au, tg)) {
                        total++;
                        if (items.length() < 80) {
                            JSONObject it = new JSONObject();
                            it.put("id", id);
                            it.put("name", name);
                            it.put("desc", clip(desc, MAX_FIELD));
                            it.put("version", m.optString("version", ""));
                            it.put("authors", clip(au, 120));
                            it.put("updated", m.optString("updated", ""));
                            it.put("tags", clip(tg.trim(), 120));
                            it.put("url", m.optString("url", ""));
                            it.put("gh", m.optString("gh", ""));
                            it.put("type", m.optString("type", ""));
                            it.put("sha256", m.optString("sha256", ""));
                            it.put("size", m.optLong("size", 0));
                            items.put(it);
                        }
                    }
                }
            } else if ("ksu".equals(k)) {
                String raw = null;
                if (!refresh && sKsRaw != null && now - sKsAt < TTL_MS) raw = sKsRaw;
                if (raw == null) {
                    raw = fetch(KS_URL, 8 * 1024 * 1024);
                    if (raw != null) { sKsRaw = raw; sKsAt = now; }
                    else { fail = "registry KernelSU indisponível (rede/DNS)"; raw = readFile(KS_REG, 8 * 1024 * 1024); }
                }
                if (raw == null) {
                    out.put("ok", false);
                    out.put("error", fail.length() > 0 ? fail : "registro KernelSU sem dados");
                    return out.toString();
                }
                JSONObject root = new JSONObject(raw);
                JSONArray mods = root.optJSONArray("modules");
                if (mods == null) mods = new JSONArray();
                List<JSONObject> arr = new ArrayList<JSONObject>();
                for (int i = 0; i < mods.length(); i++) {
                    JSONObject m = mods.optJSONObject(i);
                    if (m == null) continue;
                    String id = m.optString("id", "");
                    String name = m.optString("name", id);
                    String sum = m.optString("summary", "");
                    String au = joinField(m, "authors");
                    String tg = joinField(m, "tags");
                    if (hit(q, id, name, sum, au, tg)) {
                        arr.add(m);
                        total++;
                        if (total >= 400) break;
                    }
                }
                Collections.sort(arr, new Comparator<JSONObject>() {
                    public int compare(JSONObject a, JSONObject b) {
                        return b.optInt("stars", 0) - a.optInt("stars", 0);
                    }
                });
                for (int i = 0; i < arr.size() && i < 40; i++) {
                    JSONObject m = arr.get(i);
                    JSONObject it = new JSONObject();
                    it.put("id", m.optString("id", ""));
                    it.put("name", m.optString("name", m.optString("id", "")));
                    it.put("desc", clip(m.optString("summary", ""), MAX_FIELD));
                    it.put("version", m.optString("version", ""));
                    it.put("authors", clip(joinField(m, "authors"), 120));
                    it.put("stars", m.optInt("stars", 0));
                    String up = m.optString("updatedAt", "");
                    it.put("updated", up.length() > 10 ? up.substring(0, 10) : up);
                    it.put("tags", clip(joinField(m, "tags"), 120));
                    it.put("url", m.optString("url", ""));
                    items.put(it);
                }
            } else {
                String raw = null;
                if (!refresh && sLspRaw != null && now - sLspAt < TTL_MS) raw = sLspRaw;
                if (raw == null) {
                    raw = fetch(LSP_URL, 8 * 1024 * 1024);
                    if (raw != null) { sLspRaw = raw; sLspAt = now; }
                    else { fail = "catálogo LSPosed indisponível (rede/DNS)"; raw = readFile(LSP_CLEAN, 8 * 1024 * 1024); if (raw == null) raw = readFile(LSP_RAW, 8 * 1024 * 1024); }
                }
                if (raw == null) {
                    out.put("ok", false);
                    out.put("error", fail.length() > 0 ? fail : "catálogo LSPosed sem dados");
                    return out.toString();
                }
                JSONArray all = new JSONArray(raw);
                List<JSONObject> arr = new ArrayList<JSONObject>();
                for (int i = 0; i < all.length(); i++) {
                    JSONObject m = all.optJSONObject(i);
                    if (m == null) continue;
                    String name = m.optString("name", "");
                    String desc = m.optString("description", m.optString("summary", ""));
                    String au = joinField(m, "authors");
                    if (hit(q, name, desc, au, m.optString("readmeExcerpt", ""))) {
                        arr.add(m);
                        total++;
                    }
                }
                for (int i = 0; i < arr.size() && i < 40; i++) {
                    JSONObject m = arr.get(i);
                    JSONObject it = new JSONObject();
                    String nm = m.optString("name", "");
                    it.put("id", nm);
                    it.put("name", nm);
                    it.put("desc", clip(m.optString("description", m.optString("summary", "")), MAX_FIELD));
                    it.put("authors", clip(joinField(m, "authors"), 120));
                    it.put("excerpt", clip(m.optString("readmeExcerpt", ""), 300));
                    it.put("repo", "Xposed-Modules-Repo/" + nm);
                    items.put(it);
                }
            }
            out.put("ok", true);
            out.put("kind", k);
            out.put("total", total);
            out.put("items", items);
            out.put("dir", OUTDIR);
            return out.toString();
        } catch (Throwable t) {
            try { out.put("ok", false); out.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return out.toString();
        }
    }

    static String curated() {
        JSONObject out = new JSONObject();
        try {
            Payload.Result r = Payload.sh("cat " + MOD + "/tools/bestmods.json 2>/dev/null", 10);
            String raw = r.out == null ? "" : r.out.trim();
            if (raw.length() == 0) {
                out.put("ok", false);
                out.put("error", "bestmods.json ausente no módulo");
                return out.toString();
            }
            JSONObject root = new JSONObject(raw);
            JSONArray arr = root.optJSONArray("modules");
            out.put("ok", true);
            out.put("updated", root.optString("updated", ""));
            out.put("note", root.optString("note", ""));
            out.put("items", arr == null ? new JSONArray() : arr);
            return out.toString();
        } catch (Throwable t) {
            try { out.put("ok", false); out.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return out.toString();
        }
    }

    private static boolean safeId(String s) {
        return s != null && s.matches("[A-Za-z0-9._-]{1,80}") && !s.equals(".") && !s.equals("..");
    }

    static void setWorkDir(String d) {
        if (d != null && d.length() > 0) sWork = d;
    }

    private static String fileNameFromUrl(String u) {
        try {
            String p = new URL(u).getPath();
            int i = p.lastIndexOf('/');
            String n = i >= 0 ? p.substring(i + 1) : p;
            n = n.replaceAll("[^A-Za-z0-9._-]", "_");
            return n.length() == 0 ? "download.bin" : n;
        } catch (Throwable t) {
            return "download.bin";
        }
    }

    private static long saveUrl(String url, File dest, long max) {
        HttpURLConnection c = null;
        InputStream in = null;
        FileOutputStream out = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(15000);
            c.setReadTimeout(120000);
            c.setInstanceFollowRedirects(true);
            c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 15) ANONFlex/3.9");
            c.setRequestProperty("Accept", "*/*");
            int code = c.getResponseCode();
            if (code < 200 || code >= 300) return -1;
            in = c.getInputStream();
            out = new FileOutputStream(dest);
            byte[] b = new byte[16384];
            long tot = 0;
            int n;
            while ((n = in.read(b)) > 0) {
                if (tot + n > max) return -1;
                out.write(b, 0, n);
                tot += n;
            }
            out.flush();
            return tot;
        } catch (Throwable t) {
            return -1;
        } finally {
            if (out != null) try { out.close(); } catch (Throwable ignored) {}
            if (in != null) try { in.close(); } catch (Throwable ignored) {}
            if (c != null) c.disconnect();
        }
    }

    static String download(String kind, String id, String stagingDir) {
        JSONObject out = new JSONObject();
        File tmp = null;
        try {
            String k = "lsp".equalsIgnoreCase(String.valueOf(kind)) ? "lsp"
                    : ("flex".equalsIgnoreCase(String.valueOf(kind)) ? "flex" : "ksu");
            String sid = id == null ? "" : id.trim();
            boolean okId = safeId(sid) || ("lsp".equals(k) && sid.matches("[A-Za-z0-9._-]{1,60}/[A-Za-z0-9._-]{1,80}"));
            if (!okId || sid.contains("..")) {
                out.put("ok", false);
                out.put("error", "id inválido");
                return out.toString();
            }
            String name;
            String url;
            String flexUrl = null;
            String flexExt = "";
            if ("flex".equals(k)) {
                String raw = fetch(FLEX_URL, 4 * 1024 * 1024);
                if (raw == null) raw = fetch(FLEX_URL2, 4 * 1024 * 1024);
                if (raw == null && sFlexRaw != null) raw = sFlexRaw;
                if (raw == null) {
                    out.put("ok", false);
                    out.put("error", "catálogo anon-flex indisponível (rede)");
                    return out.toString();
                }
                sFlexRaw = raw; sFlexAt = System.currentTimeMillis();
                JSONArray mods = new JSONObject(raw).optJSONArray("items");
                JSONObject found = null;
                for (int i = 0; mods != null && i < mods.length(); i++) {
                    JSONObject m = mods.optJSONObject(i);
                    if (m != null && sid.equalsIgnoreCase(m.optString("id", ""))) { found = m; break; }
                }
                if (found == null) {
                    out.put("ok", false);
                    out.put("error", "item fora do catálogo anon-flex: " + sid);
                    return out.toString();
                }
                flexUrl = found.optString("url", "");
                flexExt = found.optString("ext", "");
                String gh = found.optString("gh", "");
                if ((flexUrl == null || flexUrl.length() == 0) && gh.length() > 0) {
                    String js = fetch("https://api.github.com/repos/" + gh + "/releases/latest", 2 * 1024 * 1024);
                    if (js == null) {
                        out.put("ok", false);
                        out.put("error", "GitHub sem release para " + gh);
                        return out.toString();
                    }
                    JSONArray assets = new JSONObject(js).optJSONArray("assets");
                    for (int i = 0; assets != null && i < assets.length(); i++) {
                        JSONObject as = assets.optJSONObject(i);
                        if (as == null) continue;
                        String nm = as.optString("name", "").toLowerCase(Locale.ROOT);
                        boolean good = nm.endsWith(".apk") || nm.endsWith(".zip");
                        if (flexExt.length() > 0) good = nm.endsWith("." + flexExt.toLowerCase(Locale.ROOT));
                        if (good) { flexUrl = as.optString("browser_download_url", ""); break; }
                    }
                }
                if (flexUrl == null || flexUrl.length() == 0) {
                    out.put("ok", false);
                    out.put("error", "item sem URL de download: " + sid);
                    return out.toString();
                }
                url = flexUrl;
                String base = fileNameFromUrl(url);
                if (!base.contains(".")) base = base + (flexExt.length() > 0 ? "." + flexExt : ".bin");
                name = ("flex_" + sid + "_" + base).replaceAll("[^A-Za-z0-9._-]", "_");
                if (name.length() > 120) name = name.substring(name.length() - 120);
            } else if ("ksu".equals(k)) {
                String reg = sKsRaw;
                if (reg == null || System.currentTimeMillis() - sKsAt >= TTL_MS) {
                    reg = fetch(KS_URL, 8 * 1024 * 1024);
                    if (reg != null) { sKsRaw = reg; sKsAt = System.currentTimeMillis(); }
                }
                if (reg == null) {
                    out.put("ok", false);
                    out.put("error", "registro KernelSU indisponível (rede)");
                    return out.toString();
                }
                JSONObject root = new JSONObject(reg);
                JSONArray mods = root.optJSONArray("modules");
                String path = null;
                for (int i = 0; mods != null && i < mods.length(); i++) {
                    JSONObject m = mods.optJSONObject(i);
                    if (m != null && sid.equalsIgnoreCase(m.optString("id", ""))) { path = m.optString("url", ""); break; }
                }
                if (path == null || path.length() == 0) {
                    out.put("ok", false);
                    out.put("error", "módulo fora do registro: " + sid);
                    return out.toString();
                }
                while (path.startsWith("/")) path = path.substring(1);
                if (!path.endsWith("/")) path += "/";
                String page = fetch("https://modules.kernelsu.org/" + path, 2 * 1024 * 1024);
                if (page == null) {
                    out.put("ok", false);
                    out.put("error", "página do módulo indisponível");
                    return out.toString();
                }
                Matcher mm = Pattern.compile("https?://[^\"'<>\\s]+\\.zip(?:\\?[^\"'<>\\s]*)?").matcher(page);
                String pick = null;
                while (mm.find()) {
                    String u = mm.group().replace("&amp;", "&");
                    if (u.contains("github.com/") && u.contains("/releases/")) { pick = u; break; }
                    if (pick == null) pick = u;
                }
                if (pick == null) {
                    out.put("ok", false);
                    out.put("error", "sem release .zip na página do módulo");
                    return out.toString();
                }
                url = pick;
                String base = fileNameFromUrl(pick);
                if (!base.toLowerCase(Locale.ROOT).endsWith(".zip")) base = base + ".zip";
                name = ("ksu_" + sid + "_" + base).replaceAll("[^A-Za-z0-9._-]", "_");
                if (name.length() > 120) name = name.substring(name.length() - 120);
            } else {
                String slug = sid.contains("/") ? sid : ("Xposed-Modules-Repo/" + sid);
                String js = fetch("https://api.github.com/repos/" + slug + "/releases/latest", 2 * 1024 * 1024);
                if (js == null) {
                    out.put("ok", false);
                    out.put("error", "GitHub sem release para " + slug);
                    return out.toString();
                }
                JSONObject rel = new JSONObject(js);
                JSONArray assets = rel.optJSONArray("assets");
                String apk = null;
                for (int i = 0; assets != null && i < assets.length(); i++) {
                    JSONObject as = assets.optJSONObject(i);
                    if (as == null) continue;
                    String nm = as.optString("name", "");
                    if (nm.toLowerCase(Locale.ROOT).endsWith(".apk")) {
                        apk = as.optString("browser_download_url", "");
                        break;
                    }
                }
                if (apk == null || apk.length() == 0) {
                    out.put("ok", false);
                    out.put("error", "sem .apk no último release de " + slug);
                    return out.toString();
                }
                url = apk;
                name = fileNameFromUrl(apk).replaceAll("[^A-Za-z0-9._-]", "_");
                if (!name.toLowerCase(Locale.ROOT).endsWith(".apk")) name = name + ".apk";
            }
            File dir = new File(stagingDir == null ? "/data/local/tmp" : stagingDir);
            if (!dir.isDirectory()) dir.mkdirs();
            tmp = new File(dir, name);
            long got = saveUrl(url, tmp, 300L * 1024 * 1024);
            if (got <= 0) {
                if (tmp.exists()) tmp.delete();
                out.put("ok", false);
                out.put("error", "download falhou");
                out.put("url", url);
                return out.toString();
            }
            String dest = OUTDIR + "/" + name;
            Payload.Result r = Payload.sh("mkdir -p '" + OUTDIR + "'; cp -f '" + tmp.getAbsolutePath() + "' '" + dest + "'; chmod 644 '" + dest + "'; wc -c < '" + dest + "'", 20);
            String cnt = r.out == null ? "" : r.out.trim();
            tmp.delete();
            out.put("ok", true);
            out.put("path", dest);
            out.put("bytes", got);
            out.put("url", url);
            out.put("copied_bytes", cnt);
            return out.toString();
        } catch (Throwable t) {
            if (tmp != null) tmp.delete();
            try { out.put("ok", false); out.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return out.toString();
        }
    }

    private static JSONArray zipEntries(String path) {
        JSONArray arr = new JSONArray();
        ZipFile zf = null;
        try {
            zf = new ZipFile(path);
            Enumeration<? extends ZipEntry> en = zf.entries();
            int n = 0;
            while (en.hasMoreElements() && n < 120) {
                ZipEntry ze = en.nextElement();
                JSONObject e = new JSONObject();
                e.put("name", ze.getName());
                e.put("size", Math.max(0, ze.getSize()));
                arr.put(e);
                n++;
            }
        } catch (Throwable ignored) {
        } finally {
            if (zf != null) try { zf.close(); } catch (Throwable ignored) {}
        }
        return arr;
    }

    private static String zipText(String path, String entry, int max) {
        ZipFile zf = null;
        InputStream in = null;
        try {
            zf = new ZipFile(path);
            ZipEntry ze = zf.getEntry(entry);
            if (ze == null) return "";
            in = zf.getInputStream(ze);
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] b = new byte[4096];
            int n, tot = 0;
            while (tot < max && (n = in.read(b)) > 0) {
                if (tot + n > max) n = max - tot;
                bo.write(b, 0, n);
                tot += n;
            }
            return new String(bo.toByteArray(), "UTF-8");
        } catch (Throwable t) {
            return "";
        } finally {
            if (in != null) try { in.close(); } catch (Throwable ignored) {}
            if (zf != null) try { zf.close(); } catch (Throwable ignored) {}
        }
    }

    static String analyze(String kind, String path) {
        JSONObject out = new JSONObject();
        try {
            String k = "lsp".equalsIgnoreCase(String.valueOf(kind)) ? "lsp"
                    : ("flex".equalsIgnoreCase(String.valueOf(kind)) ? "flex" : "ksu");
            String p = path == null ? "" : path.trim();
            if (!p.matches("/(sdcard/Download|data/local/tmp)/[A-Za-z0-9._/-]+") || p.contains("..")) {
                out.put("ok", false);
                out.put("error", "caminho inválido (use arquivo baixado em " + OUTDIR + ")");
                return out.toString();
            }
            if ("flex".equals(k)) {
                String lw = p.toLowerCase(Locale.ROOT);
                if (lw.endsWith(".apk")) k = "lsp";
                else if (lw.endsWith(".json")) {
                    File jf = new File(p);
                    out.put("ok", true);
                    out.put("kind", "flex");
                    out.put("path", p);
                    out.put("json", readFile(p, 30000));
                    return out.toString();
                } else k = "ksu";
            }
            File f = new File(p);
            String local = p;
            if (!f.isFile() || !f.canRead()) {
                String w = sWork;
                if (w == null || w.length() == 0) w = "/data/user/0/com.anon.flex/cache";
                local = w + "/repo_analyze.bin";
                Payload.sh("cp -f '" + p + "' '" + local + "' && chmod 644 '" + local + "'", 20);
                f = new File(local);
            }
            if (!f.isFile()) {
                out.put("ok", false);
                out.put("error", "arquivo não encontrado: " + p);
                return out.toString();
            }
            out.put("ok", true);
            out.put("kind", k);
            out.put("path", p);
            out.put("local", local);
            out.put("bytes", f.length());
            out.put("entries", zipEntries(local));
            if ("ksu".equals(k)) {
                Payload.Result r = Payload.sh("sh " + MOD + "/tools/modules.sh audit '" + p + "' 2>&1", 90);
                out.put("audit", ((r.out == null ? "" : r.out) + (r.err == null ? "" : r.err)).trim());
                out.put("prop", zipText(local, "module.prop", 4000));
                JSONObject scripts = new JSONObject();
                String[] cands = {"post-fs-data.sh", "service.sh", "action.sh", "uninstall.sh", "customize.sh"};
                for (String c : cands) {
                    String t = zipText(local, c, 6000);
                    if (t.length() > 0) scripts.put(c, t);
                }
                out.put("scripts", scripts);
            } else {
                Payload.Result r = Payload.sh("sh " + DIR + "/tools/xposed.sh apk '" + p + "' 2>&1", 60);
                out.put("inspect", ((r.out == null ? "" : r.out) + (r.err == null ? "" : r.err)).trim());
                Payload.Result r2 = Payload.sh("sh " + DIR + "/tools/xposed.sh dex '" + p + "' 2>&1", 60);
                out.put("dex", clip(((r2.out == null ? "" : r2.out) + (r2.err == null ? "" : r2.err)).trim(), 5000));
                out.put("xposed_init", zipText(local, "assets/xposed_init", 1000));
            }
            return out.toString();
        } catch (Throwable t) {
            try { out.put("ok", false); out.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return out.toString();
        }
    }
}
