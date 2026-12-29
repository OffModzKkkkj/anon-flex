// [MAHI68] HookBridge — API for injected hook code (dex compiled on-device, loaded by JsonHooks).
// Injected classes call HookBridge.take(value) to replace the hooked method's result.
// v2: runtime context (arg/self/method/phase/callOriginal/findClass/fields/call), same surface as the JS hook API.
package com.anon.flex;

import de.robv.android.xposed.XposedHelpers;

import java.lang.reflect.Method;

public final class HookBridge {
    private HookBridge() {}

    public static final Object CONTINUE = new Object();

    public static final class Result {
        public final Object value;
        Result(Object v) { this.value = v; }
    }

    public static Result take(Object value) { return new Result(value); }
    public static Result replace(Object value) { return new Result(value); }
    public static void log(String msg) { Alog.event("dexhook", msg); }
    public static void log(Object msg) { log(String.valueOf(msg)); }

    private static final class Ctx {
        final Object thiz;
        final Object[] args;
        final Method method;
        final String phase;
        final Object result;
        final ClassLoader loader;
        final de.robv.android.xposed.XC_MethodHook.MethodHookParam param;

        Ctx(Object thiz, Object[] args, Method method, String phase, Object result,
            de.robv.android.xposed.XC_MethodHook.MethodHookParam param) {
            this.thiz = thiz;
            this.args = args == null ? new Object[0] : args;
            this.method = method;
            this.phase = phase == null ? "before" : phase;
            this.result = result;
            this.param = param;
            ClassLoader cl = null;
            try { if (method != null) cl = method.getDeclaringClass().getClassLoader(); } catch (Throwable ignored) {}
            if (cl == null) cl = HookBridge.class.getClassLoader();
            this.loader = cl;
        }
    }

    private static final ThreadLocal<Ctx> sCtx = new ThreadLocal<Ctx>();

    static void begin(Object thiz, Object[] args, Method method, String phase, Object result,
                      de.robv.android.xposed.XC_MethodHook.MethodHookParam param) {
        sCtx.set(new Ctx(thiz, args, method, phase, result, param));
    }

    static void end() { sCtx.remove(); }

    private static Ctx ctx() { return sCtx.get(); }

    public static boolean active() { return sCtx.get() != null; }
    public static Object self() { Ctx c = ctx(); return c == null ? null : c.thiz; }
    public static Object[] args() { Ctx c = ctx(); return c == null ? new Object[0] : c.args; }
    public static int argCount() { Ctx c = ctx(); return c == null ? 0 : c.args.length; }
    public static Object arg(int i) { Ctx c = ctx(); return (c != null && i >= 0 && i < c.args.length) ? c.args[i] : null; }
    public static void setArg(int i, Object v) { Ctx c = ctx(); if (c != null && i >= 0 && i < c.args.length) c.args[i] = v; }
    public static String phase() { Ctx c = ctx(); return c == null ? "" : c.phase; }
    public static boolean isBefore() { Ctx c = ctx(); return c != null && c.phase.startsWith("b"); }
    public static String method() {
        Ctx c = ctx();
        if (c == null || c.method == null) return "";
        return c.method.getDeclaringClass().getName() + "." + c.method.getName();
    }
    public static Object result() {
        Ctx c = ctx();
        if (c == null) return null;
        if (!c.phase.startsWith("b")) return c.param != null ? c.param.getResult() : c.result;
        return c.param != null ? c.param.getResult() : null;
    }
    public static void setResult(Object v) { Ctx c = ctx(); if (c != null && c.param != null) c.param.setResult(v); }

    // executa o método original por baixo dos hooks; no before devolve o retorno real, no after devolve o resultado atual
    public static Object callOriginal() throws Throwable {
        Ctx c = ctx();
        if (c == null) return null;
        if (!c.phase.startsWith("b")) return c.param != null ? c.param.getResult() : c.result;
        return invokeOriginal(c.method, c.thiz, c.args);
    }

    static Object invokeOriginal(Method m, Object thiz, Object[] args) throws Throwable {
        if (m == null) return null;
        Class<?> xb = Class.forName("de.robv.android.xposed.XposedBridge", true, HookBridge.class.getClassLoader());
        Method inv = xb.getDeclaredMethod("invokeOriginalMethod", java.lang.reflect.Member.class, Object.class, Object[].class);
        inv.setAccessible(true);
        try {
            return inv.invoke(null, m, thiz, args == null ? new Object[0] : args);
        } catch (java.lang.reflect.InvocationTargetException ite) {
            Throwable cause = ite.getCause();
            if (cause != null) throw cause;
            throw ite;
        }
    }

    public static Class<?> findClass(String name) {
        Ctx c = ctx();
        ClassLoader cl = c == null ? HookBridge.class.getClassLoader() : c.loader;
        try { return Class.forName(name, false, cl); } catch (Throwable t) { log("findClass " + name + ": " + t); return null; }
    }

    // âncora dex -> métodos do app alvo (mesmo cache do JS)
    public static String[] find(String anchor) {
        try {
            java.util.List<DexFind.Match> ms = JsonHooks.findCached(JsonHooks.apkPath(), anchor == null ? "" : anchor.trim(), false, 12);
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

    public static Object getField(Object o, String n) {
        try { return XposedHelpers.getObjectField(o, n); } catch (Throwable t) { log("getField " + n + ": " + t); return null; }
    }
    public static void setField(Object o, String n, Object v) {
        try { XposedHelpers.setObjectField(o, n, v); } catch (Throwable t) { log("setField " + n + ": " + t); }
    }
    public static Object call(Object o, String name, Object... args) {
        try { return XposedHelpers.callMethod(o, name, args == null ? new Object[0] : args); }
        catch (Throwable t) { log("call " + name + ": " + t); return null; }
    }
    public static String str(Object o) { return o == null ? "null" : String.valueOf(o); }
}
