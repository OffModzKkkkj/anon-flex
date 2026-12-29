// [MAHI68] Research — busca web (DuckDuckGo lite + Wikipedia), leitura de página HTML->texto e acervo de docs.
package com.anon.flex;

import android.app.Activity;
import android.os.SystemClock;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;

final class Research {
    private Research() {}

    static final String DIR = "/data/adb/anon_phone/docs";
    private static final String INDEX = DIR + "/index.json";
    private static final String UA = "Mozilla/5.0 (Linux; Android 15; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Mobile Safari/537.36";
    private static final int CAP_RAW = 700 * 1024;
    private static final int MAX_TEXT = 30000;
    private static final int MAX_DOC = 26000;
    private static final int MAX_DOCS = 60;
    private static final int MAX_CTX = 2800;

    private static final Set<String> STOP = new HashSet<String>(Arrays.asList(
            "para", "como", "onde", "quando", "porque", "qual", "quais", "sobre", "entre", "mais",
            "menos", "muito", "mesmo", "cada", "essa", "esse", "isso", "isto", "esta", "este",
            "the", "that", "this", "with", "from", "have", "what", "when", "where", "which",
            "como", "does", "make", "using", "user", "your", "about", "into", "will"));

    private static String shq(String s) {
        return "'" + (s == null ? "" : s.replace("'", "'\\''")) + "'";
    }

    private static final class Resp {
        int code;
        String body = "";
        String ctype = "";
        String url = "";
        String err = "";
    }

    private static String charsetOf(String ctype) {
        try {
            if (ctype != null) {
                Matcher m = Pattern.compile("charset\\s*=\\s*[\"']?([A-Za-z0-9_\\-]+)", Pattern.CASE_INSENSITIVE).matcher(ctype);
                if (m.find()) {
                    String cs = m.group(1);
                    java.nio.charset.Charset.forName(cs);
                    return cs;
                }
            }
        } catch (Throwable ignored) {}
        return "UTF-8";
    }

    private static Resp httpGet(String urlStr, int timeoutSec) {
        Resp r = new Resp();
        r.url = urlStr;
        HttpURLConnection conn = null;
        try {
            String cur = urlStr;
            for (int redir = 0; redir < 5; redir++) {
                URL u = new URL(cur);
                String proto = u.getProtocol();
                if (!"http".equals(proto) && !"https".equals(proto)) { r.err = "protocolo nao suportado"; return r; }
                conn = (HttpURLConnection) u.openConnection();
                conn.setInstanceFollowRedirects(false);
                conn.setConnectTimeout(8000);
                conn.setReadTimeout(Math.max(4000, timeoutSec * 1000));
                conn.setRequestProperty("User-Agent", UA);
                conn.setRequestProperty("Accept", "text/html,application/xhtml+xml,application/json,text/plain;q=0.9,*/*;q=0.8");
                conn.setRequestProperty("Accept-Language", "pt-BR,pt;q=0.9,en;q=0.8");
                int code = conn.getResponseCode();
                if (code >= 300 && code < 400) {
                    String loc = conn.getHeaderField("Location");
                    conn.disconnect();
                    conn = null;
                    if (loc == null || loc.length() == 0) { r.code = code; r.err = "redirect sem location"; return r; }
                    cur = new URL(u, loc).toString();
                    r.url = cur;
                    continue;
                }
                r.code = code;
                r.ctype = conn.getContentType() == null ? "" : conn.getContentType();
                InputStream in = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
                if (in == null) { r.err = "http " + code + " sem corpo"; conn.disconnect(); conn = null; return r; }
                String enc = conn.getContentEncoding();
                if (enc != null && enc.toLowerCase(Locale.US).contains("gzip")) {
                    try { in = new GZIPInputStream(in); } catch (Throwable ignored) {}
                }
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0 && bos.size() < CAP_RAW) bos.write(buf, 0, Math.min(n, CAP_RAW - bos.size()));
                try { in.close(); } catch (Throwable ignored) {}
                conn.disconnect();
                conn = null;
                r.body = new String(bos.toByteArray(), charsetOf(r.ctype));
                return r;
            }
            r.err = "redirects demais";
        } catch (Throwable t) {
            r.err = String.valueOf(t);
            if (conn != null) try { conn.disconnect(); } catch (Throwable ignored) {}
        }
        return r;
    }

    private static String decodeEntities(String s) {
        if (s == null) return "";
        s = s.replace("\u00a0", " ");
        StringBuilder sb = new StringBuilder(s.length());
        Matcher num = Pattern.compile("&#(x?)([0-9a-fA-F]+);").matcher(s);
        int last = 0;
        while (num.find()) {
            sb.append(s, last, num.start());
            try {
                int cp = Integer.parseInt(num.group(2), num.group(1).length() > 0 ? 16 : 10);
                if (cp > 0 && cp <= 0x10FFFF) sb.appendCodePoint(cp);
            } catch (Throwable ignored) {}
            last = num.end();
        }
        sb.append(s.substring(last));
        String o = sb.toString();
        o = o.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
                .replace("&#39;", "'").replace("&apos;", "'")
                .replace("&hellip;", "…").replace("&mdash;", "—").replace("&ndash;", "–")
                .replace("&laquo;", "«").replace("&raquo;", "»").replace("&nbsp;", " ");
        o = o.replace("&amp;", "&");
        return o;
    }

    private static String htmlInline(String h) {
        if (h == null) return "";
        return decodeEntities(h.replaceAll("(?s)<[^>]+>", " ")).replaceAll("\\s+", " ").trim();
    }

    private static String stripTitle(String raw, String fallback) {
        try {
            Matcher m = Pattern.compile("<title[^>]*>(.*?)</title>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL).matcher(raw == null ? "" : raw);
            if (m.find()) {
                String t = htmlInline(m.group(1));
                if (t.length() > 0) return t.length() > 120 ? t.substring(0, 120) : t;
            }
        } catch (Throwable ignored) {}
        return fallback == null ? "" : fallback;
    }

    private static String pickMain(String raw) {
        try {
            Matcher m = Pattern.compile("(?is)<(article|main)\\b[^>]*>(.*?)</\\1>").matcher(raw);
            String best = null;
            while (m.find()) {
                String cand = m.group(2);
                if (cand == null) continue;
                if (best == null || cand.length() > best.length()) best = cand;
            }
            if (best != null && best.length() > 800) return best;
        } catch (Throwable ignored) {}
        return null;
    }

    static String htmlToText(String raw) {
        if (raw == null) return "";
        String s = raw;
        String main = pickMain(s);
        if (main != null) s = main;
        s = s.replaceAll("(?is)<!--.*?-->", " ");
        s = s.replaceAll("(?is)<(script|style|noscript|svg|template|nav|footer|header|aside|form|iframe|select|button)\\b[^>]*>.*?</\\1>", " ");
        s = s.replaceAll("(?i)<br\\s*/?>", "\n");
        s = s.replaceAll("(?i)</(p|div|li|ul|ol|tr|h[1-6]|section|article|main|pre|blockquote|table|dt|dd|figure|figcaption|title)\\s*>", "\n");
        s = s.replaceAll("(?i)</?(p|div|li|ul|ol|tr|h[1-6]|section|article|main|pre|blockquote|table|dt|dd|figure|figcaption|title)\\b[^>]*>", "\n");
        s = s.replaceAll("(?s)<[^>]+>", " ");
        s = decodeEntities(s);
        s = s.replace("\r", "");
        s = s.replaceAll("[ \\t\\x0B\\f]+", " ");
        s = s.replaceAll(" *\\n *", "\n");
        s = s.replaceAll("\\n{3,}", "\n\n");
        return s.trim();
    }

    private static String unwrapDdg(String href) {
        if (href == null) return "";
        String h = decodeEntities(href.trim());
        if (h.startsWith("//")) h = "https:" + h;
        int q = h.indexOf("uddg=");
        if (q >= 0) {
            String enc = h.substring(q + 5);
            int amp = enc.indexOf('&');
            if (amp >= 0) enc = enc.substring(0, amp);
            try { return URLDecoder.decode(enc, "UTF-8"); } catch (Throwable ignored) {}
        }
        return h;
    }

    private static String hostOf(String url) {
        try { return new URL(url).getHost(); } catch (Throwable t) { return ""; }
    }

    private static JSONArray ddg(String query) {
        JSONArray results = new JSONArray();
        try {
            String url = "https://lite.duckduckgo.com/lite/?q=" + URLEncoder.encode(query, "UTF-8");
            Resp r = httpGet(url, 9);
            if (r.code < 200 || r.code >= 300 || r.body == null) return results;
            String html = r.body;
            Matcher ta = Pattern.compile("(?is)<a\\b[^>]*>.*?</a>").matcher(html);
            Matcher ps = Pattern.compile("(?is)<td[^>]*class=['\"]result-snippet['\"][^>]*>(.*?)</td>").matcher(html);
            while (ta.find() && results.length() < 8) {
                String tag = ta.group();
                if (!tag.contains("result-link")) continue;
                Matcher mh = Pattern.compile("(?i)href\\s*=\\s*['\"]([^'\"]+)['\"]").matcher(tag);
                if (!mh.find()) continue;
                String u = unwrapDdg(mh.group(1));
                if (!u.startsWith("http://") && !u.startsWith("https://")) continue;
                String title = htmlInline(tag.replaceAll("(?is)^<a\\b[^>]*>", "").replaceAll("(?is)</a>$", ""));
                if (title.length() == 0) title = u;
                String snippet = "";
                try {
                    ps.region(ta.end(), html.length());
                    if (ps.find()) snippet = htmlInline(ps.group(1));
                } catch (Throwable ignored) {}
                JSONObject o = new JSONObject();
                o.put("title", title);
                o.put("url", u);
                o.put("snippet", snippet);
                o.put("host", hostOf(u));
                results.put(o);
            }
        } catch (Throwable ignored) {}
        return results;
    }

    private static JSONArray wiki(String query) {
        JSONArray results = new JSONArray();
        try {
            String url = "https://pt.wikipedia.org/w/api.php?action=query&list=search&format=json&utf8=1&srlimit=6&srsearch="
                    + URLEncoder.encode(query, "UTF-8");
            Resp r = httpGet(url, 9);
            if (r.code < 200 || r.code >= 300 || r.body == null) return results;
            JSONObject root = new JSONObject(r.body);
            JSONObject qy = root.optJSONObject("query");
            JSONArray arr = qy == null ? null : qy.optJSONArray("search");
            if (arr == null) return results;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject it = arr.optJSONObject(i);
                if (it == null) continue;
                JSONObject o = new JSONObject();
                o.put("title", it.optString("title", ""));
                o.put("url", "https://pt.wikipedia.org/?curid=" + it.optLong("pageid", 0));
                o.put("snippet", htmlInline(it.optString("snippet", "")));
                o.put("host", "pt.wikipedia.org");
                results.put(o);
            }
        } catch (Throwable ignored) {}
        return results;
    }

    static String search(Activity a, String q) {
        JSONObject out = new JSONObject();
        long t0 = SystemClock.elapsedRealtime();
        try {
            String query = q == null ? "" : q.trim();
            if (query.length() == 0) { out.put("error", "consulta vazia"); return out.toString(); }
            JSONArray res = ddg(query);
            String src = "duckduckgo";
            if (res.length() == 0) { res = wiki(query); src = "wikipedia"; }
            out.put("ok", true);
            out.put("query", query);
            out.put("source", src);
            out.put("count", res.length());
            out.put("ms", SystemClock.elapsedRealtime() - t0);
            out.put("results", res);
            return out.toString();
        } catch (Throwable t) {
            try { out.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return out.toString();
        }
    }

    // ---- doc store ---------------------------------------------------------
    private static String md5(String s) {
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] d = md.digest(s.getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < d.length; i++) sb.append(String.format("%02x", d[i] & 0xff));
            return sb.toString();
        } catch (Throwable t) { return "doc" + Math.abs(s.hashCode()); }
    }

    private static JSONObject readIndex() {
        try {
            Payload.Result r = Payload.sh("cat " + shq(INDEX) + " 2>/dev/null", 8);
            if (r.code == 0 && r.out != null && r.out.trim().length() > 0) {
                JSONObject o = new JSONObject(r.out.trim());
                if (o.optJSONArray("docs") == null) o.put("docs", new JSONArray());
                return o;
            }
        } catch (Throwable ignored) {}
        JSONObject o = new JSONObject();
        try { o.put("docs", new JSONArray()); } catch (Throwable ignored) {}
        return o;
    }

    private static boolean writeIndex(JSONObject idx) {
        try {
            String b64 = Base64.encodeToString(idx.toString().getBytes("UTF-8"), Base64.NO_WRAP);
            String cmd = "mkdir -p " + DIR + " && printf '%s' " + shq(b64) + " | base64 -d > " + INDEX + ".tmp && mv " + INDEX + ".tmp " + INDEX + " && echo OK";
            Payload.Result r = Payload.sh(cmd, 15);
            return r.out != null && r.out.contains("OK");
        } catch (Throwable t) { return false; }
    }

    static JSONObject saveDoc(String url, String title, String text) {
        JSONObject o = new JSONObject();
        try {
            if (text == null || text.length() < 40 || url == null) return o;
            String t = text.length() > MAX_DOC ? (text.substring(0, MAX_DOC) + "\n…") : text;
            String id = md5(url).substring(0, 12);
            String b64 = Base64.encodeToString(t.getBytes("UTF-8"), Base64.NO_WRAP);
            String cmd = "mkdir -p " + DIR + " && printf '%s' " + shq(b64) + " | base64 -d > " + DIR + "/" + id + ".txt && echo OK";
            Payload.Result r = Payload.sh(cmd, 20);
            if (r.out == null || !r.out.contains("OK")) { o.put("error", "falha ao gravar texto"); return o; }
            JSONObject idx = readIndex();
            JSONArray docs = idx.optJSONArray("docs");
            if (docs == null) { docs = new JSONArray(); idx.put("docs", docs); }
            JSONArray next = new JSONArray();
            JSONObject ent = new JSONObject();
            ent.put("id", id);
            ent.put("title", title == null ? url : (title.length() > 120 ? title.substring(0, 120) : title));
            ent.put("url", url);
            ent.put("chars", t.length());
            ent.put("ts", System.currentTimeMillis());
            next.put(ent);
            for (int i = 0; i < docs.length() && next.length() < MAX_DOCS; i++) {
                JSONObject old = docs.optJSONObject(i);
                if (old == null || id.equals(old.optString("id"))) continue;
                next.put(old);
            }
            idx.put("docs", next);
            writeIndex(idx);
            o.put("id", id);
            o.put("chars", t.length());
            return o;
        } catch (Throwable t) {
            try { o.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return o;
        }
    }

    static String listDocs(Activity a) {
        JSONObject out = new JSONObject();
        try {
            JSONArray docs = readIndex().optJSONArray("docs");
            if (docs == null) docs = new JSONArray();
            out.put("ok", true);
            out.put("count", docs.length());
            out.put("docs", docs);
            return out.toString();
        } catch (Throwable t) {
            try { out.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return out.toString();
        }
    }

    private static boolean validId(String id) {
        return id != null && id.matches("[a-f0-9]{6,32}|doc-?[0-9]+");
    }

    static String getDoc(Activity a, String id) {
        JSONObject out = new JSONObject();
        try {
            String idv = id == null ? "" : id.trim();
            if (!validId(idv)) { out.put("error", "id invalido"); return out.toString(); }
            Payload.Result r = Payload.sh("cat " + DIR + "/" + idv + ".txt 2>/dev/null", 10);
            if (r.code != 0 || r.out == null || r.out.length() == 0) { out.put("error", "doc nao encontrado"); return out.toString(); }
            String title = idv, url = "";
            JSONArray docs = readIndex().optJSONArray("docs");
            if (docs != null) {
                for (int i = 0; i < docs.length(); i++) {
                    JSONObject d = docs.optJSONObject(i);
                    if (d != null && idv.equals(d.optString("id"))) {
                        title = d.optString("title", idv);
                        url = d.optString("url", "");
                        break;
                    }
                }
            }
            out.put("ok", true);
            out.put("id", idv);
            out.put("title", title);
            out.put("url", url);
            out.put("chars", r.out.length());
            out.put("text", r.out);
            return out.toString();
        } catch (Throwable t) {
            try { out.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return out.toString();
        }
    }

    static String delDoc(Activity a, String id) {
        JSONObject out = new JSONObject();
        try {
            String idv = id == null ? "" : id.trim();
            if (!validId(idv)) { out.put("error", "id invalido"); return out.toString(); }
            Payload.sh("rm -f " + DIR + "/" + idv + ".txt", 8);
            JSONObject idx = readIndex();
            JSONArray docs = idx.optJSONArray("docs");
            JSONArray next = new JSONArray();
            if (docs != null) {
                for (int i = 0; i < docs.length(); i++) {
                    JSONObject d = docs.optJSONObject(i);
                    if (d != null && !idv.equals(d.optString("id"))) next.put(d);
                }
            }
            idx.put("docs", next);
            writeIndex(idx);
            out.put("ok", true);
            out.put("count", next.length());
            return out.toString();
        } catch (Throwable t) {
            try { out.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return out.toString();
        }
    }

    // ---- page fetch + readable text ----------------------------------------
    static String fetch(Activity a, String urlStr) {
        JSONObject out = new JSONObject();
        long t0 = SystemClock.elapsedRealtime();
        try {
            String u = urlStr == null ? "" : urlStr.trim();
            if (!u.startsWith("http://") && !u.startsWith("https://")) {
                out.put("error", "url precisa comecar com http(s)://");
                return out.toString();
            }
            Resp r = httpGet(u, 12);
            if (r.err.length() > 0 && r.code == 0) { out.put("error", r.err); return out.toString(); }
            if (r.code < 200 || r.code >= 300) {
                out.put("error", "http " + r.code + (r.err.length() > 0 ? " " + r.err : ""));
                return out.toString();
            }
            String raw = r.body == null ? "" : r.body;
            boolean html = r.ctype.toLowerCase(Locale.US).contains("html")
                    || raw.contains("<html") || raw.contains("<body") || raw.contains("</p>");
            String title;
            String text;
            if (html) {
                title = stripTitle(raw, hostOf(r.url));
                text = htmlToText(raw);
            } else {
                title = hostOf(r.url);
                text = raw.trim();
            }
            if (text.length() == 0) { out.put("error", "pagina sem texto legivel"); return out.toString(); }
            if (text.length() > MAX_TEXT) text = text.substring(0, MAX_TEXT) + "…";
            JSONObject saved = saveDoc(r.url, title, text);
            out.put("ok", true);
            out.put("url", r.url);
            out.put("title", title);
            out.put("chars", text.length());
            out.put("text", text);
            out.put("docId", saved.optString("id", ""));
            out.put("saved", saved.has("id"));
            out.put("ms", SystemClock.elapsedRealtime() - t0);
            return out.toString();
        } catch (Throwable t) {
            try { out.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return out.toString();
        }
    }

    // ---- excerpt + research -------------------------------------------------
    private static String[] tokens(String query) {
        String[] raw = query.toLowerCase(Locale.US).split("[^\\p{L}\\p{N}]+");
        ArrayList<String> out = new ArrayList<String>();
        for (int i = 0; i < raw.length; i++) {
            String t = raw[i];
            if (t.length() >= 4 && !STOP.contains(t) && !out.contains(t)) out.add(t);
        }
        return out.toArray(new String[out.size()]);
    }

    private static String excerpt(String text, String[] toks, int maxChars) {
        if (text == null) return "";
        String[] sents = text.split("(?<=[.!?])\\s+|\\n+");
        ArrayList<String> cand = new ArrayList<String>();
        ArrayList<Integer> score = new ArrayList<Integer>();
        int n = 0;
        for (int i = 0; i < sents.length && n < 160; i++) {
            String s = sents[i].trim().replaceAll("\\s+", " ");
            if (s.length() < 30 || s.length() > 700) continue;
            String low = s.toLowerCase(Locale.US);
            int sc = 0;
            for (int ti = 0; ti < toks.length; ti++) if (low.contains(toks[ti])) sc++;
            if (n == 0) sc += 1;
            cand.add(s);
            score.add(sc);
            n++;
        }
        if (cand.isEmpty()) return text.length() > maxChars ? text.substring(0, maxChars) : text;
        boolean[] used = new boolean[cand.size()];
        ArrayList<Integer> picked = new ArrayList<Integer>();
        for (int round = 0; round < 5; round++) {
            int best = -1;
            int bestSc = 0;
            for (int i = 0; i < cand.size(); i++) {
                if (used[i]) continue;
                int sc = score.get(i);
                if (sc > bestSc) { best = i; bestSc = sc; }
            }
            if (best < 0 || (bestSc <= 1 && round >= 1)) break;
            used[best] = true;
            picked.add(best);
        }
        if (picked.isEmpty()) picked.add(0);
        java.util.Collections.sort(picked);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < picked.size(); i++) {
            String s = cand.get(picked.get(i));
            if (sb.length() > 0) sb.append(' ');
            if (sb.length() + s.length() > maxChars) {
                int room = maxChars - sb.length();
                if (room > 60) sb.append(s, 0, room);
                break;
            }
            sb.append(s);
        }
        return sb.toString().trim();
    }

    static String research(Activity a, String q) {
        JSONObject out = new JSONObject();
        long t0 = SystemClock.elapsedRealtime();
        try {
            String query = q == null ? "" : q.trim();
            if (query.length() == 0) { out.put("error", "consulta vazia"); return out.toString(); }
            JSONArray found = ddg(query);
            if (found.length() == 0) found = wiki(query);
            String[] toks = tokens(query);
            ArrayList<String> urls = new ArrayList<String>();
            ArrayList<String> titles = new ArrayList<String>();
            for (int i = 0; i < found.length() && urls.size() < 3; i++) {
                JSONObject r = found.optJSONObject(i);
                if (r == null) continue;
                String u = r.optString("url", "");
                String low = u.toLowerCase(Locale.US);
                if (!u.startsWith("http") || low.endsWith(".pdf") || low.endsWith(".zip") || low.endsWith(".apk")
                        || low.endsWith(".mp4") || low.contains("youtube.com/watch") || low.contains("facebook.com")) continue;
                if (urls.contains(u)) continue;
                urls.add(u);
                titles.add(r.optString("title", u));
            }
            final int n = urls.size();
            final String[] bodies = new String[n];
            final Resp[] resps = new Resp[n];
            boolean[] done = new boolean[n];
            Thread[] threads = new Thread[n];
            for (int i = 0; i < n; i++) {
                final int ix = i;
                threads[i] = new Thread(new Runnable() {
                    public void run() {
                        try { resps[ix] = httpGet(urls.get(ix), 8); } catch (Throwable ignored) {}
                    }
                }, "anon-web-" + i);
                threads[i].setDaemon(true);
                threads[i].start();
            }
            long deadline = System.currentTimeMillis() + 11500;
            for (int i = 0; i < n; i++) {
                long wait = deadline - System.currentTimeMillis();
                if (wait <= 0) break;
                try { threads[i].join(wait); } catch (Throwable ignored) {}
                if (!threads[i].isAlive() && resps[i] != null) done[i] = true;
            }
            JSONArray sources = new JSONArray();
            StringBuilder ctx = new StringBuilder();
            ctx.append("Pesquisa web: \"").append(query.length() > 120 ? query.substring(0, 120) : query).append("\"\n");
            int sourceNo = 0;
            for (int i = 0; i < n && sourceNo < 3; i++) {
                if (!done[i] || resps[i] == null) continue;
                Resp r = resps[i];
                if (r.code < 200 || r.code >= 300 || r.body == null || r.body.length() == 0) continue;
                String raw = r.body;
                boolean html = r.ctype.toLowerCase(Locale.US).contains("html") || raw.contains("<html") || raw.contains("<body");
                String title = html ? stripTitle(raw, titles.get(i)) : (r.ctype.toLowerCase(Locale.US).contains("json") ? titles.get(i) : r.url);
                String text = html ? htmlToText(raw) : raw.trim();
                if (text.length() < 80) continue;
                String ex = excerpt(text, toks, 700);
                if (ex.length() == 0) ex = text.substring(0, Math.min(300, text.length()));
                JSONObject saved = saveDoc(r.url, title, text);
                sourceNo++;
                JSONObject src = new JSONObject();
                src.put("title", title);
                src.put("url", r.url);
                src.put("chars", text.length());
                src.put("excerpt", ex);
                src.put("docId", saved.optString("id", ""));
                sources.put(src);
                String block = "\n[" + sourceNo + "] " + title + " (" + r.url + ")\n" + ex + "\n";
                if (ctx.length() + block.length() > MAX_CTX) {
                    int room = MAX_CTX - ctx.length();
                    if (room > 160) {
                        ctx.append("\n[").append(sourceNo).append("] ").append(title).append(" (").append(r.url).append(")\n")
                                .append(ex, 0, Math.min(ex.length(), room - 80)).append("\n");
                    }
                    break;
                }
                ctx.append(block);
            }
            out.put("ok", true);
            out.put("query", query);
            out.put("ms", SystemClock.elapsedRealtime() - t0);
            out.put("context", ctx.toString().trim());
            out.put("sources", sources);
            out.put("results", found);
            out.put("saved", sourceNo);
            return out.toString();
        } catch (Throwable t) {
            try { out.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return out.toString();
        }
    }
}
