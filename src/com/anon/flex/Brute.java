// [MAHI68] Brute — tiny HTTP word/number brute for own endpoints (lab / APIs you control).
package com.anon.flex;

import android.app.Activity;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;

final class Brute {
    private Brute() {}

    private static String httpGet(String url, int timeoutMs, int maxBody) {
        HttpURLConnection c = null;
        try {
            URL u = new URL(url);
            c = (HttpURLConnection) u.openConnection();
            c.setConnectTimeout(timeoutMs);
            c.setReadTimeout(timeoutMs);
            c.setRequestMethod("GET");
            c.setInstanceFollowRedirects(false);
            c.setRequestProperty("User-Agent", "ANON-Flex-Brute/1.0");
            int code = c.getResponseCode();
            InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
            StringBuilder sb = new StringBuilder();
            if (in != null) {
                BufferedReader r = new BufferedReader(new InputStreamReader(in, "UTF-8"));
                char[] buf = new char[2048];
                int n;
                while ((n = r.read(buf)) > 0 && sb.length() < maxBody) sb.append(buf, 0, Math.min(n, maxBody - sb.length()));
                r.close();
            }
            return code + " " + sb.toString();
        } catch (Throwable t) {
            return "ERR " + t;
        } finally {
            if (c != null) try { c.disconnect(); } catch (Throwable ignored) {}
        }
    }

    static String run(Activity a, String urlTpl, String mode, String fromStr, String toStr,
                      String wordlist, String pat, String maxStr) {
        JSONObject out = new JSONObject();
        try {
            if (urlTpl == null || urlTpl.trim().length() == 0) { out.put("error", "url vazia (use {w} no ponto do código)"); return out.toString(); }
            String tpl = urlTpl.trim();
            if (!tpl.startsWith("http://") && !tpl.startsWith("https://")) { out.put("error", "url precisa http(s)://"); return out.toString(); }
            int max = 20000;
            try { int m = Integer.parseInt(maxStr); if (m > 0 && m <= 100000) max = m; } catch (Throwable ignored) {}
            List<String> words = new ArrayList<String>();
            if ("list".equals(mode)) {
                if (wordlist != null) {
                    String[] parts = wordlist.split("[\\r\\n,;\\s]+");
                    for (String p : parts) {
                        if (p.trim().length() > 0) words.add(p.trim());
                        if (words.size() >= max) break;
                    }
                }
            } else {
                int from = 0, to = 9999;
                try { from = Integer.parseInt(fromStr.trim()); } catch (Throwable ignored) {}
                try { to = Integer.parseInt(toStr.trim()); } catch (Throwable ignored) {}
                if (to < from) { int x = from; from = to; to = x; }
                int width = String.valueOf(Math.max(to, from)).length();
                if (fromStr != null && fromStr.trim().startsWith("0") && fromStr.trim().length() > 1) width = fromStr.trim().length();
                for (int i = from; i <= to && words.size() < max; i++) {
                    String w = String.valueOf(i);
                    while (w.length() < width) w = "0" + w;
                    words.add(w);
                }
            }
            if (words.isEmpty()) { out.put("error", "nenhuma palavra/numero para testar"); return out.toString(); }
            String patLower = pat == null ? "" : pat.trim().toLowerCase();
            if (patLower.length() == 0) patLower = "\"ok\":true";
            long t0 = System.currentTimeMillis();
            int tried = 0;
            JSONArray hits = new JSONArray();
            String last = "";
            for (String w : words) {
                String url = tpl.contains("{w}") ? tpl.replace("{w}", enc(w)) : (tpl + enc(w));
                String resp = httpGet(url, 3000, 800);
                tried++;
                last = "[" + w + "] " + resp;
                String rl = resp.toLowerCase();
                boolean hit = rl.contains(patLower);
                if (!hit && patLower.equals("\"ok\":true")) {
                    hit = rl.startsWith("200") && (rl.contains("success") || rl.contains("\"valid\":true") || rl.contains("\"premium\"")) && !rl.contains("false");
                }
                if (hit) {
                    JSONObject h = new JSONObject();
                    h.put("word", w);
                    h.put("response", resp.length() > 200 ? resp.substring(0, 200) : resp);
                    hits.put(h);
                    if (hits.length() >= 5) break;
                }
            }
            out.put("ok", true);
            out.put("tried", tried);
            out.put("total", words.size());
            out.put("hits", hits);
            out.put("ms", System.currentTimeMillis() - t0);
            out.put("last", last);
            return out.toString();
        } catch (Throwable t) {
            try { out.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
            return out.toString();
        }
    }

    private static String enc(String s) {
        try { return java.net.URLEncoder.encode(s, "UTF-8"); } catch (Throwable t) { return s; }
    }
}
