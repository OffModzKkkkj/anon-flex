// [MAHI68] JsonHooks — declarative JSON hook rules (SimpleHook/HookNext style).
// Rules live in: <app data>/files/flex-rules.json (editable in the overlay)
// and/or /data/local/tmp/anon-flex-rules.json (world-readable root drop).
package com.anon.flex;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

final class JsonHooks {
    private JsonHooks() {}

    static final String GLOBAL_RULES = "/data/local/tmp/anon-flex-rules.json";
    private static final String TAG = "AnonFlex/Rules";
    private static final int MAX_RECENT = 80;
    private static volatile String sDataDir = null;
    private static final List<RuleState> sStates = Collections.synchronizedList(new ArrayList<RuleState>());
    private static final List<String> sRecent = Collections.synchronizedList(new ArrayList<String>());
    private static final List<PrefState> sPrefs = Collections.synchronizedList(new ArrayList<PrefState>());
    private static volatile boolean sAppOnCreateHooked = false;
    private static volatile boolean sPrefGetterHooked = false;
    private static final ThreadLocal<Boolean> sInPrefHook = new ThreadLocal<Boolean>();
    private static final Random sRng = new Random();

    static final class Action {
        boolean log = false;
        boolean block = false;
        boolean blockObj = false;
        String returnValue = null;
        JSONObject returnRandom = null;
        Map<Integer, String> setArgs = null;
        String setFieldName = null;
        String setFieldValue = null;
        String callClass = null;
        String callMethod = null;
        String hidePath = null;
        int onlyUidArg = -1;
        String glassMode = null;
        JSONObject glassArgs = null;
        String cloakMode = null;
        JSONObject cloakArgs = null;
        String termuxCommand = null;
        String termuxMode = "termux";

        boolean isEmpty() {
            return !log && !block && !blockObj && returnValue == null && returnRandom == null
                    && (setArgs == null || setArgs.isEmpty()) && setFieldName == null
                    && callClass == null && hidePath == null && onlyUidArg < 0 && glassMode == null && cloakMode == null && termuxCommand == null;
        }
    }

    static final class PrefState {
        String pkg = "";
        String name = "";
        String key = "";
        String kind = "string";
        String value = "";
        String source = "";
        volatile boolean applied = false;
        volatile String error = "";
    }

    static final class RuleState {
        String cls = "";
        String method = "";
        String mod = "";
        String params = "*";
        String beforeText = "";
        String afterText = "";
        String error = "";
        int hooked = 0;
        final AtomicInteger hits = new AtomicInteger(0);
        volatile String last = "";
        final Map<String, Object[]> randCache = new HashMap<String, Object[]>();

        synchronized String randomValue(JSONObject spec, String fallback) {
            try {
                String charset = spec.optString("random", "abcdefghijklmnopqrstuvwxyz0123456789");
                int length = spec.optInt("length", 16);
                if (length < 1) length = 1;
                if (length > 256) length = 256;
                String key = spec.optString("key", "default");
                int update = spec.optInt("updateTime", -1);
                String def = spec.has("defaultValue") ? spec.optString("defaultValue", fallback) : fallback;
                long now = System.currentTimeMillis();
                Object[] ent = randCache.get(key);
                if (ent != null && update > 0) {
                    String cached = (String) ent[0];
                    long ts = ((Long) ent[1]).longValue();
                    if ((now - ts) / 1000L < update) return cached;
                }
                StringBuilder sb = new StringBuilder(length);
                for (int i = 0; i < length; i++) {
                    sb.append(charset.charAt(sRng.nextInt(charset.length())));
                }
                String val = sb.toString();
                if (update != 0) randCache.put(key, new Object[]{val, Long.valueOf(now)});
                return def != null && def.length() > 0 && val == null ? def : val;
            } catch (Throwable t) {
                return fallback;
            }
        }
    }

    private static volatile String sApkPath = null;
    private static volatile String sPkg = "";
    private static final Map<String, List<DexFind.Match>> sFindCache = new HashMap<String, List<DexFind.Match>>();

    static String apkPath() {
        return sApkPath;
    }

    static void apply(String pkg, String dataDir, ClassLoader cl) {
        apply(pkg, dataDir, null, cl);
    }

    static void apply(String pkg, String dataDir, String apkPath, ClassLoader cl) {
        sDataDir = dataDir;
        if (pkg != null) sPkg = pkg;
        if (apkPath != null && apkPath.length() > 0) sApkPath = apkPath;
        if (cl == null) return;
        try {
            String own = null;
            String mods = null;
            String global = null;
            if (dataDir != null) {
                own = readFile(new File(dataDir, "files/flex-rules.json"));
                mods = readFile(new File(dataDir, "files/flex-mods.json"));
            }
            File gf = new File(GLOBAL_RULES);
            if (gf.isFile() && gf.canRead()) global = readFile(gf);
            if (own != null && own.trim().length() > 0) {
                parseAndHook(own, cl, "own", pkg);
                parsePrefs(own, pkg, "own");
            }
            if (mods != null && mods.trim().length() > 0) {
                parseAndHook(mods, cl, "mod", pkg);
                parsePrefs(mods, pkg, "mod");
            }
            if (global != null && global.trim().length() > 0) {
                parseAndHook(global, cl, "global", pkg);
                parsePrefs(global, pkg, "global");
            }
            hookAppOnCreate(cl, pkg);
            hookPrefGetter(cl, pkg);
        } catch (Throwable t) {
            addRecent("load", "error", String.valueOf(t));
        }
    }

    private static boolean pkgMatches(JSONObject o, String pkg) {
        if (o == null || !o.has("pkg")) return true;
        Object pv = o.opt("pkg");
        if (pv == null || pv == JSONObject.NULL) return true;
        if (pv instanceof JSONArray) {
            JSONArray pa = (JSONArray) pv;
            for (int i = 0; i < pa.length(); i++) {
                if (pkg != null && pkg.equals(pa.optString(i))) return true;
            }
            return false;
        }
        String want = String.valueOf(pv).trim();
        if (want.length() == 0) return true;
        return pkg != null && want.equals(pkg);
    }

    private static void parsePrefs(String text, String pkg, String source) {
        try {
            JSONObject root = new JSONObject(text);
            JSONArray prefs = root.optJSONArray("prefs");
            if (prefs == null) return;
            for (int i = 0; i < prefs.length(); i++) {
                JSONObject r = prefs.optJSONObject(i);
                if (r == null) continue;
                if (!pkgMatches(r, pkg)) continue;
                PrefState st = new PrefState();
                st.pkg = pkg == null ? "" : pkg;
                st.name = r.optString("name", "");
                st.key = r.optString("key", "");
                st.kind = r.optString("kind", "string");
                st.value = r.optString("value", "");
                st.source = source;
                if (st.name.length() == 0 || st.key.length() == 0) continue;
                sPrefs.add(st);
            }
        } catch (Throwable t) {
            addRecent("prefs", "parse", String.valueOf(t));
        }
    }

    private static void hookAppOnCreate(final ClassLoader cl, final String pkg) {
        if (sAppOnCreateHooked || sPrefs.isEmpty()) return;
        sAppOnCreateHooked = true;
        try {
            XposedHelpers.findAndHookMethod(android.app.Application.class, "onCreate", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        if (param.thisObject instanceof Context) {
                            applyPrefs((Context) param.thisObject, pkg);
                        }
                    } catch (Throwable t) {
                        addRecent("prefs", "apply", String.valueOf(t));
                    }
                }
            });
        } catch (Throwable t) {
            sAppOnCreateHooked = false;
            addRecent("prefs", "hook", String.valueOf(t));
        }
    }

    private static void applyPrefs(Context ctx, String pkg) {
        if (ctx == null) return;
        List<PrefState> copy;
        synchronized (sPrefs) {
            copy = new ArrayList<PrefState>(sPrefs);
        }
        for (PrefState st : copy) {
            if (pkg != null && st.pkg.length() > 0 && !st.pkg.equals(pkg)) continue;
            if ("*".equals(st.name)) continue; // auto: aplicado no hook de getSharedPreferences
            try {
                SharedPreferences sp = ctx.getSharedPreferences(st.name, Context.MODE_PRIVATE);
                SharedPreferences.Editor ed = sp.edit();
                String kind = st.kind == null ? "string" : st.kind;
                String val = st.value == null ? "" : st.value;
                if ("remove".equals(kind)) {
                    ed.remove(st.key);
                } else if ("bool".equals(kind) || "boolean".equals(kind)) {
                    ed.putBoolean(st.key, "true".equalsIgnoreCase(val.trim()) || "1".equals(val.trim()));
                } else if ("int".equals(kind)) {
                    ed.putInt(st.key, Integer.parseInt(val.trim()));
                } else if ("long".equals(kind)) {
                    ed.putLong(st.key, Long.parseLong(val.trim()));
                } else if ("float".equals(kind)) {
                    ed.putFloat(st.key, Float.parseFloat(val.trim()));
                } else {
                    ed.putString(st.key, val);
                }
                boolean ok = ed.commit();
                st.applied = ok;
                addRecent("pref:" + st.name, st.key, ok ? (kind + "=" + val) : "commit failed");
            } catch (Throwable t) {
                st.error = String.valueOf(t);
                addRecent("pref:" + st.name, st.key, "error " + t);
            }
        }
    }

    private static boolean hasAutoPrefs(String pkg) {
        synchronized (sPrefs) {
            for (PrefState st : sPrefs) {
                if (!"*".equals(st.name)) continue;
                if (pkg != null && st.pkg.length() > 0 && !st.pkg.equals(pkg)) continue;
                return true;
            }
        }
        return false;
    }

    // hook em ContextImpl.getSharedPreferences: injeta prefs com name="*" no arquivo que o app abrir
    private static void hookPrefGetter(ClassLoader cl, final String pkg) {
        if (sPrefGetterHooked || !hasAutoPrefs(pkg)) return;
        sPrefGetterHooked = true;
        try {
            XposedHelpers.findAndHookMethod("android.app.ContextImpl", cl, "getSharedPreferences",
                    String.class, int.class, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (Boolean.TRUE.equals(sInPrefHook.get())) return;
                    try {
                        Object res = param.getResult();
                        if (!(res instanceof SharedPreferences)) return;
                        String reqName = (param.args != null && param.args.length > 0 && param.args[0] instanceof String)
                                ? (String) param.args[0] : "";
                        if ("*".equals(reqName) || isIgnoredPrefsName(reqName)) return;
                        if (!callerIsApp(pkg)) return; // só injeta quando quem chama getSharedPreferences é o próprio app
                        sInPrefHook.set(Boolean.TRUE);
                        try {
                            applyAutoPrefs((SharedPreferences) res, pkg, reqName);
                        } finally {
                            sInPrefHook.remove();
                        }
                    } catch (Throwable t) {
                        addRecent("prefs", "auto", String.valueOf(t));
                    }
                }
            });
        } catch (Throwable t) {
            sPrefGetterHooked = false;
            addRecent("prefs", "hook", String.valueOf(t));
        }
    }

    // o app alvo precisa estar na pilha: chamadas de framework/MediaTek/WebView não recebem as flags
    private static boolean callerIsApp(String pkg) {
        if (pkg == null || pkg.length() == 0) return true;
        try {
            StackTraceElement[] st = Thread.currentThread().getStackTrace();
            String prefix = pkg + ".";
            for (int i = 2; i < st.length && i < 48; i++) {
                String cn = st[i].getClassName();
                if (cn != null && cn.startsWith(prefix)) return true;
            }
        } catch (Throwable ignored) {}
        return false;
    }

    // evita injetar flags em prefs internas de WebView/Chromium/GMS
    private static boolean isIgnoredPrefsName(String name) {
        if (name == null) return true;
        String low = name.toLowerCase(java.util.Locale.US);
        return low.startsWith("webview") || low.startsWith("chromium") || low.startsWith("aw")
                || low.startsWith("com.google.") || low.startsWith("com.android.")
                || low.startsWith("firebase") || low.startsWith("play_") || low.startsWith("gms_")
                || low.startsWith("androidx.") || low.startsWith("android.support.");
    }

    private static Object desiredValue(PrefState st) {
        String kind = st.kind == null ? "string" : st.kind;
        String val = st.value == null ? "" : st.value;
        if ("remove".equals(kind)) return null;
        if ("bool".equals(kind) || "boolean".equals(kind)) {
            return Boolean.valueOf("true".equalsIgnoreCase(val.trim()) || "1".equals(val.trim()));
        }
        if ("int".equals(kind)) return Integer.valueOf(Integer.parseInt(val.trim()));
        if ("long".equals(kind)) return Long.valueOf(Long.parseLong(val.trim()));
        if ("float".equals(kind)) return Float.valueOf(Float.parseFloat(val.trim()));
        return val;
    }

    private static void putPref(SharedPreferences.Editor ed, PrefState st, Object desired) {
        String kind = st.kind == null ? "string" : st.kind;
        if ("remove".equals(kind)) {
            ed.remove(st.key);
        } else if (desired instanceof Boolean) {
            ed.putBoolean(st.key, ((Boolean) desired).booleanValue());
        } else if (desired instanceof Integer) {
            ed.putInt(st.key, ((Integer) desired).intValue());
        } else if (desired instanceof Long) {
            ed.putLong(st.key, ((Long) desired).longValue());
        } else if (desired instanceof Float) {
            ed.putFloat(st.key, ((Float) desired).floatValue());
        } else {
            ed.putString(st.key, desired == null ? "" : String.valueOf(desired));
        }
    }

    // aplica as regras auto em qualquer SharedPreferences aberta pelo app (só grava se o valor mudou)
    private static boolean sameType(Object a, Object b) {
        if (a == null || b == null) return false;
        if (a instanceof Boolean && b instanceof Boolean) return true;
        if (a instanceof Integer && b instanceof Integer) return true;
        if (a instanceof Long && b instanceof Long) return true;
        if (a instanceof Float && b instanceof Float) return true;
        return a instanceof String && b instanceof String;
    }

    private static void applyAutoPrefs(SharedPreferences sp, String pkg, String reqName) {
        List<PrefState> copy;
        synchronized (sPrefs) {
            copy = new ArrayList<PrefState>(sPrefs);
        }
        Map<String, ?> all = null;
        for (PrefState st : copy) {
            if (!"*".equals(st.name)) continue;
            if (pkg != null && st.pkg.length() > 0 && !st.pkg.equals(pkg)) continue;
            try {
                if (all == null) all = sp.getAll();
                String kind = st.kind == null ? "string" : st.kind;
                Object desired = desiredValue(st);
                Object cur = all.get(st.key);
                if ("remove".equals(kind)) {
                    if (!all.containsKey(st.key)) { st.applied = true; continue; }
                } else if (desired != null && desired.equals(cur)) {
                    st.applied = true;
                    continue;
                } else if (desired != null && cur != null && !sameType(cur, desired)) {
                    // chave já existe com outro tipo nesse prefs: não sobrescreve (evita ClassCastException no app)
                    addRecent("pref-auto:" + reqName, st.key, "ignorado (tipo atual " + cur.getClass().getSimpleName() + ")");
                    continue;
                }
                SharedPreferences.Editor ed = sp.edit();
                putPref(ed, st, desired);
                ed.apply(); // memória atualiza na hora; disco em background (sem ANR)
                st.applied = true;
                addRecent("pref-auto:" + reqName, st.key, kind + "=" + st.value);
            } catch (Throwable t) {
                st.error = String.valueOf(t);
                addRecent("pref-auto:" + reqName, st.key, "error " + t);
            }
        }
    }

    private static String readFile(File f) {
        if (f == null || !f.isFile() || !f.canRead()) return null;
        FileInputStream in = null;
        try {
            if (f.length() > 1048576L) return null;
            in = new FileInputStream(f);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            return new String(bos.toByteArray(), "UTF-8");
        } catch (Throwable t) {
            return null;
        } finally {
            try {
                if (in != null) in.close();
            } catch (Throwable ignored) {}
        }
    }

    private static void parseAndHook(String text, ClassLoader cl, String source, String pkg) {
        JSONArray rules;
        try {
            JSONObject root = new JSONObject(text);
            rules = root.optJSONArray("rules");
            if (rules == null) return;
        } catch (Throwable t) {
            RuleState st = new RuleState();
            st.cls = source;
            st.error = "json parse: " + t;
            sStates.add(st);
            return;
        }
        for (int i = 0; i < rules.length(); i++) {
            JSONObject r = rules.optJSONObject(i);
            if (r == null) continue;
            if (!r.optBoolean("enabled", true)) continue;
            if (!pkgMatches(r, pkg)) continue;
            RuleState st = new RuleState();
            st.cls = r.optString("class", "");
            st.method = r.optString("method", "");
            st.mod = r.optString("mod", "");
            Object pv = r.opt("params");
            if (pv == null || pv == JSONObject.NULL) st.params = "*";
            else if (pv instanceof JSONArray) {
                JSONArray pa = (JSONArray) pv;
                StringBuilder sb = new StringBuilder();
                for (int k = 0; k < pa.length(); k++) {
                    if (sb.length() > 0) sb.append(',');
                    sb.append(pa.optString(k));
                }
                st.params = sb.toString();
            } else st.params = String.valueOf(pv);
            st.beforeText = actionLabel(r.opt("before"));
            st.afterText = actionLabel(r.opt("after"));
            final String jsBefore = r.optString("js", "");
            final String jsAfter = r.optString("jsAfter", "");
            if (jsBefore.length() > 0) st.beforeText = (st.beforeText.length() > 0 ? st.beforeText + " + " : "") + "js(" + jsBefore.length() + "c)";
            if (jsAfter.length() > 0) st.afterText = (st.afterText.length() > 0 ? st.afterText + " + " : "") + "js(" + jsAfter.length() + "c)";
            sStates.add(st);
            try {
                Action before = parseAction(r.opt("before"));
                Action after = parseAction(r.opt("after"));
                JSONObject ruleArgs = r.optJSONObject("args");
                if (ruleArgs != null) {
                    if (before != null && before.glassMode != null && before.glassArgs == null) before.glassArgs = ruleArgs;
                    if (after != null && after.glassMode != null && after.glassArgs == null) after.glassArgs = ruleArgs;
                    if (before != null && before.cloakMode != null && before.cloakArgs == null) before.cloakArgs = ruleArgs;
                    if (after != null && after.cloakMode != null && after.cloakArgs == null) after.cloakArgs = ruleArgs;
                }
                boolean logAll = r.optBoolean("log", false) || jsBefore.length() > 0 || jsAfter.length() > 0;

                // âncora dex: resolve classe/método no APK do app alvo (estilo DexKit)
                String anchor = "";
                boolean exact = false;
                Object fv = r.opt("find");
                if (fv instanceof String) anchor = ((String) fv).trim();
                else if (fv instanceof JSONObject) {
                    JSONObject fo = (JSONObject) fv;
                    anchor = fo.optString("anchor", "").trim();
                    exact = fo.optBoolean("exact", false);
                }
                if (anchor.length() > 0) {
                    st.cls = "find:" + anchor;
                    st.method = "*";
                    String apk = sApkPath;
                    if (apk == null || apk.length() == 0) {
                        st.error = "find: sem apk do app";
                        continue;
                    }
                    List<DexFind.Match> matches = findCached(apk, anchor, exact, 12);
                    if (matches.isEmpty()) {
                        st.error = "find: nada para \"" + anchor + "\"";
                        XposedBridge.log("AnonFlex/Dex: nada para \"" + anchor + "\" em " + pkg);
                        continue;
                    }
                    int hooked = 0;
                    StringBuilder resolved = new StringBuilder();
                    for (int k = 0; k < matches.size(); k++) {
                        DexFind.Match mt = matches.get(k);
                        try {
                            Class<?> c = XposedHelpers.findClass(mt.cls, cl);
                            if (c == null) continue;
                            List<Method> targets = selectMethods(c, mt.method, mt.params);
                            for (int ti = 0; ti < targets.size(); ti++) {
                                if (hookOne(c, targets.get(ti), pkg, before, after, jsBefore, jsAfter, logAll, st)) {
                                    hooked++;
                                    if (resolved.length() < 200) {
                                        if (resolved.length() > 0) resolved.append(' ');
                                        resolved.append(mt.cls).append('#').append(mt.method);
                                    }
                                }
                            }
                        } catch (Throwable t) {
                            st.error = "find hook: " + t;
                        }
                    }
                    st.hooked = hooked;
                    if (hooked > 0) st.last = "dex " + resolved;
                    XposedBridge.log("AnonFlex/Dex: \"" + anchor + "\" -> " + matches.size() + " alvo(s), "
                            + hooked + " hook(s) " + (resolved.length() > 0 ? resolved : ""));
                    continue;
                }

                if (st.cls.length() == 0 || st.method.length() == 0) {
                    st.error = "missing class/method";
                    continue;
                }
                Class<?> clazz = XposedHelpers.findClass(st.cls, cl);
                if (clazz == null) {
                    st.error = "class not found";
                    continue;
                }
                List<Method> targets = selectMethods(clazz, st.method, st.params);
                if (targets.isEmpty()) {
                    st.error = "method not found";
                    continue;
                }
                for (int ti = 0; ti < targets.size(); ti++) {
                    if (hookOne(clazz, targets.get(ti), pkg, before, after, jsBefore, jsAfter, logAll, st)) {
                        st.hooked++;
                    }
                }
            } catch (Throwable t) {
                st.error = "rule: " + t;
            }
        }
    }

    private static boolean hookOne(final Class<?> clazz, final Method m, final String pkg,
                                   final Action before, final Action after,
                                   final String jsBefore, final String jsAfter,
                                   final boolean logAll, final RuleState state) {
        if (m == null || m.isSynthetic()) return false;
        try {
            final Action fBefore = before;
            final Action fAfter = after;
            final boolean fLog = logAll;
            final String fJsBefore = jsBefore;
            final String fJsAfter = jsAfter;
            final String fPkg = pkg;
            XC_MethodHook cb = new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    state.hits.incrementAndGet();
                    try {
                        if (fBefore != null && !fBefore.isEmpty()) {
                            runAction(fBefore, param, m, state, true, fLog);
                        }
                        if (fJsBefore.length() > 0) {
                            final String fMod = state.mod;
                            JsRunner.run(fJsBefore, param, m, "before", fPkg, fMod);
                            for (String line : JsRunner.takeLogs()) logRule(state, "js", line);
                        } else if (fLog && (fBefore == null || fBefore.isEmpty())) {
                            logRule(state, "before", describeCall(param, m));
                        }
                    } catch (Throwable t) {
                        state.error = "before: " + t;
                    }
                }

                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        if (fAfter != null && !fAfter.isEmpty()) {
                            runAction(fAfter, param, m, state, false, fLog);
                        }
                        if (fJsAfter.length() > 0) {
                            final String fMod = state.mod;
                            JsRunner.run(fJsAfter, param, m, "after", fPkg, fMod);
                            for (String line : JsRunner.takeLogs()) logRule(state, "js", line);
                        } else if (fLog && (fAfter == null || fAfter.isEmpty()) && fJsBefore.length() == 0) {
                            logRule(state, "after", describeCall(param, m) + " -> " + Inspector.describeValue(param.getResult()));
                        }
                    } catch (Throwable t) {
                        state.error = "after: " + t;
                    }
                }
            };
            Object[] hookArgs = new Object[m.getParameterTypes().length + 1];
            System.arraycopy(m.getParameterTypes(), 0, hookArgs, 0, m.getParameterTypes().length);
            hookArgs[hookArgs.length - 1] = cb;
            XposedHelpers.findAndHookMethod(clazz, m.getName(), hookArgs);
            return true;
        } catch (Throwable t) {
            state.error = "hook: " + t;
            return false;
        }
    }

    // cache em memória + arquivo files/flex-symbols.json (âncora -> métodos resolvidos)
    static synchronized List<DexFind.Match> findCached(String apk, String anchor, boolean exact, int limit) {
        if (apk == null || apk.length() == 0 || anchor == null || anchor.length() == 0) {
            return new ArrayList<DexFind.Match>();
        }
        if (limit <= 0 || limit > 64) limit = 12;
        String key = apk + "|" + (exact ? "1" : "0") + "|" + anchor + "|" + limit;
        List<DexFind.Match> hit = sFindCache.get(key);
        if (hit != null) return hit;
        List<DexFind.Match> ms;
        try {
            ms = DexFind.findInApk(apk, anchor, exact, limit);
        } catch (Throwable t) {
            ms = new ArrayList<DexFind.Match>();
        }
        sFindCache.put(key, ms);
        writeSymbols(anchor, exact, ms);
        return ms;
    }

    private static void writeSymbols(String anchor, boolean exact, List<DexFind.Match> ms) {
        FileOutputStream fos = null;
        try {
            String dir = sDataDir;
            if (dir == null || dir.length() == 0) return;
            File files = new File(dir, "files");
            if (!files.exists()) files.mkdirs();
            File f = new File(files, "flex-symbols.json");
            JSONObject root = new JSONObject();
            if (f.isFile() && f.length() > 0 && f.length() < 2 * 1024 * 1024) {
                try { root = new JSONObject(readFile(f)); } catch (Throwable ignored) {}
            }
            JSONObject ent = new JSONObject();
            ent.put("anchor", anchor);
            ent.put("exact", exact);
            ent.put("at", System.currentTimeMillis());
            JSONArray arr = new JSONArray();
            for (int i = 0; i < ms.size(); i++) {
                DexFind.Match m = ms.get(i);
                JSONObject o = new JSONObject();
                o.put("class", m.cls);
                o.put("method", m.method);
                o.put("params", m.params);
                o.put("sig", m.sig);
                o.put("static", m.isStatic);
                o.put("hits", m.hits);
                arr.put(o);
            }
            ent.put("matches", arr);
            root.put(anchor, ent);
            fos = new FileOutputStream(f);
            fos.write(root.toString().getBytes("UTF-8"));
            fos.flush();
        } catch (Throwable ignored) {
        } finally {
            if (fos != null) try { fos.close(); } catch (Throwable ignored) {}
        }
    }

    private static String actionLabel(Object v) {
        if (v == null || v == JSONObject.NULL) return "";
        try {
            return v instanceof String ? (String) v : v.toString();
        } catch (Throwable ignored) {
            return "?";
        }
    }

    private static List<Method> selectMethods(Class<?> clazz, String name, String params) {
        List<Method> out = new ArrayList<Method>();
        Method[] all;
        try {
            all = clazz.getDeclaredMethods();
        } catch (Throwable t) {
            return out;
        }
        if (all == null) return out;
        for (Method m : all) {
            if (!"*".equals(name) && !m.getName().equals(name)) continue;
            if (params == null || params.length() == 0) {
                if (m.getParameterTypes().length == 0) out.add(m);
                continue;
            }
            if ("*".equals(params)) {
                out.add(m);
                continue;
            }
            String[] specs = params.split(",");
            Class<?>[] pt = m.getParameterTypes();
            if (specs.length != pt.length) continue;
            boolean ok = true;
            for (int i = 0; i < specs.length; i++) {
                if (!typeMatches(pt[i], specs[i].trim())) {
                    ok = false;
                    break;
                }
            }
            if (ok) out.add(m);
        }
        return out;
    }

    private static boolean typeMatches(Class<?> t, String spec) {
        if (spec.length() == 0) return false;
        if (t.isArray()) {
            String arr = typeString(t);
            return arr.equals(spec) || arr.replace("[]", "").equals(spec) || t.getName().equals(spec);
        }
        if (t.getName().equals(spec)) return true;
        if (t.getSimpleName().equals(spec)) return true;
        return false;
    }

    private static String typeString(Class<?> t) {
        if (t.isArray()) return typeString(t.getComponentType()) + "[]";
        return t.getName();
    }

    private static Action parseAction(Object v) {
        Action a = new Action();
        if (v == null || v == JSONObject.NULL) return null;
        if (v instanceof String) {
            String s = ((String) v).trim();
            if (s.length() == 0) return null;
            if (s.equals("log")) a.log = true;
            else if (s.equals("block")) a.block = true;
            else if (s.equals("blockobj") || s.equals("block:obj")) a.blockObj = true;
            else if (s.startsWith("return:")) a.returnValue = s.substring("return:".length());
            else if (s.startsWith("set_arg:")) {
                String rest = s.substring("set_arg:".length()).trim();
                int eq = rest.indexOf('=');
                if (eq > 0) {
                    a.setArgs = new HashMap<Integer, String>();
                    a.setArgs.put(Integer.parseInt(rest.substring(0, eq).trim()), rest.substring(eq + 1));
                }
            } else if (s.startsWith("set_field:")) {
                String rest = s.substring("set_field:".length()).trim();
                int eq = rest.indexOf('=');
                if (eq > 0) {
                    a.setFieldName = rest.substring(0, eq).trim();
                    a.setFieldValue = rest.substring(eq + 1);
                }
            } else if (s.startsWith("call:")) {
                String rest = s.substring("call:".length()).trim();
                int hash = rest.indexOf('#');
                if (hash > 0) {
                    a.callClass = rest.substring(0, hash).trim();
                    a.callMethod = rest.substring(hash + 1).trim();
                }
            } else if (s.startsWith("hide:")) {
                a.hidePath = s.substring("hide:".length()).trim();
            } else if (s.startsWith("only_uid:")) {
                try { a.onlyUidArg = Integer.parseInt(s.substring("only_uid:".length()).trim()); } catch (Throwable ignored) {}
            } else if (s.equals("glass") || s.startsWith("glass:")) {
                a.glassMode = s;
            } else if (s.equals("cloak") || s.startsWith("cloak:")) {
                a.cloakMode = s;
            } else if (s.startsWith("termux:")) {
                a.termuxCommand = s.substring("termux:".length());
                a.termuxMode = "termux";
            } else if (s.startsWith("termuxroot:")) {
                a.termuxCommand = s.substring("termuxroot:".length());
                a.termuxMode = "root";
            } else {
                // bare literal is treated as a return value shorthand
                a.returnValue = s;
            }
            return a;
        }
        if (!(v instanceof JSONObject)) return null;
        JSONObject o = (JSONObject) v;
        a.log = o.optBoolean("log", false);
        a.block = o.optBoolean("block", false);
        a.blockObj = o.optBoolean("blockobj", false) || "obj".equals(String.valueOf(o.opt("block")));
        if (o.has("return")) {
            Object rv = o.opt("return");
            if (rv instanceof JSONObject && ((JSONObject) rv).has("random")) {
                a.returnRandom = (JSONObject) rv;
            } else if (rv == null || rv == JSONObject.NULL) {
                a.returnValue = "null";
            } else {
                a.returnValue = String.valueOf(rv);
            }
        }
        JSONObject sa = o.optJSONObject("set_arg");
        if (sa != null) {
            a.setArgs = new HashMap<Integer, String>();
            java.util.Iterator<String> it = sa.keys();
            while (it.hasNext()) {
                String k = it.next();
                try {
                    a.setArgs.put(Integer.parseInt(k.trim()), String.valueOf(sa.opt(k)));
                } catch (Throwable ignored) {}
            }
        }
        JSONObject sf = o.optJSONObject("set_field");
        if (sf != null) {
            a.setFieldName = sf.optString("name", "");
            if (a.setFieldName.length() == 0) a.setFieldName = null;
            a.setFieldValue = String.valueOf(sf.opt("value"));
        }
        String gm = o.optString("glass", "").trim();
        if (gm.length() > 0) a.glassMode = gm.indexOf(':') > 0 ? gm : "glass:" + gm;
        JSONObject ga = o.optJSONObject("args");
        if (ga != null) a.glassArgs = ga;
        if (o.has("only_uid")) {
            Object ou = o.opt("only_uid");
            if (ou instanceof Number) a.onlyUidArg = ((Number) ou).intValue();
            else if (ou != null && ou != JSONObject.NULL) {
                try { a.onlyUidArg = Integer.parseInt(String.valueOf(ou).trim()); } catch (Throwable ignored) {}
            }
        }
        String hp = o.optString("hide", "").trim();
        if (hp.length() == 0 && o.has("hide") && !(o.opt("hide") instanceof JSONObject)) {
            Object hv = o.opt("hide");
            if (hv != null && hv != JSONObject.NULL && !(hv instanceof Boolean)) hp = String.valueOf(hv).trim();
            else if (Boolean.TRUE.equals(hv)) hp = "";
        }
        if (hp.length() > 0) a.hidePath = hp;
        String cm = o.optString("cloak", "").trim();
        if (cm.length() > 0) a.cloakMode = cm;
        JSONObject ca = o.optJSONObject("cloak_args");
        if (ca != null) a.cloakArgs = ca;
        Object tm = o.opt("termux");
        if (tm instanceof JSONObject) {
            JSONObject tj = (JSONObject) tm;
            String tc = tj.optString("cmd", "").trim();
            if (tc.length() == 0) tc = tj.optString("command", "").trim();
            if (tc.length() > 0) {
                a.termuxCommand = tc;
                a.termuxMode = tj.optString("mode", "termux").trim();
            }
        } else if (tm != null && tm != JSONObject.NULL) {
            String tc = String.valueOf(tm).trim();
            if (tc.length() > 0) {
                a.termuxCommand = tc;
                a.termuxMode = o.optString("termux_mode", "termux").trim();
            }
        }
        if (a.isEmpty() && a.returnValue == null && a.hidePath == null && a.onlyUidArg < 0 && a.glassMode == null && a.cloakMode == null && a.termuxCommand == null) return null;
        return a;
    }

    private static void runAction(Action act, XC_MethodHook.MethodHookParam param, Method m,
                                  RuleState st, boolean beforePhase, boolean logAll) {
        StringBuilder note = new StringBuilder();
        if (beforePhase && act.glassMode != null && !"glass:iglass".equals(act.glassMode) && param.thisObject instanceof Activity) {
            try {
                GlassBar.apply((Activity) param.thisObject, act.glassArgs);
                note.append("glass=").append(act.glassMode).append(' ');
            } catch (Throwable t) {
                XposedBridge.log("AnonFlex/Glass: erro " + t);
                note.append("glass!").append(t.getMessage()).append(' ');
            }
        }
        if (beforePhase && "glass:iglass".equals(act.glassMode)) note.append("iglass ");
        if (beforePhase && act.cloakMode != null) {
            try {
                Cloak.apply(sPkg, act.cloakArgs);
                note.append("cloak ");
            } catch (Throwable t) {
                XposedBridge.log("AnonFlex/Cloak: erro " + t);
                note.append("cloak!").append(t.getMessage()).append(' ');
            }
        }
        if (beforePhase && act.termuxCommand != null) {
            final String tcmd = act.termuxCommand;
            final String tmode = act.termuxMode == null || act.termuxMode.length() == 0 ? "termux" : act.termuxMode;
            try {
                Thread tt = new Thread(new Runnable() {
                    public void run() {
                        try {
                            String tr = Termux.run(null, tcmd, tmode);
                            XposedBridge.log("AnonFlex/Termux hook mode=" + tmode + " cmd=" + tcmd + " -> "
                                    + (tr != null && tr.length() > 320 ? tr.substring(0, 320) : tr));
                        } catch (Throwable t) {
                            XposedBridge.log("AnonFlex/Termux hook erro " + t);
                        }
                    }
                }, "anon-termux-hook");
                tt.setDaemon(true);
                tt.start();
                note.append("termux ");
            } catch (Throwable t) {
                note.append("termux!").append(t.getMessage()).append(' ');
            }
        }
        if (beforePhase && act.onlyUidArg >= 0) {
            try {
                Object snap = (param.args != null && act.onlyUidArg < param.args.length) ? param.args[act.onlyUidArg] : null;
                Object key = snap == null ? null : snap.getClass().getMethod("getKey").invoke(snap);
                ClassLoader ldr = snap != null ? snap.getClass().getClassLoader() : JsonHooks.class.getClassLoader();
                Class<?> fa = Class.forName("com.google.firebase.auth.FirebaseAuth", false, ldr);
                Object auth = fa.getMethod("getInstance").invoke(null);
                Object user = auth == null ? null : fa.getMethod("getCurrentUser").invoke(auth);
                Object uid = user == null ? null : user.getClass().getMethod("getUid").invoke(user);
                if (uid == null || key == null || !uid.equals(key)) {
                    param.setResult(defaultValue(m.getReturnType()));
                    note.append("skip uid key=").append(key).append(' ');
                    if (act.log || logAll) {
                        logRule(st, "before", describeCall(param, m) + (note.length() > 0 ? " {" + note + "}" : ""));
                    }
                    return;
                }
            } catch (Throwable t) {
                note.append("only_uid!").append(t.getMessage()).append(' ');
            }
        }
        if (beforePhase && act.block) {
            param.setResult(defaultValue(m.getReturnType()));
            note.append("block(").append(Inspector.describeValue(param.getResult())).append(") ");
        }
        if (beforePhase && act.blockObj) {
            Object bo = defaultObject(m.getReturnType());
            param.setResult(bo);
            note.append("blockobj(").append(Inspector.describeValue(bo)).append(") ");
        }
        if (act.setArgs != null && param.args != null) {
            for (Map.Entry<Integer, String> e : act.setArgs.entrySet()) {
                int idx = e.getKey().intValue();
                if (idx < 0 || idx >= param.args.length) continue;
                try {
                    Class<?> pt = m.getParameterTypes()[idx];
                    String raw = e.getValue();
                    if (raw == null || raw.length() == 0) continue;
                    Object val = convert(raw, pt);
                    param.args[idx] = val;
                    note.append("arg").append(idx).append("=").append(Inspector.describeValue(val)).append(' ');
                } catch (Throwable t) {
                    note.append("arg").append(idx).append("!").append(t.getMessage()).append(' ');
                }
            }
        }
        if (act.hidePath != null && param.thisObject != null) {
            try {
                Object cur = param.thisObject;
                String[] parts = act.hidePath.split("\\.");
                for (int i = 0; i < parts.length && cur != null; i++) {
                    Field hf = findField(cur.getClass(), parts[i]);
                    if (hf == null) { cur = null; break; }
                    hf.setAccessible(true);
                    cur = hf.get(cur);
                }
                if (cur instanceof android.view.View) {
                    final android.view.View hv = (android.view.View) cur;
                    if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
                        hv.setVisibility(android.view.View.GONE);
                    } else {
                        hv.post(new Runnable() {
                            public void run() { hv.setVisibility(android.view.View.GONE); }
                        });
                    }
                    note.append("hide ").append(act.hidePath).append(' ');
                } else {
                    note.append("hide ").append(act.hidePath).append(" not found ");
                }
            } catch (Throwable t) {
                note.append("hide!").append(t.getMessage()).append(' ');
            }
        }
        if (act.setFieldName != null && param.thisObject != null) {
            try {
                Field f = findField(param.thisObject.getClass(), act.setFieldName);
                if (f != null) {
                    f.setAccessible(true);
                    Object val = convert(act.setFieldValue == null ? "" : act.setFieldValue, f.getType());
                    f.set(param.thisObject, val);
                    note.append("field ").append(act.setFieldName).append("=").append(Inspector.describeValue(val)).append(' ');
                } else {
                    note.append("field ").append(act.setFieldName).append(" not found ");
                }
            } catch (Throwable t) {
                note.append("field ").append(act.setFieldName).append("!").append(t.getMessage()).append(' ');
            }
        }
        if (beforePhase && (act.returnValue != null || act.returnRandom != null)) {
            try {
                String raw = act.returnRandom != null ? st.randomValue(act.returnRandom, "") : act.returnValue;
                Object val = raw == null ? null : convert(raw, m.getReturnType());
                param.setResult(val);
                note.append("return=").append(Inspector.describeValue(val)).append(' ');
            } catch (Throwable t) {
                note.append("return!").append(t.getMessage()).append(' ');
            }
        }
        if (!beforePhase && (act.returnValue != null || act.returnRandom != null)) {
            try {
                String raw = act.returnRandom != null ? st.randomValue(act.returnRandom, "") : act.returnValue;
                Object val = raw == null ? null : convert(raw, m.getReturnType());
                param.setResult(val);
                note.append("after-return=").append(Inspector.describeValue(val)).append(' ');
            } catch (Throwable t) {
                note.append("after-return!").append(t.getMessage()).append(' ');
            }
        }
        if (act.callClass != null && act.callMethod != null) {
            try {
                Object[] out = invokeDexHook(act.callClass, act.callMethod, param.thisObject, param.args,
                        beforePhase ? null : param.getResult(), beforePhase, m, param);
                if (out != null) {
                    Object v = out[0];
                    boolean took = ((Boolean) out[1]).booleanValue();
                    if (took) {
                        param.setResult(v);
                        note.append(beforePhase ? "call-take=" : "call-after=").append(Inspector.describeValue(v)).append(' ');
                    } else {
                        note.append("call ").append(act.callClass.substring(act.callClass.lastIndexOf('.') + 1)).append(' ');
                    }
                }
            } catch (Throwable t) {
                st.error = "call: " + t;
                note.append("call!").append(t.getMessage()).append(' ');
            }
        }
        if (act.log || logAll) {
            String phase = beforePhase ? "before" : "after";
            logRule(st, phase, describeCall(param, m) + " -> " + Inspector.describeValue(param.getResult())
                    + (note.length() > 0 ? " {" + note + "}" : ""));
        } else if (note.length() > 0) {
            st.last = note.toString().trim();
        }
    }

    // ---- injected hook code (dex compiled on-device into <app data>/files/flex-dyn/) ----

    private static final Map<String, Class<?>> sDexClasses = new HashMap<String, Class<?>>();
    private static String sDexKey = "";

    private static String dexKey(File dir) {
        try {
            File[] fs = dir.listFiles();
            if (fs == null) return dir.getAbsolutePath() + "|0";
            long max = 0;
            int n = 0;
            for (File f : fs) {
                if (f.getName().endsWith(".dex")) {
                    n++;
                    if (f.lastModified() > max) max = f.lastModified();
                    max = Math.max(max, f.length() > 0 ? max : max);
                }
            }
            return dir.getAbsolutePath() + "|" + n + "|" + max;
        } catch (Throwable t) {
            return dir.getAbsolutePath() + "|?";
        }
    }

    private static Class<?> findDexClass(String name) {
        if (name == null || name.length() == 0 || sDataDir == null) return null;
        File dir = new File(sDataDir, "files/flex-dyn");
        synchronized (sDexClasses) {
            String key = dexKey(dir);
            if (!key.equals(sDexKey)) {
                sDexClasses.clear();
                sDexKey = key;
            }
            if (sDexClasses.containsKey(name)) return sDexClasses.get(name);
            ClassLoader parent = JsonHooks.class.getClassLoader();
            File opt = new File(sDataDir, "code_cache/flex-dyn");
            if (!opt.isDirectory()) opt.mkdirs();
            File[] fs = dir.listFiles();
            if (fs != null) {
                for (File f : fs) {
                    if (!f.getName().endsWith(".dex")) continue;
                    try {
                        dalvik.system.DexClassLoader dcl = new dalvik.system.DexClassLoader(
                                f.getAbsolutePath(), opt.getAbsolutePath(), null, parent);
                        Class<?> c = dcl.loadClass(name);
                        if (c != null) {
                            sDexClasses.put(name, c);
                            return c;
                        }
                    } catch (Throwable ignored) {}
                }
            }
            sDexClasses.put(name, null);
            return null;
        }
    }

    // returns {resultValue, tookBoolean} or null
    private static Object[] invokeDexHook(String clsName, String methodName, Object thiz, Object[] args,
                                          Object result, boolean beforePhase, Method m,
                                          XC_MethodHook.MethodHookParam param) throws Throwable {
        Class<?> c = findDexClass(clsName);
        if (c == null) throw new ClassNotFoundException("dex class " + clsName + " (compile e envie para files/flex-dyn)");
        Method target = null;
        Method[] ms = c.getDeclaredMethods();
        for (int i = 0; i < ms.length; i++) {
            Method cand = ms[i];
            if (!cand.getName().equals(methodName) || !Modifier.isStatic(cand.getModifiers())) continue;
            Class<?>[] pt = cand.getParameterTypes();
            if (beforePhase && pt.length == 3 && pt[0] == Object.class && pt[1] == Object[].class && pt[2] == String.class) {
                target = cand;
                break;
            }
            if (!beforePhase && pt.length == 4 && pt[0] == Object.class && pt[1] == Object[].class
                    && pt[2] == Object.class && pt[3] == String.class) {
                target = cand;
                break;
            }
        }
        if (target == null) {
            // fallback: match by name + arity
            for (int i = 0; i < ms.length; i++) {
                Method cand = ms[i];
                if (cand.getName().equals(methodName) && Modifier.isStatic(cand.getModifiers())) {
                    int arity = beforePhase ? 3 : 4;
                    if (cand.getParameterTypes().length == arity) { target = cand; break; }
                }
            }
        }
        if (target == null) throw new NoSuchMethodException(methodName + " (esperado (Object, Object[], [Object,] String))");
        target.setAccessible(true);
        String mm = (m == null ? "" : (m.getDeclaringClass().getName() + "." + m.getName()));
        Object ret;
        HookBridge.begin(thiz, args, m, beforePhase ? "before" : "after", result, param);
        try {
            if (beforePhase) ret = target.invoke(null, thiz, args, mm);
            else ret = target.invoke(null, thiz, args, result, mm);
        } finally {
            HookBridge.end();
        }
        Object val = null;
        boolean took = false;
        if (ret instanceof HookBridge.Result) {
            val = ((HookBridge.Result) ret).value;
            took = true;
        }
        return new Object[]{val, Boolean.valueOf(took)};
    }

    private static Field findField(Class<?> c, String name) {
        while (c != null && c != Object.class) {
            try {
                return c.getDeclaredField(name);
            } catch (Throwable ignored) {}
            c = c.getSuperclass();
        }
        return null;
    }

    private static Object defaultValue(Class<?> t) {
        if (t == null || !t.isPrimitive() || t == void.class) return null;
        if (t == boolean.class) return Boolean.FALSE;
        if (t == int.class) return Integer.valueOf(0);
        if (t == long.class) return Long.valueOf(0L);
        if (t == float.class) return Float.valueOf(0f);
        if (t == double.class) return Double.valueOf(0d);
        if (t == short.class) return Short.valueOf((short) 0);
        if (t == byte.class) return Byte.valueOf((byte) 0);
        if (t == char.class) return Character.valueOf('\0');
        return null;
    }

    // objeto "vazio" seguro para bloquear método que devolve objeto (construtor com defaults false/0/0L/null)
    private static Object defaultObject(Class<?> t) {
        if (t == null || t == void.class) return null;
        if (t.isPrimitive()) return defaultValue(t);
        if (t == String.class || t == CharSequence.class) return "";
        if (t == Boolean.class) return Boolean.FALSE;
        if (t == Integer.class) return Integer.valueOf(0);
        if (t == Long.class) return Long.valueOf(0L);
        if (t == Float.class) return Float.valueOf(0f);
        if (t == Double.class) return Double.valueOf(0d);
        if (t.isInterface() || java.lang.reflect.Modifier.isAbstract(t.getModifiers())) return null;
        try {
            java.lang.reflect.Constructor<?>[] cs = t.getDeclaredConstructors();
            if (cs.length == 0) return null;
            java.lang.reflect.Constructor<?> c = cs[0];
            c.setAccessible(true);
            Class<?>[] pt = c.getParameterTypes();
            Object[] a = new Object[pt.length];
            for (int i = 0; i < pt.length; i++) {
                Class<?> q = pt[i];
                if (q == boolean.class || q == Boolean.class) a[i] = Boolean.FALSE;
                else if (q == int.class || q == Integer.class) a[i] = Integer.valueOf(0);
                else if (q == long.class || q == Long.class) a[i] = Long.valueOf(0L);
                else if (q == float.class || q == Float.class) a[i] = Float.valueOf(0f);
                else if (q == double.class || q == Double.class) a[i] = Double.valueOf(0d);
                else if (q == short.class || q == Short.class) a[i] = Short.valueOf((short) 0);
                else if (q == byte.class || q == Byte.class) a[i] = Byte.valueOf((byte) 0);
                else if (q == char.class || q == Character.class) a[i] = Character.valueOf('\0');
                else if (q.isPrimitive()) return null;
                else a[i] = null;
            }
            return c.newInstance(a);
        } catch (Throwable t2) {
            XposedBridge.log("AnonFlex/Dex: blockobj falhou em " + t.getName() + ": " + t2);
            return null;
        }
    }

    private static Object convert(String raw, Class<?> type) {
        String s = raw == null ? "" : raw;
        if (type == null || type == void.class) return null;
        if (type == String.class || type == CharSequence.class || type == Object.class) {
            if (s.equals("null")) return null;
            if (s.equals("empty")) return "";
            if (s.endsWith("s") && s.length() > 1) {
                String base = s.substring(0, s.length() - 1);
                if (base.matches("-?[0-9]+") || base.equals("true") || base.equals("false") || base.equals("null"))
                    return base;
            }
            return s;
        }
        if (type == int.class || type == Integer.class) {
            String t = s.endsWith("L") ? s.substring(0, s.length() - 1) : s;
            return Integer.valueOf(t);
        }
        if (type == long.class || type == Long.class) {
            String t = (s.endsWith("L") || s.endsWith("l")) ? s.substring(0, s.length() - 1) : s;
            return Long.valueOf(t);
        }
        if (type == float.class || type == Float.class) {
            String t = (s.endsWith("f") || s.endsWith("F")) ? s.substring(0, s.length() - 1) : s;
            return Float.valueOf(t);
        }
        if (type == double.class || type == Double.class) {
            String t = (s.endsWith("d") || s.endsWith("D")) ? s.substring(0, s.length() - 1) : s;
            return Double.valueOf(t);
        }
        if (type == boolean.class || type == Boolean.class) {
            if (s.equals("true") || s.equals("1")) return Boolean.TRUE;
            if (s.equals("false") || s.equals("0")) return Boolean.FALSE;
            throw new IllegalArgumentException("not boolean: " + s);
        }
        if (type == byte.class || type == Byte.class) {
            String t = s.endsWith("b") ? s.substring(0, s.length() - 1) : s;
            return Byte.valueOf(t);
        }
        if (type == short.class || type == Short.class) {
            String t = s.endsWith("short") ? s.substring(0, s.length() - 5) : s;
            return Short.valueOf(t);
        }
        if (type == char.class || type == Character.class) {
            if (s.length() == 0) throw new IllegalArgumentException("empty char");
            return Character.valueOf(s.charAt(0));
        }
        if (type == String[].class) {
            if (s.equals("empty_list_string") || s.length() == 0) return new String[0];
            return s.split(",");
        }
        if (type.isEnum()) {
            @SuppressWarnings({"unchecked", "rawtypes"})
            Object e = Enum.valueOf((Class<? extends Enum>) type, s);
            return e;
        }
        throw new IllegalArgumentException("unsupported type " + type.getName());
    }

    private static String describeCall(XC_MethodHook.MethodHookParam param, Method m) {
        StringBuilder sb = new StringBuilder();
        sb.append(m.getDeclaringClass().getSimpleName()).append('.').append(m.getName()).append('(');
        if (param.args != null) {
            for (int i = 0; i < param.args.length; i++) {
                if (i > 0) sb.append(", ");
                sb.append(Inspector.describeValue(param.args[i]));
            }
        }
        sb.append(')');
        return sb.toString();
    }

    private static void logRule(RuleState st, String phase, String msg) {
        String line = st.cls + "." + st.method + " [" + phase + "] " + msg;
        st.last = line.length() > 200 ? line.substring(0, 200) : line;
        addRecent(st.method, phase, msg);
        try {
            XposedBridge.log(TAG + " " + line);
        } catch (Throwable ignored) {}
    }

    private static void addRecent(String method, String phase, String msg) {
        try {
            long t = System.currentTimeMillis() / 1000L;
            String m = msg == null ? "" : msg;
            if (m.length() > 300) m = m.substring(0, 300) + "...";
            String line = t + " " + method + " " + phase + " " + m;
            synchronized (sRecent) {
                sRecent.add(line);
                while (sRecent.size() > MAX_RECENT) sRecent.remove(0);
            }
        } catch (Throwable ignored) {}
    }

    static int size() {
        return sStates.size();
    }

    static String info() {
        try {
            JSONArray rules = new JSONArray();
            synchronized (sStates) {
                for (RuleState st : sStates) {
                    JSONObject o = new JSONObject();
                    o.put("class", st.cls);
                    o.put("method", st.method);
                    o.put("params", st.params);
                    o.put("before", st.beforeText);
                    o.put("after", st.afterText);
                    o.put("hooked", st.hooked);
                    o.put("hits", st.hits.get());
                    o.put("last", st.last);
                    if (st.error != null && st.error.length() > 0) o.put("error", st.error);
                    rules.put(o);
                }
            }
            JSONArray recent = new JSONArray();
            synchronized (sRecent) {
                for (String s : sRecent) recent.put(s);
            }
            JSONObject out = new JSONObject();
            out.put("rules", rules);
            out.put("recent", recent);
            out.put("globalPath", GLOBAL_RULES);
            String own = (sDataDir == null ? null : new File(sDataDir, "files/flex-rules.json").getAbsolutePath());
            out.put("ownPath", own == null ? "" : own);
            return out.toString();
        } catch (Throwable t) {
            try {
                return new JSONObject().put("error", String.valueOf(t)).toString();
            } catch (Throwable ignored) {
                return "{\"error\":\"hooks info failed\"}";
            }
        }
    }

    static String ownRulesPath(Activity a) {
        try {
            return new File(a.getFilesDir(), "flex-rules.json").getAbsolutePath();
        } catch (Throwable t) {
            return "";
        }
    }

    static String readOwnRules(Activity a) {
        try {
            File f = new File(a.getFilesDir(), "flex-rules.json");
            String t = readFile(f);
            return t;
        } catch (Throwable t) {
            return null;
        }
    }

    static String writeOwnRules(Activity a, String text) {
        try {
            if (text == null) return "{\"ok\":false,\"error\":\"empty\"}";
            new JSONObject(text); // validate
            File dir = a.getFilesDir();
            if (dir != null && !dir.exists()) dir.mkdirs();
            File f = new File(dir, "flex-rules.json");
            File tmp = new File(dir, "flex-rules.json.tmp");
            FileOutputStream out = new FileOutputStream(tmp);
            try {
                out.write(text.getBytes("UTF-8"));
                out.flush();
            } finally {
                out.close();
            }
            if (!tmp.renameTo(f)) {
                // fallback overwrite
                FileOutputStream o2 = new FileOutputStream(f);
                try {
                    o2.write(text.getBytes("UTF-8"));
                } finally {
                    o2.close();
                }
                tmp.delete();
            }
            JSONObject o = new JSONObject();
            o.put("ok", true);
            o.put("restart", true);
            o.put("path", f.getAbsolutePath());
            return o.toString();
        } catch (Throwable t) {
            try {
                return new JSONObject().put("ok", false).put("error", String.valueOf(t)).toString();
            } catch (Throwable ignored) {
                return "{\"ok\":false}";
            }
        }
    }
}
