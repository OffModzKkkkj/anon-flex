// [MAHI68] Inspector — view hierarchy, object fields, field edits on the UI thread.
package com.anon.flex;

import android.app.Activity;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.os.Looper;
import android.text.TextUtils;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

final class Inspector {
    private Inspector() {}

    private static volatile ArrayList<java.lang.ref.WeakReference<View>> sViews = new ArrayList<java.lang.ref.WeakReference<View>>();

    static <T> T onUi(Activity a, final Callable<T> job) throws Exception {
        if (a == null) throw new IllegalStateException("no activity");
        if (Looper.myLooper() == Looper.getMainLooper()) {
            try {
                return job.call();
            } catch (Exception e) {
                throw e;
            } catch (Throwable t) {
                throw new RuntimeException(t);
            }
        }
        final Object[] box = new Object[2];
        final CountDownLatch latch = new CountDownLatch(1);
        a.runOnUiThread(new Runnable() {
            @Override
            public void run() {
                try {
                    box[0] = job.call();
                } catch (Throwable t) {
                    box[1] = t;
                } finally {
                    latch.countDown();
                }
            }
        });
        if (!latch.await(5, TimeUnit.SECONDS)) throw new RuntimeException("ui timeout");
        if (box[1] != null) {
            Throwable t = (Throwable) box[1];
            if (t instanceof Exception) throw (Exception) t;
            throw new RuntimeException(t);
        }
        @SuppressWarnings("unchecked")
        T out = (T) box[0];
        return out;
    }

    private static String simple(Class<?> c) {
        if (c == null) return "?";
        String n = c.getName();
        int i = n.lastIndexOf('.');
        return i >= 0 ? n.substring(i + 1) : n;
    }

    private static String resName(View v) {
        try {
            int id = v.getId();
            if (id == View.NO_ID) return "";
            return v.getResources().getResourceEntryName(id);
        } catch (Throwable t) {
            return "";
        }
    }

    private static String clean(String s, int max) {
        if (s == null) return null;
        s = s.replace('\n', ' ').replace('\r', ' ').trim();
        if (s.length() > max) return s.substring(0, max) + "...";
        return s;
    }

    private static String textOf(View v) {
        try {
            if (v instanceof TextView) {
                CharSequence cs = ((TextView) v).getText();
                if (cs != null && cs.length() > 0) return clean(cs.toString(), 100);
            }
            if (v instanceof ImageView) {
                CharSequence cd = v.getContentDescription();
                if (cd != null && cd.length() > 0) return "img:" + clean(cd.toString(), 80);
                return "img";
            }
            CharSequence cd = v.getContentDescription();
            if (cd != null && cd.length() > 0) return clean(cd.toString(), 80);
        } catch (Throwable ignored) {}
        return null;
    }

    private static int regAdd(ArrayList<java.lang.ref.WeakReference<View>> reg, View v) {
        reg.add(new java.lang.ref.WeakReference<View>(v));
        return reg.size() - 1;
    }

    private static void buildNode(StringBuilder sb, ArrayList<java.lang.ref.WeakReference<View>> reg,
                                  View v, int depth, int maxNodes, int[] count) {
        int id = regAdd(reg, v);
        count[0]++;
        sb.append('{');
        sb.append("\"id\":").append(id);
        sb.append(",\"cls\":").append(Json.quote(simple(v.getClass())));
        sb.append(",\"res\":").append(Json.quote(resName(v)));
        int[] loc = new int[2];
        try {
            v.getLocationOnScreen(loc);
        } catch (Throwable ignored) {}
        sb.append(",\"b\":[").append(loc[0]).append(',').append(loc[1]).append(',')
                .append(loc[0] + v.getWidth()).append(',').append(loc[1] + v.getHeight()).append(']');
        int vis = v.getVisibility();
        sb.append(",\"vis\":").append(vis == View.VISIBLE ? 0 : (vis == View.INVISIBLE ? 1 : 2));
        double alpha = Math.round(v.getAlpha() * 100.0) / 100.0;
        sb.append(",\"a\":").append(alpha);
        sb.append(",\"clk\":").append(v.isClickable() ? 1 : 0);
        sb.append(",\"en\":").append(v.isEnabled() ? 1 : 0);
        String text = textOf(v);
        if (text != null) sb.append(",\"text\":").append(Json.quote(text));
        int kids = v instanceof ViewGroup ? ((ViewGroup) v).getChildCount() : 0;
        sb.append(",\"kids\":").append(kids);

        boolean cut = false;
        if (v instanceof ViewGroup && depth < 64 && count[0] < maxNodes) {
            ViewGroup g = (ViewGroup) v;
            sb.append(",\"c\":[");
            boolean first = true;
            for (int i = 0; i < g.getChildCount(); i++) {
                if (count[0] >= maxNodes) {
                    cut = true;
                    break;
                }
                View ch = g.getChildAt(i);
                if (!first) sb.append(',');
                first = false;
                buildNode(sb, reg, ch, depth + 1, maxNodes, count);
            }
            sb.append(']');
        }
        if (cut) sb.append(",\"trunc\":1");
        sb.append('}');
    }

    static String hierarchy(final Activity a, final int maxNodes) throws Exception {
        return onUi(a, new Callable<String>() {
            public String call() {
                int max = maxNodes < 50 ? 50 : (maxNodes > 4000 ? 4000 : maxNodes);
                ArrayList<java.lang.ref.WeakReference<View>> reg = new ArrayList<java.lang.ref.WeakReference<View>>();
                View root = a.getWindow().getDecorView();
                StringBuilder sb = new StringBuilder(65536);
                int[] count = new int[]{0};
                buildNode(sb, reg, root, 0, max, count);
                sViews = reg;
                return sb.toString();
            }
        });
    }

    private static View viewById(int id) {
        ArrayList<java.lang.ref.WeakReference<View>> reg = sViews;
        if (reg == null || id < 0 || id >= reg.size()) return null;
        return reg.get(id).get();
    }

    private static String typeName(Class<?> t) {
        if (t == null) return "?";
        if (t.isArray()) return typeName(t.getComponentType()) + "[]";
        return t.getName();
    }

    static String describeValue(Object v) {
        if (v == null) return "null";
        try {
            if (v instanceof CharSequence) return clean(v.toString(), 200);
            if (v instanceof Number || v instanceof Boolean) return String.valueOf(v);
            if (v instanceof Character) return "'" + v + "'";
            if (v instanceof Enum) return simple(((Enum<?>) v).getDeclaringClass()) + "." + ((Enum<?>) v).name();
            if (v instanceof Class) return "class " + ((Class<?>) v).getName();
            if (v.getClass().isArray()) {
                int n = java.lang.reflect.Array.getLength(v);
                return "array[" + n + "] " + typeName(v.getClass().getComponentType());
            }
            if (v instanceof Drawable) {
                String extra = "";
                if (v instanceof ColorDrawable) {
                    extra = " #" + Integer.toHexString(((ColorDrawable) v).getColor());
                }
                return simple(v.getClass()) + extra;
            }
            if (v instanceof View) {
                return simple(v.getClass()) + "@" + Integer.toHexString(System.identityHashCode(v))
                        + (resName((View) v).length() > 0 ? " id=" + resName((View) v) : "");
            }
            return simple(v.getClass()) + "@" + Integer.toHexString(System.identityHashCode(v));
        } catch (Throwable t) {
            return "<err>";
        }
    }

    // ---- live object registry: navigate + edit arbitrary runtime objects --

    private static final Map<Integer, Object> sRefs = new LinkedHashMap<Integer, Object>(256, 0.75f, true) {
        private static final long serialVersionUID = 1L;
        @Override
        protected boolean removeEldestEntry(Map.Entry<Integer, Object> eldest) {
            return size() > 512;
        }
    };
    private static int sRefNext = 1;

    static synchronized int registerRef(Object o) {
        if (o == null) return 0;
        int id = sRefNext++;
        sRefs.put(id, o);
        return id;
    }

    static synchronized Object getRef(int id) {
        return sRefs.get(id);
    }

    static boolean isLeafValue(Object v) {
        if (v == null) return true;
        Class<?> c = v.getClass();
        return c == String.class || c == Boolean.class || c == Character.class
                || Number.class.isAssignableFrom(c) || c.isEnum() || c == Class.class;
    }

    private static JSONArray describeFields(Object obj, int max, boolean skipViewNoise) {
        return describeFields(obj, max, skipViewNoise, false);
    }

    private static JSONArray describeFields(Object obj, int max, boolean skipViewNoise, boolean putRefs) {
        JSONArray arr = new JSONArray();
        if (obj == null) return arr;
        try {
            HashSet<String> seen = new HashSet<String>();
            Class<?> c = obj.getClass();
            int levels = 0;
            while (c != null && c != Object.class && levels++ < 6 && arr.length() < max) {
                Field[] fs;
                try {
                    fs = c.getDeclaredFields();
                } catch (Throwable t) {
                    break;
                }
                for (Field f : fs) {
                    if (arr.length() >= max) break;
                    try {
                        if (Modifier.isStatic(f.getModifiers())) continue;
                        if (f.isSynthetic()) continue;
                        String name = f.getName();
                        if (!seen.add(name)) continue;
                        if (skipViewNoise && (name.equals("mParent") || name.equals("mChildren")
                                || name.equals("mAttachInfo") || name.equals("mOverlay"))) continue;
                        try {
                            f.setAccessible(true);
                        } catch (Throwable ignored) {}
                        JSONObject o = new JSONObject();
                        o.put("name", name);
                        o.put("type", typeName(f.getType()));
                        o.put("decl", c.getName());
                        o.put("mods", Modifier.toString(f.getModifiers()));
                        Object fv = null;
                        try {
                            fv = f.get(obj);
                            o.put("val", describeValue(fv));
                        } catch (Throwable t) {
                            o.put("val", "<" + t.getClass().getSimpleName() + ">");
                        }
                        if (putRefs && fv != null && !isLeafValue(fv)) {
                            try {
                                o.put("ref", registerRef(fv));
                            } catch (Throwable ignored) {}
                        }
                        arr.put(o);
                    } catch (Throwable ignored) {}
                }
                c = c.getSuperclass();
            }
        } catch (Throwable ignored) {}
        return arr;
    }

    private static void putSafe(JSONObject o, String k, Object v) {
        try {
            o.put(k, v == null ? "null" : v);
        } catch (Throwable ignored) {}
    }

    static String viewDetail(final Activity a, final int id) throws Exception {
        return onUi(a, new Callable<String>() {
            public String call() {
                try {
                    View v = viewById(id);
                    if (v == null) return "{\"error\":\"stale view id — refresh tree (\"}";
                    JSONObject root = new JSONObject();
                    JSONObject p = new JSONObject();
                    p.put("id", id);
                    p.put("cls", simple(v.getClass()));
                    p.put("fullClass", v.getClass().getName());
                    p.put("res", resName(v));
                    int vid = v.getId();
                    putSafe(p, "idHex", vid == View.NO_ID ? "NO_ID" : ("0x" + Integer.toHexString(vid)));
                    int[] loc = new int[2];
                    v.getLocationOnScreen(loc);
                    p.put("bounds", "[" + loc[0] + "," + loc[1] + "][" + (loc[0] + v.getWidth()) + "," + (loc[1] + v.getHeight()) + "]");
                    p.put("size", v.getWidth() + "x" + v.getHeight());
                    p.put("visibility", v.getVisibility() == View.VISIBLE ? "VISIBLE"
                            : (v.getVisibility() == View.INVISIBLE ? "INVISIBLE" : "GONE"));
                    p.put("alpha", Math.round(v.getAlpha() * 1000.0) / 1000.0);
                    p.put("enabled", v.isEnabled());
                    p.put("clickable", v.isClickable());
                    p.put("longClickable", v.isLongClickable());
                    p.put("focusable", v.isFocusable());
                    p.put("focused", v.isFocused());
                    p.put("selected", v.isSelected());
                    p.put("tag", describeValue(v.getTag()));
                    putSafe(p, "contentDescription", v.getContentDescription());
                    if (v instanceof TextView) {
                        TextView tv = (TextView) v;
                        putSafe(p, "text", clean(String.valueOf(tv.getText()), 400));
                        putSafe(p, "hint", tv.getHint() == null ? null : clean(String.valueOf(tv.getHint()), 200));
                        p.put("textSizePx", Math.round(tv.getTextSize() * 100.0) / 100.0);
                        putSafe(p, "textColor", "#" + Integer.toHexString(tv.getCurrentTextColor()));
                        putSafe(p, "typeface", tv.getTypeface() == null ? "default" : String.valueOf(tv.getTypeface().getStyle()));
                    }
                    if (v instanceof EditText) {
                        putSafe(p, "inputType", ((EditText) v).getInputType());
                    }
                    p.put("padding", v.getPaddingLeft() + "," + v.getPaddingTop() + "," + v.getPaddingRight() + "," + v.getPaddingBottom());
                    p.put("translation", Math.round(v.getTranslationX() * 10.0) / 10.0 + "," + Math.round(v.getTranslationY() * 10.0) / 10.0);
                    p.put("scale", Math.round(v.getScaleX() * 100.0) / 100.0 + "," + Math.round(v.getScaleY() * 100.0) / 100.0);
                    p.put("rotation", Math.round(v.getRotation() * 10.0) / 10.0);
                    p.put("elevation", Math.round(v.getElevation() * 10.0) / 10.0);
                    putSafe(p, "background", describeValue(v.getBackground()));
                    ViewGroup.LayoutParams lp = v.getLayoutParams();
                    if (lp != null) {
                        p.put("layoutParams", lp.width + "x" + lp.height + " (" + simple(lp.getClass()) + ")");
                    }
                    ViewParent par = v.getParent();
                    p.put("parent", par == null ? "null" : simple(par.getClass()));
                    if (v instanceof ViewGroup) p.put("childCount", ((ViewGroup) v).getChildCount());
                    root.put("view", p);
                    root.put("fields", describeFields(v, 160, true));
                    return root.toString();
                } catch (Throwable t) {
                    try {
                        return new JSONObject().put("error", String.valueOf(t)).toString();
                    } catch (Throwable ignored) {
                        return "{\"error\":\"view detail failed\"}";
                    }
                }
            }
        });
    }

    static String viewAction(final Activity a, final int id, final String action, final String value) throws Exception {
        return onUi(a, new Callable<String>() {
            public String call() {
                try {
                    View v = viewById(id);
                    if (v == null) return "{\"ok\":false,\"error\":\"stale view id\"}";
                    String act = action == null ? "" : action.trim();
                    if ("vis".equals(act)) {
                        int mode;
                        String val = value == null ? "" : value.trim();
                        if ("invisible".equals(val) || "1".equals(val)) mode = View.INVISIBLE;
                        else if ("gone".equals(val) || "2".equals(val)) mode = View.GONE;
                        else mode = View.VISIBLE;
                        v.setVisibility(mode);
                    } else if ("alpha".equals(act)) {
                        float f;
                        try {
                            f = Float.parseFloat(value);
                        } catch (Throwable t) {
                            f = 1f;
                        }
                        if (f < 0f) f = 0f;
                        if (f > 1f) f = 1f;
                        v.setAlpha(f);
                    } else if ("enabled".equals(act)) {
                        v.setEnabled(!"false".equals(value) && !"0".equals(value));
                    } else if ("reset".equals(act)) {
                        v.setVisibility(View.VISIBLE);
                        v.setAlpha(1f);
                    } else {
                        return "{\"ok\":false,\"error\":\"unknown action\"}";
                    }
                    JSONObject o = new JSONObject();
                    o.put("ok", true);
                    o.put("visibility", v.getVisibility());
                    o.put("alpha", v.getAlpha());
                    return o.toString();
                } catch (Throwable t) {
                    try {
                        return new JSONObject().put("ok", false).put("error", String.valueOf(t)).toString();
                    } catch (Throwable ignored) {
                        return "{\"ok\":false}";
                    }
                }
            }
        });
    }

    static String activityDetail(final Activity a) throws Exception {
        return onUi(a, new Callable<String>() {
            public String call() {
                try {
                    JSONObject root = new JSONObject();
                    JSONObject act = new JSONObject();
                    act.put("cls", a.getClass().getName());
                    act.put("fields", describeFields(a, 180, false));
                    root.put("activity", act);
                    android.app.Application app = a.getApplication();
                    if (app != null) {
                        JSONObject ao = new JSONObject();
                        ao.put("cls", app.getClass().getName());
                        ao.put("fields", describeFields(app, 180, false));
                        root.put("application", ao);
                    }
                    return root.toString();
                } catch (Throwable t) {
                    try {
                        return new JSONObject().put("error", String.valueOf(t)).toString();
                    } catch (Throwable ignored) {
                        return "{\"error\":\"activity detail failed\"}";
                    }
                }
            }
        });
    }

    private static Object convertValue(String raw, Class<?> type) {
        String s = raw == null ? "" : raw;
        if (type == String.class || type == CharSequence.class || type == Object.class) {
            if (s.equals("null")) return null;
            if (s.equals("empty")) return "";
            if (s.endsWith("s") && s.length() > 1) {
                String base = s.substring(0, s.length() - 1);
                if (base.matches("-?[0-9]+") || base.equals("true") || base.equals("false") || base.equals("null")) return base;
            }
            return s;
        }
        if (type == int.class || type == Integer.class) return Integer.valueOf(s.endsWith("L") ? s.substring(0, s.length() - 1) : s);
        if (type == long.class || type == Long.class) {
            String t = s.endsWith("L") || s.endsWith("l") ? s.substring(0, s.length() - 1) : s;
            return Long.valueOf(t);
        }
        if (type == float.class || type == Float.class) {
            String t = s.endsWith("f") || s.endsWith("F") ? s.substring(0, s.length() - 1) : s;
            return Float.valueOf(t);
        }
        if (type == double.class || type == Double.class) {
            String t = s.endsWith("d") || s.endsWith("D") ? s.substring(0, s.length() - 1) : s;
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
            return s.charAt(0);
        }
        if (type.isEnum()) {
            @SuppressWarnings({"unchecked", "rawtypes"})
            Object e = Enum.valueOf((Class<? extends Enum>) type, s);
            return e;
        }
        throw new IllegalArgumentException("unsupported field type " + type.getName());
    }

    static String setField(final Activity a, final String scope, final int viewId,
                           final String fieldName, final String value) throws Exception {
        return onUi(a, new Callable<String>() {
            public String call() {
                try {
                    if (fieldName == null || fieldName.length() == 0) {
                        return "{\"ok\":false,\"error\":\"empty field\"}";
                    }
                    Object target = resolveTarget(a, scope, viewId);
                    if (target == null) return "{\"ok\":false,\"error\":\"no target\"}";
                    Field found = null;
                    Class<?> c = target.getClass();
                    while (c != null && c != Object.class && found == null) {
                        try {
                            found = c.getDeclaredField(fieldName);
                        } catch (Throwable ignored) {}
                        c = c.getSuperclass();
                    }
                    if (found == null) return "{\"ok\":false,\"error\":\"field not found: " + fieldName + "\"}";
                    if (Modifier.isFinal(found.getModifiers())) {
                        return "{\"ok\":false,\"error\":\"final field refused\"}";
                    }
                    found.setAccessible(true);
                    Object parsed = convertValue(value, found.getType());
                    Object owner = Modifier.isStatic(found.getModifiers()) ? null : target;
                    found.set(owner, parsed);
                    JSONObject o = new JSONObject();
                    o.put("ok", true);
                    o.put("field", fieldName);
                    o.put("value", describeValue(found.get(owner)));
                    return o.toString();
                } catch (Throwable t) {
                    try {
                        return new JSONObject().put("ok", false).put("error", String.valueOf(t)).toString();
                    } catch (Throwable ignored) {
                        return "{\"ok\":false}";
                    }
                }
            }
        });
    }

    // ---- FLEX-style object explorer: targets, method call, clipboard ------

    private static Object resolveTarget(Activity a, String scope, int viewId) {
        String sc = scope == null ? "activity" : scope.trim();
        if (sc.startsWith("ref:")) {
            try {
                return getRef(Integer.parseInt(sc.substring(4)));
            } catch (Throwable t) {
                return null;
            }
        }
        if ("application".equals(sc)) return a.getApplication();
        if ("decor".equals(sc)) return a.getWindow() == null ? null : a.getWindow().getDecorView();
        if ("window".equals(sc)) return a.getWindow();
        if ("view".equals(sc)) return viewById(viewId);
        if ("resources".equals(sc)) return a.getResources();
        if ("classloader".equals(sc)) return a.getClassLoader();
        if ("contentresolver".equals(sc)) return a.getContentResolver();
        return a;
    }

    private static String sigOf(Method m) {
        StringBuilder sb = new StringBuilder();
        if (Modifier.isStatic(m.getModifiers())) sb.append("static ");
        sb.append(simple(m.getReturnType())).append(' ').append(m.getName()).append('(');
        Class<?>[] pts = m.getParameterTypes();
        for (int i = 0; i < pts.length; i++) {
            if (i > 0) sb.append(", ");
            sb.append(simple(pts[i]));
        }
        sb.append(')');
        return sb.toString();
    }

    private static JSONArray listMethods(Object target, int max) {
        JSONArray arr = new JSONArray();
        if (target == null) return arr;
        HashSet<String> seen = new HashSet<String>();
        Class<?> c = target.getClass();
        int levels = 0;
        while (c != null && c != Object.class && levels++ < 5 && arr.length() < max) {
            Method[] ms;
            try {
                ms = c.getDeclaredMethods();
            } catch (Throwable t) {
                break;
            }
            for (Method m : ms) {
                if (arr.length() >= max) break;
                try {
                    if (m.isSynthetic() || m.isBridge()) continue;
                    String sig = sigOf(m);
                    String key = c.getName() + "#" + m.getName() + "#" + sig;
                    if (!seen.add(key)) continue;
                    JSONObject o = new JSONObject();
                    o.put("name", m.getName());
                    o.put("sig", sig);
                    o.put("ret", typeName(m.getReturnType()));
                    o.put("decl", c.getName());
                    o.put("static", Modifier.isStatic(m.getModifiers()));
                    o.put("params", m.getParameterCount());
                    arr.put(o);
                } catch (Throwable ignored) {}
            }
            c = c.getSuperclass();
        }
        return arr;
    }

    private static String numStr(Object raw) {
        String s = String.valueOf(raw).trim();
        if (s.endsWith("L") || s.endsWith("l") || s.endsWith("f") || s.endsWith("F")
                || s.endsWith("d") || s.endsWith("D")) {
            s = s.substring(0, s.length() - 1);
        }
        return s;
    }

    private static Object convertArg(Object raw, Class<?> type) {
        if (raw == null || raw == JSONObject.NULL) {
            if (type.isPrimitive()) throw new IllegalArgumentException("null for primitive " + type.getName());
            return null;
        }
        if (type == String.class || type == CharSequence.class) return String.valueOf(raw);
        if (type == boolean.class || type == Boolean.class) {
            if (raw instanceof Boolean) return raw;
            String s = String.valueOf(raw).trim();
            if (s.equalsIgnoreCase("true") || s.equals("1")) return Boolean.TRUE;
            if (s.equalsIgnoreCase("false") || s.equals("0")) return Boolean.FALSE;
            throw new IllegalArgumentException("not boolean: " + s);
        }
        if (type == int.class || type == Integer.class) {
            return raw instanceof Number ? ((Number) raw).intValue() : Integer.valueOf(numStr(raw));
        }
        if (type == long.class || type == Long.class) {
            return raw instanceof Number ? ((Number) raw).longValue() : Long.valueOf(numStr(raw));
        }
        if (type == float.class || type == Float.class) {
            return raw instanceof Number ? ((Number) raw).floatValue() : Float.valueOf(numStr(raw));
        }
        if (type == double.class || type == Double.class) {
            return raw instanceof Number ? ((Number) raw).doubleValue() : Double.valueOf(numStr(raw));
        }
        if (type == short.class || type == Short.class) {
            return raw instanceof Number ? ((Number) raw).shortValue() : Short.valueOf(numStr(raw));
        }
        if (type == byte.class || type == Byte.class) {
            return raw instanceof Number ? ((Number) raw).byteValue() : Byte.valueOf(numStr(raw));
        }
        if (type == char.class || type == Character.class) {
            String s = String.valueOf(raw);
            if (s.length() == 0) throw new IllegalArgumentException("empty char");
            return s.charAt(0);
        }
        if (type.isEnum()) {
            @SuppressWarnings({"unchecked", "rawtypes"})
            Object e = Enum.valueOf((Class<? extends Enum>) type, String.valueOf(raw));
            return e;
        }
        if (type == Class.class) {
            try {
                return Class.forName(String.valueOf(raw), false, type.getClassLoader());
            } catch (Throwable t) {
                throw new IllegalArgumentException("class not found: " + raw);
            }
        }
        if (type.isInstance(raw)) return raw;
        if (type == Object.class) {
            if (raw instanceof JSONObject || raw instanceof JSONArray) return raw.toString();
            return raw;
        }
        throw new IllegalArgumentException("cannot convert " + raw.getClass().getSimpleName() + " to " + type.getName());
    }

    private static Object[] convertArgs(Object[] raw, Class<?>[] pts) {
        Object[] out = new Object[pts.length];
        for (int i = 0; i < pts.length; i++) out[i] = convertArg(raw[i], pts[i]);
        return out;
    }

    private static int scoreArg(Object raw, Class<?> t) {
        if (raw == null || raw == JSONObject.NULL) return t.isPrimitive() ? -100 : 0;
        if (t == boolean.class || t == Boolean.class) {
            if (raw instanceof Boolean) return 3;
            String s = String.valueOf(raw).trim();
            return (s.equalsIgnoreCase("true") || s.equalsIgnoreCase("false") || s.equals("1") || s.equals("0")) ? 2 : -100;
        }
        if (raw instanceof Number) {
            Number n = (Number) raw;
            boolean integral = n instanceof Integer || n instanceof Long || n instanceof Short || n instanceof Byte;
            if (integral && (t == int.class || t == Integer.class || t == long.class || t == Long.class
                    || t == short.class || t == Short.class || t == byte.class || t == Byte.class)) return 3;
            if (t == double.class || t == Double.class || t == float.class || t == Float.class) return 2;
            if (t == int.class || t == Integer.class || t == long.class || t == Long.class
                    || t == short.class || t == Short.class || t == byte.class || t == Byte.class) return 1;
            return -100;
        }
        if (raw instanceof String) {
            String s = (String) raw;
            if (t == String.class || t == CharSequence.class) return 3;
            if (t == char.class || t == Character.class) return s.length() == 1 ? 2 : -100;
            if (t.isEnum()) return 2;
            if (t == boolean.class || t == Boolean.class) return 2;
            if (t.isPrimitive() || t == Integer.class || t == Long.class || t == Float.class
                    || t == Double.class || t == Short.class || t == Byte.class) return 1;
            if (t == Class.class) return 1;
            return -100;
        }
        if (t.isInstance(raw)) return 3;
        if (raw instanceof JSONObject || raw instanceof JSONArray) return t == Object.class ? 2 : -100;
        return -100;
    }

    static String targetDetail(final Activity a, final String scope, final int viewId) throws Exception {
        return onUi(a, new Callable<String>() {
            public String call() {
                try {
                    Object target = resolveTarget(a, scope, viewId);
                    if (target == null) return "{\"error\":\"target not found\"}";
                    String sc = scope == null ? "activity" : scope;
                    JSONObject o = new JSONObject();
                    o.put("scope", sc);
                    o.put("cls", target.getClass().getName());
                    o.put("hash", Integer.toHexString(System.identityHashCode(target)));
                    o.put("desc", describeValue(target));
                    o.put("ref", registerRef(target));
                    boolean noise = "view".equals(sc) || "decor".equals(sc) || sc.startsWith("ref:");
                    o.put("fields", describeFields(target, 160, noise, true));
                    o.put("methods", listMethods(target, 220));
                    return o.toString();
                } catch (Throwable t) {
                    try {
                        return new JSONObject().put("error", String.valueOf(t)).toString();
                    } catch (Throwable ignored) {
                        return "{\"error\":\"target detail failed\"}";
                    }
                }
            }
        });
    }

    static String invokeTarget(final Activity a, final String scope, final int viewId,
                               final String methodName, final String argsJson) throws Exception {
        return onUi(a, new Callable<String>() {
            public String call() {
                try {
                    Object target = resolveTarget(a, scope, viewId);
                    if (target == null) return "{\"ok\":false,\"error\":\"target not found\"}";
                    String mn = methodName == null ? "" : methodName.trim();
                    if (mn.length() == 0) return "{\"ok\":false,\"error\":\"empty method name\"}";
                    String aj = argsJson == null ? "" : argsJson.trim();
                    JSONArray ja;
                    if (aj.length() == 0) ja = new JSONArray();
                    else if (aj.startsWith("[")) ja = new JSONArray(aj);
                    else {
                        ja = new JSONArray();
                        ja.put(aj);
                    }
                    Object[] rawArgs = new Object[ja.length()];
                    for (int i = 0; i < ja.length(); i++) rawArgs[i] = ja.isNull(i) ? null : ja.get(i);

                    Method best = null;
                    int bestScore = -1;
                    String lastErr = null;
                    Class<?> c = target.getClass();
                    while (c != null && c != Object.class) {
                        Method[] ms;
                        try {
                            ms = c.getDeclaredMethods();
                        } catch (Throwable t) {
                            break;
                        }
                        for (Method m : ms) {
                            if (m.isSynthetic() || m.isBridge()) continue;
                            if (!m.getName().equals(mn)) continue;
                            if (m.getParameterCount() != rawArgs.length) continue;
                            Class<?>[] pts = m.getParameterTypes();
                            int score = 0;
                            boolean ok = true;
                            for (int i = 0; i < pts.length; i++) {
                                int sc = scoreArg(rawArgs[i], pts[i]);
                                if (sc < 0) {
                                    ok = false;
                                    break;
                                }
                                score += sc;
                            }
                            if (!ok) continue;
                            try {
                                convertArgs(rawArgs, pts);
                            } catch (Throwable t) {
                                lastErr = String.valueOf(t);
                                continue;
                            }
                            if (score > bestScore) {
                                best = m;
                                bestScore = score;
                            }
                        }
                        c = c.getSuperclass();
                    }
                    if (best == null) {
                        JSONObject e = new JSONObject();
                        e.put("ok", false);
                        e.put("error", "no overload of " + mn + "/" + rawArgs.length
                                + (lastErr != null ? " (" + lastErr + ")" : ""));
                        return e.toString();
                    }
                    Object[] conv = convertArgs(rawArgs, best.getParameterTypes());
                    best.setAccessible(true);
                    Object ret;
                    try {
                        ret = best.invoke(Modifier.isStatic(best.getModifiers()) ? null : target, conv);
                    } catch (InvocationTargetException ite) {
                        Throwable cause = ite.getCause() == null ? ite : ite.getCause();
                        JSONObject e = new JSONObject();
                        e.put("ok", false);
                        e.put("error", "threw " + cause);
                        return e.toString();
                    }
                    JSONObject o = new JSONObject();
                    o.put("ok", true);
                    o.put("method", mn);
                    o.put("signature", sigOf(best));
                    o.put("type", typeName(best.getReturnType()));
                    if (best.getReturnType() == void.class) {
                        o.put("void", true);
                        o.put("result", "void");
                    } else {
                        o.put("result", describeValue(ret));
                        if (ret != null && !isLeafValue(ret)) o.put("ref", registerRef(ret));
                    }
                    return o.toString();
                } catch (Throwable t) {
                    try {
                        return new JSONObject().put("ok", false).put("error", String.valueOf(t)).toString();
                    } catch (Throwable ignored) {
                        return "{\"ok\":false}";
                    }
                }
            }
        });
    }
}
