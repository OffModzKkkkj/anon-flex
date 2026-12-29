// [MAHI68] FlexCli — headless command entry for testing/inspection from adb root.
// am start -n com.anon.flex/.WelcomeActivity --es anon_cmd "scan:com.anon.flex.lab"
package com.anon.flex;

import android.app.Activity;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;

final class FlexCli {
    private FlexCli() {}

    private static final String TAG = "AnonFlex/Cli";

    private static int parseIntSafe(String s) {
        try { return Integer.parseInt(String.valueOf(s).trim()); } catch (Throwable t) { return -1; }
    }

    // "ui:<delayMs>:<js>" — executa JS na WebView (teste/automacao do app)
    private static void runUiCmd(final Activity a, final String rest) {
        try {
            if (!(a instanceof WelcomeActivity)) return;
            String r = rest == null ? "" : rest.trim();
            long delay = 0;
            int sep = r.indexOf(':');
            if (sep > 0 && r.substring(0, sep).trim().matches("[0-9]{1,6}")) {
                delay = Long.parseLong(r.substring(0, sep).trim());
                r = r.substring(sep + 1);
            }
            ((WelcomeActivity) a).evalUi(r, delay);
        } catch (Throwable ignored) {}
    }

    // "uiout:<delayMs>:<js>" — avalia JS na WebView e grava o resultado em files/cli.out
    private static void runUiOut(final Activity a, final String rest) {
        try {
            if (!(a instanceof WelcomeActivity)) return;
            String r = rest == null ? "" : rest.trim();
            long delay = 0;
            int sep = r.indexOf(':');
            if (sep > 0 && r.substring(0, sep).trim().matches("[0-9]{1,6}")) {
                delay = Long.parseLong(r.substring(0, sep).trim());
                r = r.substring(sep + 1);
            }
            ((WelcomeActivity) a).evalUiOut(r, delay);
        } catch (Throwable ignored) {}
    }

    // selftest: scan i32 33 na heap java -> list -> filter unchanged -> list -> write mesmo valor
    private static String memtest() {
        try {
            org.json.JSONObject root = new org.json.JSONObject();
            root.put("scan", new org.json.JSONObject(MemScan.scan("i32", "33", "java")));
            root.put("list", new org.json.JSONObject(MemScan.list("0", "3")));
            root.put("filter", new org.json.JSONObject(MemScan.filter("unchanged", "")));
            String l2 = MemScan.list("0", "3");
            root.put("list2", new org.json.JSONObject(l2));
            org.json.JSONArray items = new org.json.JSONObject(l2).optJSONArray("items");
            if (items != null && items.length() > 0) {
                org.json.JSONObject it = items.optJSONObject(0);
                if (it != null) {
                    root.put("write", new org.json.JSONObject(MemScan.write(it.optString("a"), it.optString("v"))));
                }
            }
            root.put("frozen0", new org.json.JSONObject(MemScan.frozen()));
            memtestExtra(root);
            root.put("ok", true);
            return root.toString();
        } catch (Throwable t) {
            return "{\"ok\":false,\"error\":\"" + String.valueOf(t).replace("\"", "'") + "\"}";
        }
    }

    // extras da v3.13: all/fuzzy, grupo, xor, ponteiro, cadeia + verificacao de offsets
    private static void memtestExtra(org.json.JSONObject root) throws Exception {
        long stack = 0L;
        try {
            org.json.JSONObject rg = new org.json.JSONObject(MemScan.regions());
            org.json.JSONArray arr = rg.optJSONArray("regions");
            for (int i = 0; arr != null && i < arr.length(); i++) {
                org.json.JSONObject o = arr.optJSONObject(i);
                if (o != null && "stack".equals(o.optString("cls"))) {
                    String st = o.optString("start");
                    if (st.startsWith("0x")) stack = Long.parseUnsignedLong(st.substring(2), 16);
                    break;
                }
            }
        } catch (Throwable ignored) {}

        org.json.JSONObject baseScan = new org.json.JSONObject(MemScan.scan("i32", "33", "java"));
        root.put("baseScan", baseScan);
        String A = null;
        org.json.JSONObject bl = new org.json.JSONObject(MemScan.list("0", "1"));
        org.json.JSONArray bi = bl.optJSONArray("items");
        if (bi != null && bi.length() > 0) A = bi.optJSONObject(0).optString("a");
        root.put("baseAddr", A == null ? "" : A);

        root.put("all", new org.json.JSONObject(MemScan.scanAll("i32", "java", "200000")));
        root.put("allFilter", new org.json.JSONObject(MemScan.filter("unchanged", "")));

        root.put("group", new org.json.JSONObject(MemScan.scanGroup("i32", "33,*", "java")));
        root.put("groupList", new org.json.JSONObject(MemScan.list("0", "2")));

        root.put("xor", new org.json.JSONObject(MemScan.scanXor("i32", "0x01010101", "java")));
        root.put("xorList", new org.json.JSONObject(MemScan.list("0", "2")));

        if (A != null) {
            root.put("ptrSelf", new org.json.JSONObject(MemScan.scanPointer(A, "0x100", "all")));
        }
        if (stack != 0L) {
            String sHex = "0x" + Long.toHexString(stack);
            root.put("ptrStack", new org.json.JSONObject(MemScan.scanPointer(sHex, "0x100000", "all")));
            org.json.JSONObject ch = new org.json.JSONObject(MemScan.pointerChain(sHex, "2", "0x1000", "all"));
            int checked = 0, verified = 0;
            org.json.JSONArray cs = ch.optJSONArray("chains");
            StringBuilder sample = new StringBuilder();
            for (int i = 0; cs != null && i < Math.min(5, cs.length()); i++) {
                org.json.JSONObject c = cs.optJSONObject(i);
                if (c == null) continue;
                org.json.JSONArray offs = c.optJSONArray("offsets");
                StringBuilder sb = new StringBuilder();
                for (int k = 0; offs != null && k < offs.length(); k++) {
                    if (k > 0) sb.append(',');
                    sb.append(offs.optLong(k));
                }
                org.json.JSONObject f = new org.json.JSONObject(MemScan.follow(c.optString("base"), sb.toString()));
                checked++;
                boolean ok = f.optBoolean("ok") && sHex.equals(f.optString("addr"));
                if (ok) verified++;
                if (i == 0) sample.append(c.optString("base")).append('|').append(sb).append('|')
                        .append(f.optString("addr")).append('|').append(ok);
            }
            // resumo da cadeia (sem despejar tudo)
            org.json.JSONObject csum = new org.json.JSONObject();
            csum.put("ok", ch.optBoolean("ok"));
            csum.put("count", ch.optInt("count"));
            csum.put("totalChains", ch.optInt("totalChains"));
            csum.put("pointers", ch.optInt("pointers"));
            csum.put("pmapTruncated", ch.optBoolean("pmapTruncated"));
            csum.put("ms", ch.optLong("ms"));
            csum.put("checked", checked);
            csum.put("verified", verified);
            csum.put("sample", sample.toString());
            root.put("chain", csum);
        }
    }

    static void exec(final Activity a, final String rawCmd) {
        if (a == null || rawCmd == null) return;
        final String cmd = rawCmd.trim();
        final String workDir = a.getCacheDir() == null ? "/data/user/0/com.anon.flex/cache" : a.getCacheDir().getAbsolutePath();
        Repos.setWorkDir(workDir);
        new Thread(new Runnable() {
            public void run() {
                String out;
                try {
                    if (cmd.startsWith("uiout:")) {
                        runUiOut(a, cmd.substring(6));
                        return;
                    } else if (cmd.startsWith("ui:")) {
                        runUiCmd(a, cmd.substring(3));
                        out = "{\"ok\":true}";
                    } else if (cmd.startsWith("scan:")) {
                        out = Funcs.scan(a, cmd.substring(5).trim());
                    } else if (cmd.startsWith("aiscan:")) {
                        out = Funcs.aiScan(a, cmd.substring(7).trim());
                    } else if ("funcs".equals(cmd)) {
                        out = Funcs.list(a);
                    } else if (cmd.startsWith("open:")) {
                        out = ApkWork.open(a, cmd.substring(5).trim());
                    } else if (cmd.startsWith("audit:")) {
                        out = ApkAudit.analyze(a, cmd.substring(6).trim());
                    } else if (cmd.startsWith("agent:")) {
                        out = Agent.plan(a, cmd.substring(6).trim());
                    } else if (cmd.startsWith("agentapply:")) {
                        out = Agent.apply(a, cmd.substring(11).trim());
                    } else if (cmd.startsWith("clone:") || cmd.startsWith("clonehack:")) {
                        boolean hack = cmd.startsWith("clonehack:");
                        String rest = cmd.substring(hack ? 10 : 6).trim();
                        int sep = rest.indexOf(':');
                        if (sep <= 0) out = "{\"ok\":false,\"error\":\"use clone:origem:novo\"}";
                        else {
                            String src = rest.substring(0, sep).trim();
                            String dst = rest.substring(sep + 1).trim();
                            out = hack ? ApkWork.cloneHack(a, src, dst) : ApkWork.cloneApp(a, src, dst);
                        }
                    } else if ("ksu".equals(cmd)) {
                        out = Ksu.status();
                    } else if ("ksusync".equals(cmd)) {
                        out = Ksu.sync();
                    } else if ("ksumods".equals(cmd)) {
                        out = Ksu.mods();
                    } else if (cmd.startsWith("ksuact:")) {
                        String rest = cmd.substring(7).trim();
                        int sep = rest.indexOf(':');
                        out = sep <= 0 ? "{\"ok\":false,\"error\":\"use ksuact:id:action\"}"
                                : Ksu.modAction(rest.substring(0, sep).trim(), rest.substring(sep + 1).trim());
                    } else if (cmd.startsWith("ksuinstall:")) {
                        out = Ksu.installZip(cmd.substring(11).trim());
                    } else if ("ksubootguard".equals(cmd) || "ksubootreset".equals(cmd)) {
                        out = Ksu.bootguard(cmd.endsWith("reset") ? "reset" : "status");
                    } else if ("ksuknative".equals(cmd)) {
                        out = Ksu.knative();
                    } else if ("ksuselftest".equals(cmd) || cmd.startsWith("ksuselftest:")) {
                        out = Ksu.selftest(cmd.indexOf(':') > 0 ? cmd.substring(cmd.indexOf(':') + 1) : "quick");
                    } else if ("repocurated".equals(cmd)) {
                        out = Repos.curated();
                    } else if (cmd.startsWith("repolist:")) {
                        String rest = cmd.substring(9).trim();
                        int sep = rest.indexOf(':');
                        String rk = sep > 0 ? rest.substring(0, sep) : rest;
                        String rq = sep > 0 ? rest.substring(sep + 1) : "";
                        boolean rf = rq.startsWith("!");
                        out = Repos.list(rk, rf ? rq.substring(1) : rq, rf);
                    } else if (cmd.startsWith("repodl:")) {
                        String rest = cmd.substring(7).trim();
                        int sep = rest.indexOf(':');
                        out = sep <= 0 ? "{\"ok\":false,\"error\":\"use repodl:kind:id\"}"
                                : Repos.download(rest.substring(0, sep).trim(), rest.substring(sep + 1).trim(), workDir);
                    } else if (cmd.startsWith("repoana:")) {
                        String rest = cmd.substring(8).trim();
                        int sep = rest.indexOf(':');
                        out = sep <= 0 ? "{\"ok\":false,\"error\":\"use repoana:kind:path\"}"
                                : Repos.analyze(rest.substring(0, sep).trim(), rest.substring(sep + 1).trim());
                    } else if (cmd.startsWith("dbapps:")) {
                        out = DataTools.dbApps(a, cmd.substring(7).trim());
                    } else if (cmd.equals("dbapps")) {
                        out = DataTools.dbApps(a, "");
                    } else if (cmd.startsWith("dbtables:")) {
                        String p = cmd.substring(9).trim();
                        out = p.startsWith("/") ? DataTools.dbPathTables(a, p) : DataTools.dbTables(a, p);
                    } else if (cmd.startsWith("dbsql:")) {
                        String rest = cmd.substring(6).trim();
                        int bar = rest.indexOf('|');
                        out = bar <= 0 ? "{\"ok\":false,\"error\":\"use dbsql:<db>|<sql>\"}"
                                : DataTools.dbQuerySql(a, rest.substring(0, bar).trim(), rest.substring(bar + 1), 50);
                    } else if (cmd.startsWith("classcode:")) {
                        String[] pp = cmd.substring(10).trim().split("\\|");
                        boolean sm = pp.length > 2 && "smali".equalsIgnoreCase(pp[2].trim());
                        out = pp.length < 2 ? "{\"ok\":false,\"error\":\"use classcode:pkg|classe|java|smali\"}"
                                : ClassXlat.translate(a, pp[0].trim(), "", pp[1].trim(), sm);
                    } else if (cmd.startsWith("webresearch:")) {
                        out = Research.research(a, cmd.substring(12).trim());
                    } else if (cmd.startsWith("webfetch:") || cmd.startsWith("webread:")) {
                        out = Research.fetch(a, cmd.substring(cmd.indexOf(':') + 1).trim());
                    } else if ("webdocs".equals(cmd)) {
                        out = Research.listDocs(a);
                    } else if (cmd.startsWith("webdoc:")) {
                        out = Research.getDoc(a, cmd.substring(7).trim());
                    } else if (cmd.startsWith("webdocdel:")) {
                        out = Research.delDoc(a, cmd.substring(10).trim());
                    } else if ("optim".equals(cmd) || "optimstatus".equals(cmd)) {
                        out = Optim.status(a);
                    } else if (cmd.startsWith("optimapply:")) {
                        out = Optim.apply(a, cmd.substring(11).trim());
                    } else if ("optimclean".equals(cmd)) {
                        out = Optim.clean(a);
                    } else if ("codeopt".equals(cmd) || "codeoptstatus".equals(cmd)) {
                        out = CodeOpt.status(a, "");
                    } else if (cmd.startsWith("codeoptstatus:")) {
                        out = CodeOpt.status(a, cmd.substring(14).trim());
                    } else if ("codeoptplan".equals(cmd)) {
                        out = CodeOpt.plan(a);
                    } else if (cmd.startsWith("codeoptcompile:")) {
                        String rest = cmd.substring(15).trim();
                        int sep = rest.indexOf(':');
                        out = sep <= 0 ? "{\"ok\":false,\"error\":\"use codeoptcompile:pkg:mode\"}"
                                : CodeOpt.compile(a, rest.substring(0, sep).trim(), rest.substring(sep + 1).trim());
                    } else if (cmd.startsWith("codeoptreset:")) {
                        out = CodeOpt.reset(a, cmd.substring(13).trim());
                    } else if (cmd.startsWith("codeoptbase:")) {
                        out = CodeOpt.baseline(a, cmd.substring(12).trim());
                    } else if (cmd.startsWith("codeoptmany:")) {
                        String rest = cmd.substring(12).trim();
                        int sep = rest.lastIndexOf(':');
                        out = sep <= 0 ? "{\"ok\":false,\"error\":\"use codeoptmany:pkg1,pkg2:mode\"}"
                                : CodeOpt.compileMany(a, rest.substring(0, sep).trim(), rest.substring(sep + 1).trim());
                    } else if ("codeoptbg".equals(cmd)) {
                        out = CodeOpt.bgJob(a);
                    } else if ("memregions".equals(cmd)) {
                        out = MemScan.regions();
                    } else if (cmd.startsWith("memscan:")) {
                        String[] pp = cmd.substring(8).trim().split(":");
                        out = pp.length < 2 ? "{\"ok\":false,\"error\":\"use memscan:type:value[:region]\"}"
                                : MemScan.scan(pp[0], pp[1], pp.length > 2 ? pp[2] : "default");
                    } else if (cmd.startsWith("memfilter:")) {
                        String rest = cmd.substring(10).trim();
                        int sep = rest.indexOf(':');
                        out = sep <= 0 ? "{\"ok\":false,\"error\":\"use memfilter:op:value\"}"
                                : MemScan.filter(rest.substring(0, sep), rest.substring(sep + 1));
                    } else if ("memlist".equals(cmd)) {
                        out = MemScan.list("0", "100");
                    } else if (cmd.startsWith("memlist:")) {
                        String[] pp = cmd.substring(8).trim().split(":");
                        out = MemScan.list(pp[0], pp.length > 1 ? pp[1] : "100");
                    } else if (cmd.startsWith("memwrite:")) {
                        String rest = cmd.substring(9).trim();
                        int sep = rest.indexOf(':');
                        out = sep <= 0 ? "{\"ok\":false,\"error\":\"use memwrite:addr:value\"}"
                                : MemScan.write(rest.substring(0, sep), rest.substring(sep + 1));
                    } else if ("memtest".equals(cmd)) {
                        out = memtest();
                    } else if (cmd.startsWith("memfollow:")) {
                        String[] pp = cmd.substring(10).trim().split(":");
                        String offs = "";
                        for (int i = 1; i < pp.length; i++) { if (i > 1) offs += ","; offs += pp[i]; }
                        out = pp.length < 1 || pp[0].length() == 0
                                ? "{\"ok\":false,\"error\":\"use memfollow:base[:off1:off2...]\"}"
                                : MemScan.follow(pp[0], offs);
                    } else if ("memreset".equals(cmd)) {
                        out = MemScan.reset();
                    } else if (cmd.startsWith("memfreeze:")) {
                        out = MemScan.freeze(cmd.substring(10).trim());
                    } else if (cmd.startsWith("memunfreeze:")) {
                        out = MemScan.unfreeze(cmd.substring(12).trim());
                    } else if ("memunfreezeall".equals(cmd)) {
                        out = MemScan.unfreezeAll();
                    } else if ("memfrozen".equals(cmd)) {
                        out = MemScan.frozen();
                    } else if (cmd.startsWith("memscanall:")) {
                        String[] pp = cmd.substring(11).trim().split(":");
                        out = pp.length < 1 || pp[0].length() == 0
                                ? "{\"ok\":false,\"error\":\"use memscanall:type[:region[:max]]\"}"
                                : MemScan.scanAll(pp[0], pp.length > 1 ? pp[1] : "default", pp.length > 2 ? pp[2] : "");
                    } else if (cmd.startsWith("memgroup:")) {
                        String[] pp = cmd.substring(9).trim().split(":", 3);
                        out = pp.length < 2
                                ? "{\"ok\":false,\"error\":\"use memgroup:type:v1,v2,*[:region]\"}"
                                : MemScan.scanGroup(pp[0], pp[1], pp.length > 2 ? pp[2] : "default");
                    } else if (cmd.startsWith("memxor:")) {
                        String[] pp = cmd.substring(7).trim().split(":");
                        out = pp.length < 2
                                ? "{\"ok\":false,\"error\":\"use memxor:type:value[:region]\"}"
                                : MemScan.scanXor(pp[0], pp[1], pp.length > 2 ? pp[2] : "default");
                    } else if (cmd.startsWith("memptrchain:")) {
                        String[] pp = cmd.substring(12).trim().split(":");
                        out = pp.length < 1 || pp[0].length() == 0
                                ? "{\"ok\":false,\"error\":\"use memptrchain:addr[:depth[:range[:region]]]\"}"
                                : MemScan.pointerChain(pp[0], pp.length > 1 ? pp[1] : "",
                                        pp.length > 2 ? pp[2] : "", pp.length > 3 ? pp[3] : "all");
                    } else if ("memdumpdex".equals(cmd) || cmd.startsWith("memdumpdex:")) {
                        // uso: memdumpdex[:dir[:maxMb[:onlyheap]]] ou memdumpdex:onlyheap[:dir[:maxMb]]
                        String rest = cmd.length() > 11 ? cmd.substring(11).trim() : "";
                        String[] pp = rest.length() == 0 ? new String[0] : rest.split(":");
                        boolean onlyHeap = false;
                        java.util.List<String> dargs = new java.util.ArrayList<String>();
                        for (int pi = 0; pi < pp.length; pi++) {
                            String tk = pp[pi].trim();
                            if ("onlyheap".equalsIgnoreCase(tk) || "heap".equalsIgnoreCase(tk)
                                    || "java".equalsIgnoreCase(tk)) onlyHeap = true;
                            else dargs.add(tk);
                        }
                        String dir = dargs.size() > 0 && dargs.get(0).length() > 0
                                ? dargs.get(0) : new java.io.File(a.getFilesDir(), "dexdump").getAbsolutePath();
                        out = MemScan.dumpDex(dir, dargs.size() > 1 ? dargs.get(1) : "", onlyHeap);
                    } else if ("memtestdex".equals(cmd)) {
                        out = memtestDex(a);
                    } else if ("dexcaptest".equals(cmd)) {
                        out = dexCaptureTest(a);
                    } else if ("dexcapstatus".equals(cmd)) {
                        out = DexCapture.statusJson(new java.io.File(a.getFilesDir(), "dexdump"));
                    } else if ("dexcapactive".equals(cmd)) {
                        out = DexCapture.activeCallDir(a.getClassLoader(),
                                new java.io.File(a.getFilesDir(), "dexdump")).toString();
                    } else if ("pixnotify".equals(cmd)) {
                        out = PixNotifyService.statusJson(a);
                    } else if ("pixparsetest".equals(cmd)) {
                        out = PixNotifyService.selfTest();
                    } else if (cmd.startsWith("memptr:")) {
                        String[] pp = cmd.substring(7).trim().split(":");
                        out = pp.length < 1 || pp[0].length() == 0
                                ? "{\"ok\":false,\"error\":\"use memptr:addr[:range[:region]]\"}"
                                : MemScan.scanPointer(pp[0], pp.length > 1 ? pp[1] : "0",
                                        pp.length > 2 ? pp[2] : "all");
                    } else if ("termuxinfo".equals(cmd)) {
                        out = Termux.info();
                    } else if ("termuxopen".equals(cmd)) {
                        out = Termux.open();
                    } else if (cmd.startsWith("termuxroot:")) {
                        out = Termux.run(a, cmd.substring(11).trim(), "root");
                    } else if (cmd.startsWith("termux:")) {
                        out = Termux.run(a, cmd.substring(7).trim(), "termux");
                    } else if ("termsesslist".equals(cmd)) {
                        out = TermuxSession.list();
                    } else if ("termsessstopall".equals(cmd)) {
                        out = TermuxSession.stopAll();
                    } else if (cmd.startsWith("termsessstart:")) {
                        String rest = cmd.substring(14).trim();
                        int sep = rest.indexOf(':');
                        String smode = sep > 0 ? rest.substring(0, sep) : rest;
                        int cols = 80, rows = 24;
                        if (sep > 0) {
                            String[] pp = rest.substring(sep + 1).split(":");
                            if (pp.length > 0) cols = parseIntSafe(pp[0]);
                            if (pp.length > 1) rows = parseIntSafe(pp[1]);
                        }
                        out = TermuxSession.start(smode, cols <= 0 ? 80 : cols, rows <= 0 ? 24 : rows, "cli");
                    } else if (cmd.equals("termsessresizetest") || cmd.startsWith("termsessresizetest:")) {
                        out = TermuxSession.testResize(cmd.indexOf(':') > 0 ? cmd.substring(cmd.indexOf(':') + 1) : "termux");
                    } else if (cmd.startsWith("termsesstest:")) {
                        out = TermuxSession.testCycle(cmd.substring(13).trim());
                    } else if (cmd.startsWith("termsessrun:")) {
                        String rest = cmd.substring(12).trim();
                        int sep = rest.indexOf(':');
                        out = sep <= 0 ? "{\"ok\":false,\"error\":\"use termsessrun:id:cmd\"}"
                                : TermuxSession.send(rest.substring(0, sep).trim(), rest.substring(sep + 1) + "\r");
                    } else if (cmd.startsWith("termsesssend:")) {
                        String rest = cmd.substring(13).trim();
                        int sep = rest.indexOf(':');
                        out = sep <= 0 ? "{\"ok\":false,\"error\":\"use termsesssend:id:texto\"}"
                                : TermuxSession.send(rest.substring(0, sep).trim(), rest.substring(sep + 1));
                    } else if (cmd.startsWith("termsessread:")) {
                        String rest = cmd.substring(13).trim();
                        int sep = rest.indexOf(':');
                        String sid = sep > 0 ? rest.substring(0, sep).trim() : rest;
                        long since = 0;
                        if (sep > 0) try { since = Long.parseLong(rest.substring(sep + 1).trim()); } catch (Throwable ignored) {}
                        out = TermuxSession.read(sid, since);
                    } else if (cmd.startsWith("termsessresize:")) {
                        String rest = cmd.substring(15).trim();
                        String[] pp = rest.split(":");
                        out = pp.length >= 3
                                ? TermuxSession.resize(pp[0].trim(), parseIntSafe(pp[1]), parseIntSafe(pp[2]))
                                : "{\"ok\":false,\"error\":\"use termsessresize:id:cols:rows\"}";
                    } else if (cmd.startsWith("termsessstop:")) {
                        out = TermuxSession.stop(cmd.substring(13).trim());
                    } else if ("termpkgs".equals(cmd)) {
                        out = Termux.pkgs();
                    } else if ("termtools".equals(cmd)) {
                        out = Termux.tools();
                    } else if (cmd.startsWith("termtoolread:")) {
                        out = Termux.toolRead(cmd.substring(13).trim());
                    } else if ("wonder".equals(cmd) || cmd.startsWith("wonder:")) {
                        boolean rf = cmd.endsWith(":refresh");
                        String cd = a == null ? "" : a.getCacheDir().getAbsolutePath();
                        out = Wonder.summary(cd, rf);
                    } else if (cmd.startsWith("wonderread:")) {
                        out = Wonder.read(cmd.substring(11).trim(), 0);
                    } else if (cmd.startsWith("wondersearch:")) {
                        out = Wonder.search(cmd.substring(13));
                    } else if (cmd.startsWith("wondermine:")) {
                        out = Wonder.mine(cmd.substring(11));
                    } else if ("weblist".equals(cmd) || "web".equals(cmd)) {
                        out = WebDom.list(a);
                    } else if (cmd.startsWith("webkids:")) {
                        String rest = cmd.substring(8).trim();
                        int sep = rest.indexOf(':');
                        out = sep <= 0 ? "{\"ok\":false,\"error\":\"use webkids:vid:path\"}"
                                : WebDom.children(a, parseIntSafe(rest.substring(0, sep)), rest.substring(sep + 1));
                    } else if (cmd.startsWith("webnode:")) {
                        String rest = cmd.substring(8).trim();
                        int sep = rest.indexOf(':');
                        out = sep <= 0 ? "{\"ok\":false,\"error\":\"use webnode:vid:path\"}"
                                : WebDom.node(a, parseIntSafe(rest.substring(0, sep)), rest.substring(sep + 1));
                    } else if (cmd.startsWith("websearch:")) {
                        String rest = cmd.substring(10).trim();
                        int sep = rest.indexOf(':');
                        out = sep <= 0 ? "{\"ok\":false,\"error\":\"use websearch:vid:query\"}"
                                : WebDom.search(a, parseIntSafe(rest.substring(0, sep)), rest.substring(sep + 1));
                    } else if (cmd.startsWith("webact:")) {
                        String rest = cmd.substring(7).trim();
                        int s1 = rest.indexOf(':');
                        int s2 = s1 > 0 ? rest.indexOf(':', s1 + 1) : -1;
                        int s3 = s2 > 0 ? rest.indexOf(':', s2 + 1) : -1;
                        out = s2 <= 0 ? "{\"ok\":false,\"error\":\"use webact:vid:path:action[:value]\"}"
                                : WebDom.action(a, parseIntSafe(rest.substring(0, s1)), rest.substring(s1 + 1, s2),
                                rest.substring(s2 + 1, s3 > 0 ? s3 : rest.length()),
                                s3 > 0 ? rest.substring(s3 + 1) : "");
                    } else if (cmd.startsWith("webeval:")) {
                        String rest = cmd.substring(8).trim();
                        int sep = rest.indexOf(':');
                        out = sep <= 0 ? "{\"ok\":false,\"error\":\"use webeval:vid:code\"}"
                                : WebDom.eval(a, parseIntSafe(rest.substring(0, sep)), rest.substring(sep + 1));
                    } else if ("mods".equals(cmd) || cmd.startsWith("mods:")) {
                        out = Mods.list(a);
                    } else if (cmd.startsWith("modsimport:") || cmd.startsWith("modssave:")) {
                        boolean isSave = cmd.startsWith("modssave:");
                        String b64 = cmd.substring(isSave ? 9 : 11).trim();
                        try {
                            String json = new String(android.util.Base64.decode(b64, android.util.Base64.DEFAULT), "UTF-8");
                            out = isSave ? Mods.save(a, json) : Mods.importText(a, json);
                        } catch (Throwable t) {
                            out = "{\"ok\":false,\"error\":\"base64/json inválido: " + String.valueOf(t).replace("\"", "'") + "\"}";
                        }
                    } else if (cmd.startsWith("modsapply:")) {
                        out = Mods.applyPkg(a, cmd.substring(10).trim());
                    } else if (cmd.startsWith("dexfindmany:")) {
                        String rest = cmd.substring(12).trim();
                        int sep = rest.indexOf(':');
                        if (sep <= 0) out = "{\"ok\":false,\"error\":\"use dexfindmany:pkg:a1||a2\"}";
                        else out = DexFind.findManyPkg(a, rest.substring(0, sep).trim(), rest.substring(sep + 1).trim(), false);
                    } else if (cmd.startsWith("dexfind:")) {
                        String rest = cmd.substring(8).trim();
                        int sep = rest.indexOf(':');
                        if (sep <= 0) out = "{\"ok\":false,\"error\":\"use dexfind:pkg:anchor\"}";
                        else out = DexFind.findPkg(a, rest.substring(0, sep).trim(), rest.substring(sep + 1).trim(), false);
                    } else if (cmd.startsWith("modrestart:")) {
                        out = Mods.restartApp(a, cmd.substring(11).trim());
                    } else if (cmd.startsWith("modtoggle:")) {
                        String rest = cmd.substring(10).trim();
                        int sep = rest.lastIndexOf(':');
                        if (sep <= 0) out = "{\"ok\":false,\"error\":\"use modtoggle:id:0|1\"}";
                        else {
                            String on = rest.substring(sep + 1).trim();
                            out = Mods.toggle(a, rest.substring(0, sep).trim(), "1".equals(on) || "true".equalsIgnoreCase(on));
                        }
                    } else {
                        out = "{\"ok\":false,\"error\":\"comando desconhecido: " + cmd.replace("\"", "'") + "\"}";
                    }
                } catch (Throwable t) {
                    out = "{\"ok\":false,\"error\":\"" + String.valueOf(t).replace("\"", "'") + "\"}";
                }
                writeOut(a, cmd, out);
                Log.i(TAG, "cmd=" + cmd + " bytes=" + (out == null ? 0 : out.length()));
            }
        }, "anon-cli").start();
    }

    // carrega o classes.dex do proprio apk num byte[] (fica no heap java) e confirma
    // que o dump em memoria acha e grava o dex.
    private static volatile byte[] sHeldDex;
    private static String memtestDex(Activity a) {
        org.json.JSONObject root = new org.json.JSONObject();
        try {
            String apk = a.getApplicationInfo().sourceDir;
            java.util.zip.ZipFile zf = new java.util.zip.ZipFile(apk);
            byte[] dex = null;
            try {
                java.util.zip.ZipEntry e = zf.getEntry("classes.dex");
                if (e != null) {
                    java.io.InputStream in = zf.getInputStream(e);
                    java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
                    byte[] b = new byte[65536];
                    int n;
                    while ((n = in.read(b)) > 0) bo.write(b, 0, n);
                    in.close();
                    dex = bo.toByteArray();
                }
            } finally { zf.close(); }
            if (dex == null) return "{\"ok\":false,\"error\":\"sem classes.dex\"}";
            sHeldDex = dex;
            root.put("held", dex.length);
            org.json.JSONObject r = new org.json.JSONObject(
                    MemScan.dumpDex(new java.io.File(a.getFilesDir(), "dexdump").getAbsolutePath(), ""));
            root.put("ok", r.optBoolean("ok"));
            root.put("count", r.optInt("count"));
            root.put("scannedMb", r.optLong("scannedMb"));
            root.put("regions", r.optLong("regions"));
            root.put("readFails", r.optLong("readFails"));
            root.put("magicHits", r.optLong("magicHits"));
            root.put("badHdr", r.optLong("badHdr"));
            root.put("ms", r.optLong("ms"));
            root.put("files", r.optJSONArray("files"));
            sHeldDex = null;
            return root.toString();
        } catch (Throwable t) {
            return "{\"ok\":false,\"error\":\"" + String.valueOf(t).replace("\"", "'") + "\"}";
        }
    }

    // autoteste do DexCapture: le o classes.dex do proprio apk, salva 2x (dedupe) e
    // faz active call das classes no ClassLoader atual
    private static String dexCaptureTest(Activity a) {
        org.json.JSONObject root = new org.json.JSONObject();
        try {
            String apk = a.getApplicationInfo().sourceDir;
            java.util.zip.ZipFile zf = new java.util.zip.ZipFile(apk);
            byte[] dex = null;
            try {
                java.util.zip.ZipEntry e = zf.getEntry("classes.dex");
                if (e != null) {
                    java.io.InputStream in = zf.getInputStream(e);
                    java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
                    byte[] b = new byte[65536];
                    int n;
                    while ((n = in.read(b)) > 0) bo.write(b, 0, n);
                    in.close();
                    dex = bo.toByteArray();
                }
            } finally { zf.close(); }
            if (dex == null) return "{\"ok\":false,\"error\":\"sem classes.dex\"}";
            String dir = new java.io.File(a.getFilesDir(), "dexdump").getAbsolutePath();
            org.json.JSONObject r1 = DexCapture.saveBytes(dir, dex, "selftest");
            org.json.JSONObject r2 = DexCapture.saveBytes(dir, dex, "selftest");
            org.json.JSONObject act = DexCapture.activeCall(a.getClassLoader(), dex);
            root.put("ok", r1.optBoolean("ok") && r2.optBoolean("ok") && r2.optBoolean("dedup", false)
                    && act.optBoolean("ok"));
            root.put("dir", dir);
            root.put("dexSize", dex.length);
            root.put("first", r1);
            root.put("second", r2);
            root.put("active", act);
            return root.toString();
        } catch (Throwable t) {
            return "{\"ok\":false,\"error\":\"" + String.valueOf(t).replace("\"", "'") + "\"}";
        }
    }

    private static void writeOut(Activity a, String cmd, String out) {
        FileOutputStream fos = null;
        try {
            File f = new File(a.getFilesDir(), "cli.out");
            fos = new FileOutputStream(f);
            fos.write((out == null ? "" : out).getBytes("UTF-8"));
            fos.flush();
        } catch (Throwable ignored) {
        } finally {
            if (fos != null) try { fos.close(); } catch (Throwable ignored) {}
        }
    }
}
