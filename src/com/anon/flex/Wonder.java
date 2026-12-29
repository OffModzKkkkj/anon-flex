// [MAHI68] Wonder — indexa /sdcard/WONDEREVOLUTION (ideias, insights, projetos, diário, estudo)
// via root. Índice leve em cache; leitura e busca sob demanda (lazy) para não pesar a UI.
package com.anon.flex;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

final class Wonder {
    private Wonder() {}

    static final String ROOT = "/sdcard/WONDEREVOLUTION";
    private static final String CACHE = "wonder-index.json";
    private static final long TTL_MS = 5 * 60 * 1000L;
    private static final int CHUNK = 16000;
    private static final int MAX_HITS = 80;

    private static final String[] TEXT_EXT = {
            "md", "txt", "html", "htm", "py", "sh", "js", "json", "java", "css", "csv", "xml",
            "sql", "ini", "conf", "cfg", "log", "c", "h", "cpp", "hpp", "rs", "kt", "ts", "tsx",
            "jsx", "svg", "toml", "yml", "yaml", "gitignore", "bat", "ps1", "rb", "go", "php"
    };

    private static final String[] BUCKETS = {"ideias", "insights", "projetos", "diario", "estudo", "outros"};

    private static final String[][] RULES = {
            {"ideias", "02_ideias|/ideias/|esboços de ia/ideias|arquivo_mestre_wonder/01_composicoes|"
                    + "arquivo_mestre_wonder/02_projetos_e_ideias|minerado por ia|formas de vender|"
                    + "chats inteiros|00_catalogo"},
            {"insights", "insghts|insight|01_modelo_de_pensamento|conselhos"},
            {"projetos", "03_projetos|myprojects|githubprojetos|wonder_outputs|agentes de ia|/app/|/apps/|"
                    + "segunda-mente|saas|05_scripts_wonder|04_agentes|newx|labsi"},
            {"diario", "onde estou agora|diário|diario|díarios|diarios|escrito quando|/eu/|i'm|"
                    + "meuleadingpages|gastou"},
            {"estudo", "simulados|harvard|enem|escola/|hístorico|historico|cursos|"
                    + "métodos de estudo|metodos de estudo|exploração|exploracao|estudos|livros|"
                    + "materiais_complementares|arte da luta|mais ou menos"}
    };

    private static final String INCLUDE_ARGS =
            "--include='*.md' --include='*.txt' --include='*.html' --include='*.htm' "
                    + "--include='*.py' --include='*.sh' --include='*.js' --include='*.json' "
                    + "--include='*.java' --include='*.css' --include='*.csv' --include='*.xml' "
                    + "--include='*.sql' --include='*.ini' --include='*.conf' --include='*.cfg' "
                    + "--include='*.log' --include='*.c' --include='*.h' --include='*.cpp' "
                    + "--include='*.hpp' --include='*.rs' --include='*.kt' --include='*.ts' "
                    + "--include='*.toml' --include='*.yml' --include='*.yaml'";

    private static String q(String s) {
        return "'" + (s == null ? "" : s.replace("'", "'\\''")) + "'";
    }

    private static boolean isTextExt(String ext) {
        for (String e : TEXT_EXT) if (e.equals(ext)) return true;
        return false;
    }

    private static String bucketOf(String rel) {
        String l = rel.toLowerCase(Locale.ROOT);
        for (String[] rule : RULES) {
            String[] ns = rule[1].split("\\|");
            for (String n : ns) if (l.contains(n)) return rule[0];
        }
        return "outros";
    }

    private static String readFile(File f) {
        FileInputStream in = null;
        try {
            in = new FileInputStream(f);
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] b = new byte[8192];
            int n;
            while ((n = in.read(b)) > 0) bo.write(b, 0, n);
            return new String(bo.toByteArray(), "UTF-8");
        } catch (Throwable t) {
            return null;
        } finally {
            if (in != null) try { in.close(); } catch (Throwable ignored) {}
        }
    }

    private static void writeFile(File f, String s) {
        FileOutputStream o = null;
        try {
            o = new FileOutputStream(f);
            o.write(s.getBytes("UTF-8"));
        } catch (Throwable ignored) {
        } finally {
            if (o != null) try { o.close(); } catch (Throwable ignored) {}
        }
    }

    private static JSONObject err(String msg) {
        JSONObject o = new JSONObject();
        try {
            o.put("ok", false);
            o.put("error", msg);
        } catch (Throwable ignored) {}
        return o;
    }

    // ---- índice (cache 5 min) -------------------------------------------------

    static String list(String cacheDir, boolean refresh) {
        try {
            File cf = cacheDir == null || cacheDir.length() == 0 ? null : new File(cacheDir, CACHE);
            if (cf != null && !refresh && cf.isFile() && cf.length() > 2
                    && (System.currentTimeMillis() - cf.lastModified()) < TTL_MS) {
                String cached = readFile(cf);
                if (cached != null && cached.startsWith("{")) {
                    try {
                        JSONObject co = new JSONObject(cached);
                        co.put("cached", true);
                        return co.toString();
                    } catch (Throwable ignored) {}
                }
            }

            String cmd = "find " + q(ROOT) + " -type f -exec stat -c '%s|%Y|%n' {} + 2>/dev/null";
            Payload.Result r = Payload.sh(cmd, 30);
            String raw = r.out == null ? "" : r.out;
            if (raw.trim().length() == 0) {
                return err("sem acesso a " + ROOT + " (root ocupado? código " + r.code + ")").toString();
            }

            JSONArray items = new JSONArray();
            Map<String, Integer> counts = new HashMap<String, Integer>();
            for (String b : BUCKETS) counts.put(b, 0);
            int textCount = 0, skipped = 0;

            for (String ln : raw.split("\r?\n")) {
                if (ln.length() == 0) continue;
                int p1 = ln.indexOf('|');
                int p2 = p1 < 0 ? -1 : ln.indexOf('|', p1 + 1);
                if (p1 <= 0 || p2 <= p1) continue;
                long size;
                long mt;
                try {
                    size = Long.parseLong(ln.substring(0, p1));
                    mt = Long.parseLong(ln.substring(p1 + 1, p2));
                } catch (Throwable t) {
                    continue;
                }
                String abs = ln.substring(p2 + 1);
                if (!abs.startsWith(ROOT + "/")) continue;
                String rel = abs.substring(ROOT.length() + 1);
                if (rel.length() == 0 || rel.indexOf('\n') >= 0) continue;
                String lrel = rel.toLowerCase(Locale.ROOT);
                if (lrel.contains("__pycache__/") || lrel.endsWith(".pyc") || lrel.endsWith(".bak")) continue;
                int dot = rel.lastIndexOf('.');
                int slash = rel.lastIndexOf('/');
                String ext = dot > slash && dot >= 0 ? rel.substring(dot + 1).toLowerCase(Locale.ROOT) : "";
                boolean text = isTextExt(ext) || (ext.length() == 0 && size <= 500000);
                if (!text) { skipped++; continue; }
                textCount++;
                JSONObject it = new JSONObject();
                it.put("p", rel);
                it.put("b", bucketOf(rel));
                it.put("s", size);
                it.put("t", mt);
                items.put(it);
                String b = bucketOf(rel);
                counts.put(b, counts.getOrDefault(b, 0) + 1);
            }

            JSONArray buckets = new JSONArray();
            for (String b : BUCKETS) {
                JSONObject bo = new JSONObject();
                bo.put("k", b);
                bo.put("n", counts.getOrDefault(b, 0));
                buckets.put(bo);
            }

            JSONObject out = new JSONObject();
            out.put("ok", true);
            out.put("root", ROOT);
            out.put("total", textCount);
            out.put("skipped", skipped);
            out.put("buckets", buckets);
            out.put("items", items);
            out.put("cached", false);
            out.put("built", System.currentTimeMillis());
            String s = out.toString();
            if (cf != null) writeFile(cf, s);
            return s;
        } catch (Throwable t) {
            return err("falha ao indexar: " + t).toString();
        }
    }

    static String summary(String cacheDir, boolean refresh) {
        try {
            JSONObject o = new JSONObject(list(cacheDir, refresh));
            if (!o.optBoolean("ok", false)) return o.toString();
            JSONObject out = new JSONObject();
            out.put("ok", true);
            out.put("root", o.optString("root", ROOT));
            out.put("total", o.optInt("total"));
            out.put("skipped", o.optInt("skipped"));
            out.put("cached", o.optBoolean("cached", false));
            out.put("buckets", o.optJSONArray("buckets"));
            JSONArray sample = new JSONArray();
            JSONArray items = o.optJSONArray("items");
            if (items != null) {
                for (int i = 0; i < items.length() && i < 12; i++) {
                    sample.put(items.getJSONObject(i).optString("p"));
                }
            }
            out.put("sample", sample);
            return out.toString();
        } catch (Throwable t) {
            return err("falha: " + t).toString();
        }
    }

    // ---- leitura lazy (chunks de 16 KB) --------------------------------------

    private static String cleanRel(String rel) {
        String p = rel == null ? "" : rel.trim();
        if (p.length() == 0 || p.length() > 400) return null;
        if (p.startsWith("/") || p.contains("..") || p.contains("\u0000")
                || p.indexOf('\n') >= 0 || p.indexOf('\r') >= 0) return null;
        return p;
    }

    static String read(String rel, int off) {
        try {
            String p = cleanRel(rel);
            if (p == null) return err("caminho inválido").toString();
            if (off < 0) off = 0;
            String full = ROOT + "/" + p;
            String cmd = "p=" + q(full) + "; sz=$(wc -c < \"$p\" 2>/dev/null); "
                    + "echo \"@@$sz\"; tail -c +" + (off + 1) + " \"$p\" 2>/dev/null | head -c " + CHUNK;
            Payload.Result r = Payload.sh(cmd, 15);
            String raw = r.out == null ? "" : r.out;
            int nl = raw.indexOf('\n');
            long size = -1;
            String head = nl >= 0 ? raw.substring(0, nl).trim() : raw.trim();
            if (head.startsWith("@@")) {
                try { size = Long.parseLong(head.substring(2).trim()); } catch (Throwable ignored) {}
            }
            String data = nl >= 0 ? raw.substring(nl + 1) : "";
            if (size < 0 || data.length() == 0 && size > off) {
                return err("não foi possível ler o arquivo").toString();
            }
            long next = (long) off + CHUNK;
            boolean more = next < size;
            JSONObject out = new JSONObject();
            out.put("ok", true);
            out.put("p", p);
            out.put("off", off);
            out.put("size", size);
            out.put("next", more ? next : size);
            out.put("more", more);
            out.put("text", data);
            return out.toString();
        } catch (Throwable t) {
            return err("falha ao ler: " + t).toString();
        }
    }

    // ---- busca no conteúdo (grep fixo, limitada) -----------------------------

    private static JSONArray splitRel(String raw) {
        JSONArray arr = new JSONArray();
        if (raw == null) return arr;
        for (String ln : raw.split("\r?\n")) {
            String s = ln.trim();
            if (!s.startsWith(ROOT + "/")) continue;
            String rel = s.substring(ROOT.length() + 1);
            if (rel.length() > 0) arr.put(rel);
            if (arr.length() >= MAX_HITS) break;
        }
        return arr;
    }

    static String search(String query) {
        try {
            String s = query == null ? "" : query.trim();
            if (s.length() == 0) return err("busca vazia").toString();
            if (s.length() > 120) s = s.substring(0, 120);
            if (s.indexOf('\n') >= 0 || s.indexOf('\r') >= 0 || s.indexOf('\u0000') >= 0)
                return err("busca inválida").toString();
            String cmd = "grep -rilF " + INCLUDE_ARGS + " -e " + q(s) + " " + q(ROOT)
                    + " 2>/dev/null | head -" + MAX_HITS;
            Payload.Result r = Payload.sh(cmd, 30);
            JSONArray hits = splitRel(r.out);
            JSONObject out = new JSONObject();
            out.put("ok", true);
            out.put("q", s);
            out.put("count", hits.length());
            out.put("items", hits);
            out.put("trunc", hits.length() >= MAX_HITS);
            return out.toString();
        } catch (Throwable t) {
            return err("falha na busca: " + t).toString();
        }
    }

    // ---- mineração por preset (regex) ----------------------------------------

    private static String presetRegex(String preset) {
        String k = preset == null ? "" : preset.trim().toLowerCase(Locale.ROOT);
        if (k.equals("mods")) {
            return "módulo|modulo|xposed|lsposed|kernel|apk|hook|cheat|jogo|game|android|automa|bot|plugin|"
                    + "extens|hack|macro|trainer|inject|inje|daemon|servidor|proxy|spoof";
        }
        if (k.equals("ia")) {
            return "inteligência artificial|inteligencia artificial|agente|prompt|chatgpt|gpt|llm|"
                    + "machine learning|rede neural|neural|automa[cç]|modelo de linguagem";
        }
        if (k.equals("negocio")) {
            return "monetiz|vender|receita|assinatura|negócio|negocio|cliente|saas|produto|preço|"
                    + "preco|renda|dinheiro|marketplace|freelance|servi[cç]o";
        }
        if (k.equals("estudo")) {
            return "enem|harvard|vestibular|concurso|método de estudo|metodo de estudo|revisão|revisao|"
                    + "estudar|aprendiz|simulado|cronograma";
        }
        return null;
    }

    static String mine(String preset) {
        try {
            String re = presetRegex(preset);
            if (re == null) return err("preset inválido (mods|ia|negocio|estudo)").toString();
            String cmd = "grep -rilE " + INCLUDE_ARGS + " -e " + q(re) + " " + q(ROOT)
                    + " 2>/dev/null | head -60";
            Payload.Result r = Payload.sh(cmd, 30);
            JSONArray hits = splitRel(r.out);
            JSONObject out = new JSONObject();
            out.put("ok", true);
            out.put("preset", preset.trim().toLowerCase(Locale.ROOT));
            out.put("count", hits.length());
            out.put("items", hits);
            out.put("trunc", hits.length() >= 60);
            return out.toString();
        } catch (Throwable t) {
            return err("falha na mineração: " + t).toString();
        }
    }
}
