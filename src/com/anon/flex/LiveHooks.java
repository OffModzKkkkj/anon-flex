// [MAHI68] LiveHooks — runtime hook install/update/remove, captured calls, instance tracker.
// Hooks live in the target process; the UI can change action JSON live (no restart).
package com.anon.flex;

import org.json.JSONArray;
import org.json.JSONObject;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

final class LiveHooks {
    private LiveHooks() {}

    private static final String TAG = "[MAHI68] AnonFlex/Live";
    private static final int MAX_CAPTURES = 40;
    private static final int MAX_INSTANCES = 200;
    private static final AtomicInteger sNextId = new AtomicInteger(1);
    private static final Map<Integer, Hook> sHooks = new ConcurrentHashMap<Integer, Hook>();
    private static final Map<String, List<JSONObject>> sInstances = new ConcurrentHashMap<String, List<JSONObject>>();
    private static final Map<String, List<XC_MethodHook.Unhook>> sCtorUnhooks = new ConcurrentHashMap<String, List<XC_MethodHook.Unhook>>();

    static final class Hook {
        final int id;
        final String clsName;
        final String methodName;
        final String params;
        final long created = System.currentTimeMillis();
        volatile JSONObject action = new JSONObject();
        final AtomicInteger hits = new AtomicInteger();
        volatile String last = "";
        volatile String error = "";
        final List<XC_MethodHook.Unhook> unhooks = Collections.synchronizedList(new ArrayList<XC_MethodHook.Unhook>());
        final List<JSONObject> captures = Collections.synchronizedList(new ArrayList<JSONObject>());

        Hook(int id, String clsName, String methodName, String params) {
            this.id = id;
            this.clsName = clsName;
            this.methodName = methodName;
            this.params = params;
        }
    }

    private static JSONObject err(String msg) {
        try {
            return new JSONObject().put("ok", false).put("error", msg == null ? "error" : msg);
        } catch (Throwable t) {
            return new JSONObject();
        }
    }

    private static String paramKey(JSONObject spec) {
        Object pv = spec.opt("params");
        if (pv == null || pv == JSONObject.NULL) return "*";
        if (pv instanceof JSONArray) {
            JSONArray a = (JSONArray) pv;
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < a.length(); i++) {
                if (sb.length() > 0) sb.append(',');
                sb.append(a.optString(i));
            }
            return sb.toString();
        }
        String s = String.valueOf(pv).trim();
        return s.length() == 0 ? "*" : s;
    }

    private static boolean paramsMatch(Method m, String params) {
        if (params == null || params.length() == 0 || "*".equals(params)) return true;
        String[] want = params.split(",");
        Class<?>[] pts = m.getParameterTypes();
        if (want.length != pts.length) return false;
        for (int i = 0; i < pts.length; i++) {
            String w = want[i].trim();
            if (w.length() == 0) continue;
            String full = pts[i].getName();
            String simple = pts[i].getSimpleName();
            if (!w.equals(full) && !w.equals(simple)) return false;
        }
        return true;
    }

    private static List<Method> selectMethods(Class<?> clazz, String name, String params) {
        List<Method> out = new ArrayList<Method>();
        Class<?> c = clazz;
        int levels = 0;
        while (c != null && c != Object.class && levels++ < 6) {
            Method[] ms;
            try {
                ms = c.getDeclaredMethods();
            } catch (Throwable t) {
                ms = null;
            }
            if (ms != null) {
                for (Method m : ms) {
                    try {
                        if (m.isSynthetic() || m.isBridge()) continue;
                        if (!"*".equals(name) && !m.getName().equals(name)) continue;
                        if (!paramsMatch(m, params)) continue;
                        out.add(m);
                    } catch (Throwable ignored) {}
                }
            }
            c = c.getSuperclass();
        }
        return out;
    }

    private static Object defaultValue(Class<?> t) {
        if (t == void.class) return null;
        if (t == boolean.class) return Boolean.FALSE;
        if (t == byte.class) return Byte.valueOf((byte) 0);
        if (t == short.class) return Short.valueOf((short) 0);
        if (t == char.class) return Character.valueOf('\0');
        if (t == int.class) return Integer.valueOf(0);
        if (t == long.class) return Long.valueOf(0L);
        if (t == float.class) return Float.valueOf(0f);
        if (t == double.class) return Double.valueOf(0d);
        return null;
    }

    private static String numStr(Object raw) {
        String s = String.valueOf(raw).trim();
        if (s.endsWith("L") || s.endsWith("l") || s.endsWith("f") || s.endsWith("F")
                || s.endsWith("d") || s.endsWith("D")) {
            s = s.substring(0, s.length() - 1);
        }
        return s;
    }

    private static Object coerce(Object raw, Class<?> type) {
        if (raw == null || raw == JSONObject.NULL) return defaultValue(type);
        if (type == String.class || type == CharSequence.class) return String.valueOf(raw);
        if (type == Object.class) {
            if (raw instanceof JSONObject || raw instanceof JSONArray) return raw.toString();
            return raw;
        }
        if (type == boolean.class || type == Boolean.class) {
            if (raw instanceof Boolean) return raw;
            String s = String.valueOf(raw).trim();
            if (s.equalsIgnoreCase("true") || s.equals("1")) return Boolean.TRUE;
            if (s.equalsIgnoreCase("false") || s.equals("0")) return Boolean.FALSE;
            throw new IllegalArgumentException("not boolean: " + s);
        }
        if (type == int.class || type == Integer.class) {
            return raw instanceof Number ? Integer.valueOf(((Number) raw).intValue()) : Integer.valueOf(numStr(raw));
        }
        if (type == long.class || type == Long.class) {
            return raw instanceof Number ? Long.valueOf(((Number) raw).longValue()) : Long.valueOf(numStr(raw));
        }
        if (type == float.class || type == Float.class) {
            return raw instanceof Number ? Float.valueOf(((Number) raw).floatValue()) : Float.valueOf(numStr(raw));
        }
        if (type == double.class || type == Double.class) {
            return raw instanceof Number ? Double.valueOf(((Number) raw).doubleValue()) : Double.valueOf(numStr(raw));
        }
        if (type == short.class || type == Short.class) {
            return raw instanceof Number ? Short.valueOf(((Number) raw).shortValue()) : Short.valueOf(numStr(raw));
        }
        if (type == byte.class || type == Byte.class) {
            return raw instanceof Number ? Byte.valueOf(((Number) raw).byteValue()) : Byte.valueOf(numStr(raw));
        }
        if (type == char.class || type == Character.class) {
            String s = String.valueOf(raw);
            if (s.length() == 0) throw new IllegalArgumentException("empty char");
            return Character.valueOf(s.charAt(0));
        }
        if (type.isEnum()) {
            @SuppressWarnings({"unchecked", "rawtypes"})
            Object e = Enum.valueOf((Class<? extends Enum>) type, String.valueOf(raw));
            return e;
        }
        if (type.isInstance(raw)) return raw;
        throw new IllegalArgumentException("cannot convert " + raw.getClass().getSimpleName() + " to " + type.getName());
    }

    private static void setFieldLive(Object target, String fieldName, Object raw) throws Throwable {
        if (target == null) throw new IllegalArgumentException("null target");
        Class<?> c = target.getClass();
        Field found = null;
        while (c != null && c != Object.class && found == null) {
            try {
                found = c.getDeclaredField(fieldName);
            } catch (Throwable ignored) {}
            c = c.getSuperclass();
        }
        if (found == null) throw new NoSuchFieldException(fieldName);
        if (Modifier.isStatic(found.getModifiers())) throw new IllegalArgumentException("static field refused");
        found.setAccessible(true);
        found.set(target, coerce(raw, found.getType()));
    }

    private static void applyBefore(Hook h, XC_MethodHook.MethodHookParam param, Method m, JSONObject act) throws Throwable {
        if (act == null) return;
        JSONObject args = act.optJSONObject("args");
        if (args != null) {
            Class<?>[] pts = m.getParameterTypes();
            JSONArray names = args.names();
            if (names != null) {
                for (int i = 0; i < names.length(); i++) {
                    String k = names.optString(i);
                    int idx;
                    try {
                        idx = Integer.parseInt(k);
                    } catch (Throwable t) {
                        continue;
                    }
                    if (idx < 0 || idx >= pts.length) continue;
                    param.args[idx] = coerce(args.opt(k), pts[idx]);
                }
            }
        }
        JSONObject sf = act.optJSONObject("setField");
        if (sf != null && param.thisObject != null) {
            JSONArray names = sf.names();
            if (names != null) {
                for (int i = 0; i < names.length(); i++) {
                    String fn = names.optString(i);
                    setFieldLive(param.thisObject, fn, sf.opt(fn));
                }
            }
        }
        boolean hasRet = act.has("return");
        boolean block = act.optBoolean("block", false);
        if (hasRet || block) {
            Class<?> rt = m.getReturnType();
            if (rt == void.class) {
                param.setResult(null);
            } else if (hasRet) {
                param.setResult(coerce(act.opt("return"), rt));
            } else {
                param.setResult(defaultValue(rt));
            }
            if (act.optBoolean("log", false)) {
                h.last = m.getName() + " -> " + Inspector.describeValue(param.getResult()) + " (live override)";
            }
        }
    }

    private static void record(Hook h, XC_MethodHook.MethodHookParam param, Method m, JSONObject act) {
        try {
            JSONObject c = new JSONObject();
            c.put("t", System.currentTimeMillis());
            String tname = Thread.currentThread().getName();
            c.put("thread", tname == null ? "" : tname);
            c.put("method", m.getName());
            Object self = param.thisObject;
            if (self != null) {
                c.put("this", Inspector.describeValue(self));
                if (!Inspector.isLeafValue(self)) c.put("thisRef", Inspector.registerRef(self));
            } else {
                c.put("this", "static");
            }
            JSONArray args = new JSONArray();
            Object[] pa = param.args;
            if (pa != null) {
                for (Object a : pa) args.put(Inspector.describeValue(a));
            }
            c.put("args", args);
            Throwable th = param.getThrowable();
            if (th != null) {
                c.put("threw", String.valueOf(th));
            } else {
                Object r = param.getResult();
                c.put("result", Inspector.describeValue(r));
                if (r != null && !Inspector.isLeafValue(r)) c.put("resultRef", Inspector.registerRef(r));
            }
            String line = m.getName() + "(" + args.toString() + ")" +
                    (th != null ? " threw " + th : " -> " + c.optString("result"));
            h.last = line;
            if (act != null && act.optBoolean("log", false)) {
                try {
                    XposedBridge.log(TAG + " " + h.clsName + "." + line);
                } catch (Throwable ignored) {}
            }
            List<JSONObject> caps = h.captures;
            synchronized (caps) {
                caps.add(c);
                while (caps.size() > MAX_CAPTURES) caps.remove(0);
            }
        } catch (Throwable t) {
            h.error = "capture: " + t;
        }
    }

    static synchronized String add(ClassLoader cl, String specJson) {
        try {
            if (cl == null) return err("no classloader").toString();
            JSONObject spec = new JSONObject(specJson == null ? "{}" : specJson);
            String clsName = spec.optString("class", "").trim();
            String methodName = spec.optString("method", "").trim();
            if (clsName.length() == 0 || methodName.length() == 0) {
                return err("class and method required").toString();
            }
            String params = paramKey(spec);
            JSONObject action = spec.optJSONObject("action");
            if (action == null) {
                action = new JSONObject();
                action.put("log", true);
            }
            Class<?> clazz = XposedHelpers.findClass(clsName, cl);
            if (clazz == null) return err("class not found: " + clsName).toString();
            List<Method> targets = selectMethods(clazz, methodName, params);
            if (targets.isEmpty()) return err("no method matches " + methodName + " (" + params + ")").toString();

            final int id = sNextId.getAndIncrement();
            final Hook h = new Hook(id, clsName, methodName, params);
            h.action = action;
            for (final Method m : targets) {
                try {
                    final JSONObject initial = action;
                    XC_MethodHook cb = new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            h.hits.incrementAndGet();
                            JSONObject act = h.action;
                            try {
                                applyBefore(h, param, m, act);
                            } catch (Throwable t) {
                                h.error = "before: " + t;
                            }
                        }

                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                record(h, param, m, h.action);
                            } catch (Throwable t) {
                                h.error = "after: " + t;
                            }
                        }
                    };
                    Class<?>[] pts = m.getParameterTypes();
                    Object[] hookArgs = new Object[pts.length + 1];
                    System.arraycopy(pts, 0, hookArgs, 0, pts.length);
                    hookArgs[hookArgs.length - 1] = cb;
                    XC_MethodHook.Unhook u = XposedHelpers.findAndHookMethod(m.getDeclaringClass(), m.getName(), hookArgs);
                    if (u != null) h.unhooks.add(u);
                } catch (Throwable t) {
                    h.error = "hook " + m.getName() + ": " + t;
                }
            }
            if (h.unhooks.isEmpty()) {
                return err("hook failed: " + (h.error.length() > 0 ? h.error : "no unhook")).toString();
            }
            boolean deoptRequested = false;
            try { deoptRequested = action.optBoolean("deopt", false); } catch (Throwable ignored) {}
            int deopted = 0;
            if (deoptRequested) {
                for (Method m : targets) if (deopt(m)) deopted++;
            }
            sHooks.put(id, h);
            JSONObject o = new JSONObject();
            o.put("ok", true);
            o.put("id", id);
            o.put("class", clsName);
            o.put("method", methodName);
            o.put("hooked", h.unhooks.size());
            if (deoptRequested) o.put("deopted", deopted);
            o.put("action", h.action);
            if (h.error.length() > 0) o.put("warning", h.error);
            return o.toString();
        } catch (Throwable t) {
            return err(String.valueOf(t)).toString();
        }
    }

    // XposedBridge.deoptimizeMethod(Member) — força o ART a sair do código inlinado/compilado
    // para que o hook volte a ser chamado (LSPlant/LSPosed). Chamado por reflexão: API opcional.
    private static boolean deopt(Method m) {
        if (m == null) return false;
        try {
            Method dm = XposedBridge.class.getMethod("deoptimizeMethod", java.lang.reflect.Member.class);
            dm.invoke(null, m);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    static String deoptTarget(ClassLoader cl, String clsName, String methodName, String params) {
        try {
            if (cl == null) return err("no classloader").toString();
            String cn = clsName == null ? "" : clsName.trim();
            String mn = methodName == null ? "" : methodName.trim();
            if (cn.length() == 0 || mn.length() == 0) return err("class and method required").toString();
            Class<?> clazz = XposedHelpers.findClass(cn, cl);
            if (clazz == null) return err("class not found: " + cn).toString();
            String pk = params == null || params.trim().length() == 0 ? "*" : params.trim();
            List<Method> targets = selectMethods(clazz, mn, pk);
            if (targets.isEmpty()) return err("no method matches " + mn + " (" + pk + ")").toString();
            int n = 0;
            for (Method m : targets) if (deopt(m)) n++;
            JSONObject o = new JSONObject();
            o.put("ok", true);
            o.put("class", cn);
            o.put("method", mn);
            o.put("params", pk);
            o.put("deopted", n);
            o.put("matched", targets.size());
            return o.toString();
        } catch (Throwable t) {
            return err(String.valueOf(t)).toString();
        }
    }

    static String update(int id, String actionJson) {
        try {
            Hook h = sHooks.get(id);
            if (h == null) return err("no hook id " + id).toString();
            JSONObject act = new JSONObject(actionJson == null ? "{}" : actionJson);
            h.action = act;
            JSONObject o = new JSONObject();
            o.put("ok", true);
            o.put("id", id);
            o.put("action", act);
            return o.toString();
        } catch (Throwable t) {
            return err(String.valueOf(t)).toString();
        }
    }

    static String remove(int id) {
        try {
            Hook h = sHooks.remove(id);
            if (h == null) return err("no hook id " + id).toString();
            int n = 0;
            synchronized (h.unhooks) {
                for (XC_MethodHook.Unhook u : h.unhooks) {
                    try {
                        u.unhook();
                        n++;
                    } catch (Throwable ignored) {}
                }
                h.unhooks.clear();
            }
            JSONObject o = new JSONObject();
            o.put("ok", true);
            o.put("id", id);
            o.put("unhooked", n);
            return o.toString();
        } catch (Throwable t) {
            return err(String.valueOf(t)).toString();
        }
    }

    static String list() {
        try {
            JSONArray arr = new JSONArray();
            for (Hook h : sHooks.values()) {
                JSONObject o = new JSONObject();
                o.put("id", h.id);
                o.put("class", h.clsName);
                o.put("method", h.methodName);
                o.put("params", h.params);
                o.put("action", h.action);
                o.put("hits", h.hits.get());
                o.put("captures", h.captures.size());
                o.put("last", h.last);
                long age = System.currentTimeMillis() - h.created;
                if (h.hits.get() == 0 && age > 2000 && h.error.length() == 0) {
                    o.put("warning", "0 hits em " + (age / 1000) + "s: metodo nao chamado ou inlinado; use deopt ou reset dexopt");
                }
                if (h.error.length() > 0) o.put("error", h.error);
                arr.put(o);
            }
            JSONObject root = new JSONObject();
            root.put("hooks", arr);
            root.put("count", arr.length());
            return root.toString();
        } catch (Throwable t) {
            return err(String.valueOf(t)).toString();
        }
    }

    static String captures(int id, int max) {
        try {
            Hook h = sHooks.get(id);
            if (h == null) return err("no hook id " + id).toString();
            if (max <= 0) max = 20;
            if (max > MAX_CAPTURES) max = MAX_CAPTURES;
            JSONArray arr = new JSONArray();
            synchronized (h.captures) {
                int start = Math.max(0, h.captures.size() - max);
                for (int i = start; i < h.captures.size(); i++) arr.put(h.captures.get(i));
            }
            JSONObject o = new JSONObject();
            o.put("ok", true);
            o.put("id", id);
            o.put("captures", arr);
            return o.toString();
        } catch (Throwable t) {
            return err(String.valueOf(t)).toString();
        }
    }

    // ---- instance tracker (object discovery for FLEX-style live edit) -----

    static synchronized String track(ClassLoader cl, String clsName) {
        try {
            if (cl == null) return err("no classloader").toString();
            clsName = clsName == null ? "" : clsName.trim();
            if (clsName.length() == 0) return err("class required").toString();
            if (!sInstances.containsKey(clsName)) {
                Class<?> clazz = XposedHelpers.findClass(clsName, cl);
                if (clazz == null) return err("class not found: " + clsName).toString();
                final String key = clsName;
                final List<XC_MethodHook.Unhook> us = Collections.synchronizedList(new ArrayList<XC_MethodHook.Unhook>());
                java.util.Set<XC_MethodHook.Unhook> hooked = XposedBridge.hookAllConstructors(clazz, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            Object self = param.thisObject;
                            if (self == null) return;
                            int ref = Inspector.registerRef(self);
                            JSONObject item = new JSONObject();
                            item.put("ref", ref);
                            item.put("cls", key);
                            item.put("desc", Inspector.describeValue(self));
                            item.put("t", System.currentTimeMillis());
                            List<JSONObject> list = sInstances.get(key);
                            if (list == null) {
                                list = Collections.synchronizedList(new ArrayList<JSONObject>());
                                sInstances.put(key, list);
                            }
                            synchronized (list) {
                                list.add(item);
                                while (list.size() > MAX_INSTANCES) list.remove(0);
                            }
                        } catch (Throwable ignored) {}
                    }
                });
                if (hooked != null) {
                    synchronized (us) {
                        us.addAll(hooked);
                    }
                }
                if (us.isEmpty()) return err("no constructors hooked for " + clsName).toString();
                sCtorUnhooks.put(clsName, us);
                sInstances.putIfAbsent(clsName, Collections.synchronizedList(new ArrayList<JSONObject>()));
            }
            return instances(clsName, "list");
        } catch (Throwable t) {
            return err(String.valueOf(t)).toString();
        }
    }

    static String instances(String clsName, String action) {
        try {
            clsName = clsName == null ? "" : clsName.trim();
            if (clsName.length() == 0) return err("class required").toString();
            List<JSONObject> list = sInstances.get(clsName);
            if ("clear".equals(action)) {
                if (list != null) {
                    synchronized (list) {
                        list.clear();
                    }
                }
                JSONObject o = new JSONObject();
                o.put("ok", true);
                o.put("cls", clsName);
                o.put("count", 0);
                return o.toString();
            }
            JSONArray arr = new JSONArray();
            if (list != null) {
                synchronized (list) {
                    for (JSONObject item : list) {
                        Object ref = Inspector.getRef(item.optInt("ref", 0));
                        if (ref != null) arr.put(item);
                    }
                }
            }
            JSONObject o = new JSONObject();
            o.put("ok", true);
            o.put("cls", clsName);
            o.put("tracked", sInstances.containsKey(clsName));
            o.put("count", arr.length());
            o.put("items", arr);
            return o.toString();
        } catch (Throwable t) {
            return err(String.valueOf(t)).toString();
        }
    }
}
