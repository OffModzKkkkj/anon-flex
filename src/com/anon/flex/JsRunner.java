// [MAHI68] JsRunner — hook scripts (JS/Rhino) inside the target process.
// v2: args/arg0..N/self/hook, return ends the method, hook.callOriginal(), findClass(), global shared per mod.
package com.anon.flex;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;

import org.mozilla.javascript.Context;
import org.mozilla.javascript.Function;
import org.mozilla.javascript.Scriptable;
import org.mozilla.javascript.ScriptableObject;
import org.mozilla.javascript.Undefined;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

final class JsRunner {
    private JsRunner() {}

    private static final Object CONTINUE = new Object();
    private static final Map<String, Global> sGlobals = new HashMap<String, Global>();

    // estado compartilhado entre units do mesmo mod/app: global.nome = valor
    public static final class Global extends ScriptableObject {
        private final Map<String, Object> map = new HashMap<String, Object>();

        @Override public String getClassName() { return "Global"; }

        @Override public synchronized Object get(String name, Scriptable start) {
            if (map.containsKey(name)) return map.get(name);
            return super.get(name, start);
        }

        @Override public synchronized boolean has(String name, Scriptable start) {
            return map.containsKey(name) || super.has(name, start);
        }

        @Override public synchronized void put(String name, Scriptable start, Object value) {
            if (value == null || value == Undefined.instance) return;
            map.put(name, value);
        }

        @Override public synchronized void delete(String name) {
            if (!map.containsKey(name)) super.delete(name);
            else map.remove(name);
        }

        @Override public synchronized Object[] getIds() {
            Object[] a = new Object[map.size()];
            return map.keySet().toArray(a);
        }

        @Override public Object getDefaultValue(Class<?> hint) {
            return "[global]";
        }
    }

    private static Global globalFor(String key) {
        if (key == null) key = "";
        synchronized (sGlobals) {
            Global g = sGlobals.get(key);
            if (g == null) {
                g = new Global();
                sGlobals.put(key, g);
            }
            return g;
        }
    }

    // exposed to JS as H / hook
    public static final class Api {
        private final XC_MethodHook.MethodHookParam param;
        private final Method method;
        private final String phase;
        private final String pkg;
        private final List<String> logs;
        private final ClassLoader loader;
        public final Object[] args;
        public final Object self;
        public final String name;
        public final Object CONTINUE;
        private boolean originalCalled = false;
        private Object originalValue = null;

        Api(XC_MethodHook.MethodHookParam p, Method m, String phase, String pkg, List<String> logs) {
            this.param = p;
            this.method = m;
            this.phase = phase;
            this.pkg = pkg;
            this.logs = logs;
            this.CONTINUE = JsRunner.CONTINUE;
            Object[] real = p.args == null ? new Object[0] : p.args;
            this.args = new Object[real.length + 1];
            System.arraycopy(real, 0, this.args, 0, real.length);
            this.args[real.length] = p.thisObject;
            this.self = p.thisObject;
            this.name = (m == null ? "?" : m.getName()) + "(" + real.length + ")";
            ClassLoader cl = null;
            try {
                if (m != null) cl = m.getDeclaringClass().getClassLoader();
            } catch (Throwable ignored) {}
            if (cl == null) cl = JsRunner.class.getClassLoader();
            this.loader = cl;
        }

        public Object getArg(int i) { return (i >= 0 && i < args.length) ? args[i] : null; }
        public void setArg(int i, Object v) { if (i >= 0 && i < args.length) { args[i] = Context.jsToJava(v, Object.class); if (i < param.args.length && param.args != null) param.args[i] = args[i]; } }
        public int argCount() { return param.args == null ? 0 : param.args.length; }
        public Object getResult() { return param.getResult(); }
        public void setResult(Object v) { param.setResult(Context.jsToJava(v, Object.class)); }
        public Object getResultOrNull() { return param.getResult(); }
        public Object getThrowable() { return param.getThrowable(); }
        public void setThrowable(Object t) { param.setThrowable((Throwable) Context.jsToJava(t, Throwable.class)); }
        public void setResultString(Object v) { param.setResult(v == null ? null : String.valueOf(v)); }
        public void setResultInt(int v) { param.setResult(v); }
        public void setResultLong(long v) { param.setResult(v); }
        public void setResultBool(boolean v) { param.setResult(v); }
        public void setResultFloat(float v) { param.setResult(v); }
        public void setResultDouble(double v) { param.setResult(v); }
        public void setResultNull() { param.setResult(null); }
        public Object self() { return param.thisObject; }
        public String phase() { return phase; }
        public String pkg() { return pkg; }
        public String name() { return name; }
        public String cls() { return method == null ? "" : method.getDeclaringClass().getName(); }
        public Object getField(String n) {
            try { return XposedHelpers.getObjectField(param.thisObject, n); } catch (Throwable t) { return t.toString(); }
        }
        public void setField(String n, Object v) {
            try { XposedHelpers.setObjectField(param.thisObject, n, Context.jsToJava(v, Object.class)); } catch (Throwable t) { log("setField " + n + ": " + t); }
        }
        public Object getFieldOf(Object o, String n) {
            try { return XposedHelpers.getObjectField(o, n); } catch (Throwable t) { return t.toString(); }
        }
        public void setFieldOf(Object o, String n, Object v) {
            try { XposedHelpers.setObjectField(o, n, Context.jsToJava(v, Object.class)); } catch (Throwable t) { log("setFieldOf " + n + ": " + t); }
        }
        public Object callField(Object o, String n, String sig) {
            try { return XposedHelpers.callMethod(o, n, new Object[0]); } catch (Throwable t) { return t.toString(); }
        }
        // executa o método original (sem hooks) e devolve o retorno; no after devolve o retorno já produzido
        public Object callOriginal() {
            if (originalCalled) return originalValue;
            originalCalled = true;
            if (!isBefore()) {
                originalValue = param.getResult();
                return originalValue;
            }
            try {
                originalValue = HookBridge.invokeOriginal(method, param.thisObject, param.args);
            } catch (Throwable t) {
                log("callOriginal: " + t);
            }
            return originalValue;
        }
        public Class<?> findClass(String n) {
            try { return Class.forName(n, false, loader); } catch (Throwable t) { log("findClass " + n + ": " + t); return null; }
        }
        // gate: só age em conversa com a Meta AI (JID 13135550002 / 13135550202)
        public boolean isMetaAiChat() {
            try {
                Object self = param.thisObject;
                if (self == null && param.args != null && param.args.length > 0) self = param.args[0];
                if (self == null) return false;
                Class<?> c = self.getClass();
                Method a03 = null;
                for (Method m : c.getDeclaredMethods()) {
                    if (m.getName().equals("A03") && m.getParameterTypes().length == 1
                            && m.getParameterTypes()[0].isInstance(self)) { a03 = m; break; }
                }
                if (a03 == null) { log("meta-ai gate: A03 nao achado"); return false; }
                a03.setAccessible(true);
                Object th = a03.invoke(null, self);
                if (th == null) { log("meta-ai gate: th null"); return false; }
                Field f = th.getClass().getDeclaredField("A00");
                f.setAccessible(true);
                Object jid = f.get(th);
                if (jid == null) return false;
                StringBuilder sb = new StringBuilder(String.valueOf(jid));
                for (String nm : new String[]{"A0D", "A0E", "getRawString", "getUser", "toString"}) {
                    try {
                        Method mm = jid.getClass().getMethod(nm);
                        Object r = mm.invoke(jid);
                        if (r != null) sb.append("|").append(String.valueOf(r));
                    } catch (Throwable t) { }
                }
                String s = sb.toString();
                boolean hit = s.contains("13135550002") || s.contains("13135550202")
                        || s.toLowerCase().contains("metaai");
                log("meta-ai gate: " + s + " hit=" + hit);
                return hit;
            } catch (Throwable t) {
                log("meta-ai gate erro: " + t);
                return false;
            }
        }
        public String b64(String s) {
            try {
                return android.util.Base64.encodeToString(s == null ? new byte[0] : s.getBytes("UTF-8"),
                        android.util.Base64.NO_WRAP);
            } catch (Throwable t) { return ""; }
        }
        // runtime DEX search (estilo DexKit): âncora -> métodos do app alvo
        public Object find(String anchor) {
            try {
                String apk = JsonHooks.apkPath();
                java.util.List<DexFind.Match> ms = JsonHooks.findCached(apk, anchor == null ? "" : anchor.trim(), false, 12);
                String[] out = new String[ms.size()];
                for (int i = 0; i < ms.size(); i++) {
                    DexFind.Match m = ms.get(i);
                    out[i] = m.cls + "#" + m.method + "(" + m.params + ")";
                }
                return out;
            } catch (Throwable t) {
                return new String[0];
            }
        }
        public String findJson(String anchor) {
            try {
                String apk = JsonHooks.apkPath();
                java.util.List<DexFind.Match> ms = JsonHooks.findCached(apk, anchor == null ? "" : anchor.trim(), false, 12);
                return DexFind.json(ms, anchor == null ? "" : anchor.trim(), false);
            } catch (Throwable t) {
                return "{\"ok\":false,\"error\":\"" + String.valueOf(t).replace("\"", "'") + "\"}";
            }
        }
        public Object call(Object o, String n) {
            try { return XposedHelpers.callMethod(o, n); } catch (Throwable t) { return t.toString(); }
        }
        public String str(Object o) { return o == null ? "null" : String.valueOf(o); }
        public int i(Object o) { return o == null ? 0 : (o instanceof Number ? ((Number) o).intValue() : Integer.parseInt(String.valueOf(o))); }
        public boolean b(Object o) { return o != null && Boolean.parseBoolean(String.valueOf(o)); }
        public void log(String s) { if (logs.size() < 200) logs.add(s); }
        public void log(Object s) { log(String.valueOf(s)); }
        public boolean isFirst() { return isBefore(); }
        public boolean isBefore() { return phase != null && phase.startsWith("b"); }
    }

    private static final ThreadLocal<List<String>> sLogs = new ThreadLocal<List<String>>() {
        @Override protected List<String> initialValue() { return new ArrayList<String>(); }
    };

    static List<String> takeLogs() {
        List<String> l = sLogs.get();
        if (l.isEmpty()) return l;
        List<String> copy = new ArrayList<String>(l);
        l.clear();
        return copy;
    }

    static void run(String code, XC_MethodHook.MethodHookParam param, Method m, String phase, String pkg) {
        run(code, param, m, phase, pkg, "");
    }

    static void run(String code, XC_MethodHook.MethodHookParam param, Method m, String phase, String pkg, String mod) {
        if (code == null || code.trim().length() == 0) return;
        if (code.length() > 20000) code = code.substring(0, 20000);
        Context cx = null;
        try {
            cx = Context.enter();
            cx.setOptimizationLevel(-1);
            cx.setLanguageVersion(Context.VERSION_ES6);
            Scriptable scope = cx.initStandardObjects();
            Api api = new Api(param, m, phase, pkg, sLogs.get());
            String key = (pkg == null ? "" : pkg) + "|" + (mod == null ? "" : mod);
            Global global = globalFor(key);
            if (global.getPrototype() == null) global.setPrototype(ScriptableObject.getObjectPrototype(scope));
            ScriptableObject.putProperty(scope, "H", Context.javaToJS(api, scope));
            ScriptableObject.putProperty(scope, "ARGS", Context.javaToJS(api.args, scope));
            ScriptableObject.putProperty(scope, "PHASE", phase);
            ScriptableObject.putProperty(scope, "hook", Context.javaToJS(api, scope));
            ScriptableObject.putProperty(scope, "self", Context.javaToJS(param.thisObject, scope));
            ScriptableObject.putProperty(scope, "global", global);
            ScriptableObject.putProperty(scope, "__continue", JsRunner.CONTINUE);
            Object[] real = param.args == null ? new Object[0] : param.args;
            Object[] jsVals = new Object[real.length];
            for (int i = 0; i < real.length; i++) jsVals[i] = Context.javaToJS(real[i], scope);
            Object jsArgs = cx.newArray(scope, jsVals);
            ScriptableObject.putProperty(scope, "args", jsArgs);
            for (int i = 0; i < real.length; i++) {
                ScriptableObject.putProperty(scope, "arg" + i, jsVals[i]);
            }
            StringBuilder fn = new StringBuilder(code.length() + 96);
            fn.append("(function(args, self, hook");
            for (int i = 0; i < real.length; i++) fn.append(", arg").append(i);
            fn.append(") {\n").append(code).append("\n})");
            Object fnObj = cx.evaluateString(scope, fn.toString(), "flex-script", 1, null);
            if (!(fnObj instanceof Function)) return;
            Object[] call = new Object[3 + real.length];
            call[0] = jsArgs;
            call[1] = Context.javaToJS(param.thisObject, scope);
            call[2] = Context.javaToJS(api, scope);
            for (int i = 0; i < real.length; i++) call[3 + i] = jsVals[i];
            Object ret = ((Function) fnObj).call(cx, scope, scope, call);
            if (ret != null && ret != Undefined.instance && ret != JsRunner.CONTINUE) {
                Object val = coerce(ret, m == null ? null : m.getReturnType());
                param.setResult(val);
            }
        } catch (Throwable t) {
            List<String> l = sLogs.get();
            if (l.size() < 200) l.add("js error: " + t);
        } finally {
            if (cx != null) {
                try { Context.exit(); } catch (Throwable ignored) {}
            }
        }
    }

    // converte o valor do return JS para o tipo de retorno do método alvo
    private static Object coerce(Object v, Class<?> t) {
        if (v == null || v == Undefined.instance) return null;
        if (t == null || t == void.class || t == Void.class) return null;
        if (t == boolean.class || t == Boolean.class) {
            if (v instanceof Boolean) return v;
            if (v instanceof Number) return Boolean.valueOf(((Number) v).doubleValue() != 0d);
            String s = String.valueOf(v);
            return Boolean.valueOf(!(s.length() == 0 || s.equals("0") || s.equalsIgnoreCase("false") || s.equalsIgnoreCase("null")));
        }
        if (v instanceof Number) {
            Number n = (Number) v;
            if (t == int.class || t == Integer.class) return Integer.valueOf(n.intValue());
            if (t == long.class || t == Long.class) return Long.valueOf(n.longValue());
            if (t == float.class || t == Float.class) return Float.valueOf(n.floatValue());
            if (t == double.class || t == Double.class) return Double.valueOf(n.doubleValue());
            if (t == short.class || t == Short.class) return Short.valueOf(n.shortValue());
            if (t == byte.class || t == Byte.class) return Byte.valueOf(n.byteValue());
            if (t == char.class || t == Character.class) return Character.valueOf((char) n.intValue());
        }
        if (t == String.class || t == CharSequence.class) return String.valueOf(v);
        return Context.jsToJava(v, Object.class);
    }
}
