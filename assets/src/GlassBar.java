// [MAHI68] GlassBar — nav bar de vidro (glass) injetada no app alvo pelo mod do ANON Flex.
// action "glass:nav" em Activity.onResume: acha a tab_bar, captura o conteúdo atrás dela
// num RenderNode, aplica blur + saturação + lente AGSL (refração nas bordas) e desenha
// a cápsula translúcida com brilho/borda. Parâmetros vêm de unit.args (mod editor).
package com.anon.flex;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.RenderEffect;
import android.graphics.RenderNode;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.ViewTreeObserver;
import android.view.Window;

import org.json.JSONObject;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.WeakHashMap;

import de.robv.android.xposed.XposedBridge;

final class GlassBar {
    private static final String TAG = "AnonFlex/Glass";
    // defaults do Instagram; o mod sobrescreve por args: pkg, bar_ids, tab_ids, source_ids
    private static final String[] BAR_IDS = {"tab_bar", "ls_nav_bar"};
    private static final String[] TAB_IDS = {
            "feed_tab", "clips_tab", "creation_tab", "direct_tab", "search_tab", "profile_tab"
    };
    // views de conteúdo atrás da barra (fonte do backdrop); se não achar, usa irmãos antes da barra
    private static final String[] SOURCE_IDS = {
            "swipeable_tab_view_pager", "layout_container_main", "layout_container_main_wrapper"
    };
    // views do Reels full-screen; enquanto visíveis o vidro sai da tab_bar e o layout nativo fica igual
    private static final String[] REELS_IDS = {
            "clips_viewer_view_pager", "clips_video_container"
    };
    // tick do vigia: com a barra ativa reaplica se o app trocar o background;
    // sem barra ainda, procura enquanto a activity estiver visivel (sem limite de tentativas curto)
    private static final long TICK_ACTIVE = 500L;
    private static final long TICK_CHANGED = 120L;
    private static final long TICK_SEARCH = 300L;
    private static final long TICK_HIDDEN = 600L;
    private static final WeakHashMap<View, Drawable> sOrig = new WeakHashMap<View, Drawable>();
    private static final WeakHashMap<View, Drawable> sApplied = new WeakHashMap<View, Drawable>();
    private static final WeakHashMap<View, Boolean> sWatched = new WeakHashMap<View, Boolean>();
    private static final WeakHashMap<View, Long> sLogAt = new WeakHashMap<View, Long>();
    // estabilidade do background do app: so reaplica o vidro depois que o app parou de trocar
    // o background (transicao de aba / Reels faz requestLayout; nao brigar com a animacao)
    private static final WeakHashMap<View, Drawable> sSeenBg = new WeakHashMap<View, Drawable>();
    private static final WeakHashMap<View, Long> sSeenAt = new WeakHashMap<View, Long>();
    private static final long SETTLE_MS = 450L;
    private static final WeakHashMap<Activity, Session> sSessions = new WeakHashMap<Activity, Session>();
    // estado do Reels por barra: evita trocar background no meio da transicao (video encolhendo)
    private static final WeakHashMap<View, Boolean> sReelsOn = new WeakHashMap<View, Boolean>();
    private static final WeakHashMap<View, Long> sReelsAt = new WeakHashMap<View, Long>();
    private static final long REELS_SETTLE_MS = 360L;
    private static final WeakHashMap<Application, Boolean> sAppHooked = new WeakHashMap<Application, Boolean>();
    private static volatile Params sLastParams = null;
    private static volatile Handler sMainHandler = null;

    // AGSL lens: dobra a imagem perto da borda da cápsula (mesmo perfil do InstaGlass)
    private static final String REFRACTION_AGSL =
            "uniform shader content;\n" +
            "uniform float2 size;\n" +
            "uniform float2 offset;\n" +
            "uniform float4 cornerRadii;\n" +
            "uniform float refractionHeight;\n" +
            "uniform float refractionAmount;\n" +
            "uniform float depthEffect;\n" +
            "float radiusAt(float2 coord, float4 radii) {\n" +
            "    if (coord.x >= 0.0) {\n" +
            "        if (coord.y <= 0.0) return radii.y;\n" +
            "        else return radii.z;\n" +
            "    } else {\n" +
            "        if (coord.y <= 0.0) return radii.x;\n" +
            "        else return radii.w;\n" +
            "    }\n" +
            "}\n" +
            "float sdRoundedRect(float2 coord, float2 halfSize, float radius) {\n" +
            "    float2 cornerCoord = abs(coord) - (halfSize - float2(radius));\n" +
            "    float outside = length(max(cornerCoord, 0.0)) - radius;\n" +
            "    float inside = min(max(cornerCoord.x, cornerCoord.y), 0.0);\n" +
            "    return outside + inside;\n" +
            "}\n" +
            "float2 gradSdRoundedRect(float2 coord, float2 halfSize, float radius) {\n" +
            "    float2 cornerCoord = abs(coord) - (halfSize - float2(radius));\n" +
            "    if (cornerCoord.x >= 0.0 || cornerCoord.y >= 0.0) {\n" +
            "        return sign(coord) * normalize(max(cornerCoord, 0.0));\n" +
            "    } else {\n" +
            "        float gradX = step(cornerCoord.y, cornerCoord.x);\n" +
            "        return sign(coord) * float2(gradX, 1.0 - gradX);\n" +
            "    }\n" +
            "}\n" +
            "float circleMap(float x) {\n" +
            "    return 1.0 - sqrt(1.0 - x * x);\n" +
            "}\n" +
            "half4 main(float2 coord) {\n" +
            "    float2 halfSize = size * 0.5;\n" +
            "    float2 centeredCoord = (coord + offset) - halfSize;\n" +
            "    float radius = radiusAt(centeredCoord, cornerRadii);\n" +
            "    float sd = sdRoundedRect(centeredCoord, halfSize, radius);\n" +
            "    if (-sd >= refractionHeight) {\n" +
            "        return content.eval(coord);\n" +
            "    }\n" +
            "    sd = min(sd, 0.0);\n" +
            "    float d = circleMap(1.0 - -sd / refractionHeight) * refractionAmount;\n" +
            "    float gradRadius = min(radius * 1.5, min(halfSize.x, halfSize.y));\n" +
            "    float2 grad = normalize(gradSdRoundedRect(centeredCoord, halfSize, gradRadius) + depthEffect * normalize(centeredCoord));\n" +
            "    float2 refractedCoord = coord + d * grad;\n" +
            "    return content.eval(refractedCoord);\n" +
            "}";

    private GlassBar() {}

    // parâmetros ajustáveis pelo mod (unit.args); defaults = vidro visível
    static final class Params {
        float blur = 22f;      // dp
        float sat = 2.0f;      // saturação
        float lensH = 20f;     // dp, altura da refração
        float lensA = -12f;    // dp, força da refração (negativo dobra pra dentro)
        float depth = 1.0f;
        float insetH = 10f;    // dp
        float insetV = 4f;     // dp
        float rim = 0.72f;     // 0..1 alpha da borda
        float sheen = 1.0f;    // multiplicador do brilho superior
        float tint = 1.0f;     // multiplicador da tinta
        // personalização por app/situação (args do mod)
        String pkg = "";           // pacote alvo; vazio = pacote da activity
        String barIdsArg = "";     // ids separados por vírgula; vazio = defaults
        String tabIdsArg = "";
        String sourceIdsArg = "";
        String reelsIdsArg = "";
        boolean reelsGlass = true;  // true = mantém o vidro no Reels (padrão); false = restaura o original
        int[] barIdArr = new int[0];
        int[] tabIdArr = new int[0];
        int[] sourceIdArr = new int[0];
        int[] reelsIdArr = new int[0];

        static Params parse(JSONObject o) {
            Params p = new Params();
            if (o == null) return p;
            p.blur = num(o, "blur", p.blur, 0f, 80f);
            p.sat = num(o, "sat", p.sat, 0f, 5f);
            p.lensH = num(o, "lens_h", p.lensH, 0f, 80f);
            p.lensA = num(o, "lens_a", p.lensA, -40f, 40f);
            p.depth = num(o, "depth", p.depth, 0f, 3f);
            p.insetH = num(o, "inset_h", p.insetH, 0f, 40f);
            p.insetV = num(o, "inset_v", p.insetV, 0f, 40f);
            p.rim = num(o, "rim", p.rim, 0f, 1f);
            p.sheen = num(o, "sheen", p.sheen, 0f, 2f);
            p.tint = num(o, "tint", p.tint, 0f, 2f);
            p.pkg = str(o, "pkg", "");
            p.barIdsArg = str(o, "bar_ids", "");
            p.tabIdsArg = str(o, "tab_ids", "");
            p.sourceIdsArg = str(o, "source_ids", "");
            p.reelsIdsArg = str(o, "reels_ids", "");
            try { p.reelsGlass = o == null || o.optBoolean("reels_glass", true); } catch (Throwable ignored) {}
            return p;
        }

        private static String str(JSONObject o, String k, String def) {
            try {
                if (o == null || !o.has(k)) return def;
                String s = o.optString(k, def);
                return s == null ? def : s.trim();
            } catch (Throwable t) {
                return def;
            }
        }

        boolean matchesPkg(Activity a) {
            if (a == null) return false;
            String eff = pkg.length() > 0 ? pkg : a.getPackageName();
            return eff.equals(a.getPackageName());
        }

        // resolve os ids do app uma vez por apply (params é recriado a cada onResume)
        void resolve(Resources res, String activityPkg) {
            if (pkg.length() == 0) pkg = activityPkg == null ? "" : activityPkg;
            barIdArr = ids(res, barIdsArg, BAR_IDS);
            tabIdArr = ids(res, tabIdsArg, TAB_IDS);
            sourceIdArr = ids(res, sourceIdsArg, SOURCE_IDS);
            reelsIdArr = ids(res, reelsIdsArg, REELS_IDS);
        }

        private int[] ids(Resources res, String csv, String[] def) {
            String[] names = def;
            if (csv != null && csv.length() > 0) {
                String[] parts = csv.split(",");
                java.util.List<String> ok = new ArrayList<String>();
                for (int i = 0; i < parts.length; i++) {
                    String s = parts[i].trim();
                    if (s.length() > 0 && s.matches("[A-Za-z0-9_]+")) ok.add(s);
                }
                if (!ok.isEmpty()) names = ok.toArray(new String[0]);
            }
            int[] out = new int[names.length];
            for (int i = 0; i < names.length; i++) {
                try { out[i] = res.getIdentifier(names[i], "id", pkg); } catch (Throwable ignored) { out[i] = 0; }
            }
            return out;
        }

        private static float num(JSONObject o, String k, float def, float lo, float hi) {
            try {
                if (!o.has(k)) return def;
                float f = (float) o.optDouble(k, def);
                if (Float.isNaN(f) || Float.isInfinite(f)) return def;
                return Math.max(lo, Math.min(hi, f));
            } catch (Throwable t) {
                return def;
            }
        }

        boolean same(Params o) {
            if (o == null) return false;
            return blur == o.blur && sat == o.sat && lensH == o.lensH && lensA == o.lensA
                    && depth == o.depth && insetH == o.insetH && insetV == o.insetV
                    && rim == o.rim && sheen == o.sheen && tint == o.tint
                    && pkg.equals(o.pkg) && barIdsArg.equals(o.barIdsArg)
                    && tabIdsArg.equals(o.tabIdsArg) && sourceIdsArg.equals(o.sourceIdsArg)
                    && reelsIdsArg.equals(o.reelsIdsArg) && reelsGlass == o.reelsGlass;
        }

        String summary() {
            return "pkg=" + pkg + " blur=" + blur + " sat=" + sat + " lensH=" + lensH + " lensA=" + lensA
                    + " depth=" + depth + " inset=" + insetH + "/" + insetV
                    + " rim=" + rim + " sheen=" + sheen + " tint=" + tint
                    + " reels=" + (reelsGlass ? "on" : "off");
        }
    }

    static final class Session {
        private final WeakReference<Activity> activityRef;
        volatile Params params;
        volatile boolean paused;
        volatile boolean dead;
        boolean scheduled;
        boolean notFoundLogged;
        int misses;
        final Runnable tick;

        Session(final Activity a, Params p) {
            this.activityRef = new WeakReference<Activity>(a);
            this.params = p;
            this.tick = new Runnable() {
                @Override
                public void run() {
                    GlassBar.tick(Session.this);
                }
            };
        }

        Activity activity() {
            return activityRef.get();
        }
    }

    static void apply(final Activity a) {
        apply(a, null);
    }

    static void apply(final Activity a, JSONObject args) {
        if (a == null) return;
        if (a.isFinishing() || a.isDestroyed()) return;
        final Params params = Params.parse(args);
        if (params.pkg.length() > 0 && !params.pkg.equals(a.getPackageName())) return;
        params.resolve(a.getResources(), a.getPackageName());
        sLastParams = params;
        hookLifecycle(a);
        Session s;
        synchronized (sSessions) {
            s = sSessions.get(a);
            if (s == null) {
                s = new Session(a, params);
                sSessions.put(a, s);
            } else {
                s.params = params;
            }
        }
        startTick(s, 0L);
    }

    // Callbacks de lifecycle do proprio app: mantem o vigia vivo enquanto a activity
    // esta em primeiro plano e o desliga em pause/destroy (sem depender so do onResume).
    private static void hookLifecycle(Activity a) {
        final Application app = a.getApplication();
        if (app == null) return;
        synchronized (sAppHooked) {
            if (sAppHooked.containsKey(app)) return;
            sAppHooked.put(app, Boolean.TRUE);
        }
        try {
            app.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
                @Override public void onActivityCreated(Activity activity, Bundle b) {}
                @Override public void onActivityStarted(Activity activity) {}
                @Override public void onActivityResumed(Activity activity) {
                    Params cur = sLastParams;
                    if (cur == null || !cur.matchesPkg(activity)) return;
                    Session s;
                    synchronized (sSessions) { s = sSessions.get(activity); }
                    if (s == null) {
                        Params p = sLastParams;
                        if (p == null) return;
                        synchronized (sSessions) {
                            s = sSessions.get(activity);
                            if (s == null) {
                                s = new Session(activity, p);
                                sSessions.put(activity, s);
                            }
                        }
                    }
                    startTick(s, 0L);
                }
                @Override public void onActivityPaused(Activity activity) {
                    pauseSession(activity);
                }
                @Override public void onActivityStopped(Activity activity) {}
                @Override public void onActivitySaveInstanceState(Activity activity, Bundle b) {}
                @Override public void onActivityDestroyed(Activity activity) {
                    removeSession(activity);
                }
            });
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": lifecycle falhou " + t);
        }
    }

    private static Handler mainHandler() {
        Handler h = sMainHandler;
        if (h == null) {
            synchronized (GlassBar.class) {
                h = sMainHandler;
                if (h == null) {
                    h = new Handler(Looper.getMainLooper());
                    sMainHandler = h;
                }
            }
        }
        return h;
    }

    private static void startTick(final Session s, long delay) {
        synchronized (s) {
            if (s.dead) return;
            s.paused = false;
            if (s.scheduled) return;
            s.scheduled = true;
        }
        mainHandler().postDelayed(s.tick, delay);
    }

    private static void scheduleNext(final Session s, long delay) {
        synchronized (s) {
            if (s.dead || s.paused || s.scheduled) return;
            s.scheduled = true;
        }
        mainHandler().postDelayed(s.tick, delay);
    }

    private static void pauseSession(Activity a) {
        Session s;
        synchronized (sSessions) { s = sSessions.get(a); }
        if (s == null) return;
        synchronized (s) {
            s.paused = true;
            if (s.scheduled) {
                s.scheduled = false;
                mainHandler().removeCallbacks(s.tick);
            }
        }
    }

    private static void removeSession(Activity a) {
        Session s;
        synchronized (sSessions) { s = sSessions.remove(a); }
        if (s == null) return;
        synchronized (s) {
            s.dead = true;
            if (s.scheduled) {
                s.scheduled = false;
                mainHandler().removeCallbacks(s.tick);
            }
        }
    }

    private static void tick(Session s) {
        synchronized (s) {
            s.scheduled = false;
            if (s.dead || s.paused) return;
        }
        long next = TICK_ACTIVE;
        try {
            Activity a = s.activity();
            if (a == null) {
                synchronized (s) {
                    s.dead = true;
                    if (s.scheduled) {
                        s.scheduled = false;
                        mainHandler().removeCallbacks(s.tick);
                    }
                }
                return;
            }
            if (a.isFinishing() || a.isDestroyed()) {
                removeSession(a);
                return;
            }
            if (!windowVisible(a)) {
                next = TICK_HIDDEN;
            } else {
                View bar = findBar(a, s.params);
                if (bar == null) {
                    // busca com backoff: atividades sem tab_bar (stories, DM, ajustes)
                    // nao ficam varrendo a arvore a cada 300ms para sempre
                    s.misses = Math.min(12, s.misses + 1);
                    next = Math.min(1800L, TICK_SEARCH + s.misses * 150L);
                    if (!s.notFoundLogged) {
                        s.notFoundLogged = true;
                        XposedBridge.log(TAG + ": tab_bar ainda nao encontrada em " + a.getClass().getName());
                    }
                } else {
                    s.notFoundLogged = false;
                    s.misses = 0;
                    boolean changed = style(a, bar, s.params);
                    next = changed ? TICK_CHANGED : TICK_ACTIVE;
                }
            }
        } catch (Throwable t) {
            next = 1000L;
            XposedBridge.log(TAG + ": tick falhou " + t);
        }
        scheduleNext(s, next);
    }

    private static boolean windowVisible(Activity a) {
        try {
            Window w = a.getWindow();
            if (w == null) return false;
            View decor = w.getDecorView();
            return decor != null && decor.isAttachedToWindow()
                    && decor.getWindowVisibility() == View.VISIBLE && decor.isShown();
        } catch (Throwable t) {
            return false;
        }
    }

    private static View findBar(Activity a, Params params) {
        int[] ids = params == null ? new int[0] : params.barIdArr;
        for (int i = 0; i < ids.length; i++) {
            int id = ids[i];
            if (id == 0) continue;
            try {
                View v = a.findViewById(id);
                if (v != null) return v;
            } catch (Throwable ignored) {}
        }
        return null;
    }

    // Reels aberto: a pagina de clips do ViewPager2 existe na arvore mesmo no feed (fora da tela).
    // isShown() dava falso positivo; getGlobalVisibleRect() respeita o clip dos pais.
    private static boolean isReelsOpen(Activity a, Params params) {
        if (a == null || params == null) return false;
        int[] ids = params.reelsIdArr;
        Rect r = new Rect();
        for (int i = 0; i < ids.length; i++) {
            int id = ids[i];
            if (id == 0) continue;
            try {
                View v = a.findViewById(id);
                if (v == null || !v.isShown() || v.getWidth() <= 0 || v.getHeight() <= 0) continue;
                if (!v.getGlobalVisibleRect(r)) continue;
                if (r.width() > 0 && r.height() > v.getHeight() / 3 && r.bottom > 0) return true;
            } catch (Throwable ignored) {}
        }
        return false;
    }

    // troca o background sem deixar o drawable mudar o padding da view (padding = layout)
    private static void swapBg(View v, Drawable d) {
        int l = v.getPaddingLeft(), t = v.getPaddingTop();
        int r = v.getPaddingRight(), b = v.getPaddingBottom();
        v.setBackground(d);
        if (v.getPaddingLeft() != l || v.getPaddingTop() != t
                || v.getPaddingRight() != r || v.getPaddingBottom() != b) {
            v.setPadding(l, t, r, b);
        }
    }

    private static void logThrottled(View bar, String msg) {
        long now = SystemClock.uptimeMillis();
        boolean doLog = false;
        synchronized (sLogAt) {
            Long prev = sLogAt.get(bar);
            long last = prev == null ? 0L : prev.longValue();
            if (now - last >= 1500L) {
                sLogAt.put(bar, Long.valueOf(now));
                doLog = true;
            }
        }
        if (doLog) XposedBridge.log(TAG + ": " + msg);
    }

    private static boolean style(Activity a, View bar, Params params) {
        float density = a.getResources().getDisplayMetrics().density;
        boolean changed = false;

        // No Reels: por padrao mantem o vidro (reels_glass=true), mas so depois que a
        // transicao assenta. Trocar background durante a animacao faz requestLayout e
        // encolhia o video junto com a tab bar; entao espera REELS_SETTLE_MS sem mudar
        // de estado antes de encostar na view tree.
        boolean reelsOpen = isReelsOpen(a, params);
        boolean reelsChanged;
        synchronized (sReelsOn) {
            Boolean prev = sReelsOn.get(bar);
            reelsChanged = prev == null || prev.booleanValue() != reelsOpen;
            if (reelsChanged) {
                sReelsOn.put(bar, Boolean.valueOf(reelsOpen));
                sReelsAt.put(bar, Long.valueOf(SystemClock.uptimeMillis()));
            }
        }
        if (!params.reelsGlass && reelsOpen) {
            logThrottled(bar, "reels ativo -> sem intervencao na barra");
            return false;
        }
        if (reelsChanged) {
            logThrottled(bar, reelsOpen ? "reels detectado -> assentando vidro" : "reels fechado -> assentando vidro");
            return false;
        }
        synchronized (sReelsOn) {
            Long at = sReelsAt.get(bar);
            if (at != null && SystemClock.uptimeMillis() - at.longValue() < REELS_SETTLE_MS) return false;
        }

        // o app pode trocar o background (troca de aba, tema, re-inflate): guarda como novo original
        Drawable barBg = bar.getBackground();
        boolean hadGlass = sApplied.get(bar) instanceof GlassDrawable;
        if (barBg != null && !(barBg instanceof GlassDrawable)) {
            // se o vidro ja estava aplicado e o app trocou o background, espera estabilizar:
            // reaplicar no mesmo instante (preDraw/tick) quebra a animacao do proprio app
            if (hadGlass) {
                synchronized (sSeenBg) {
                    long now = SystemClock.uptimeMillis();
                    Drawable seen = sSeenBg.get(bar);
                    if (seen != barBg) {
                        sSeenBg.put(bar, barBg);
                        sSeenAt.put(bar, Long.valueOf(now));
                        return false;
                    }
                    Long at = sSeenAt.get(bar);
                    if (at != null && now - at.longValue() < SETTLE_MS) return false;
                }
            }
            synchronized (sOrig) {
                if (sOrig.get(bar) != barBg) sOrig.put(bar, barBg);
            }
        } else {
            synchronized (sSeenBg) { sSeenBg.remove(bar); sSeenAt.remove(bar); }
        }
        synchronized (sOrig) {
            if (!sOrig.containsKey(bar)) sOrig.put(bar, barBg);
        }
        boolean dark = isDark(a, bar);

        int[] tids = new int[0]; // TESTE: nao mexer nas abas
        synchronized (sOrig) {
            for (int i = 0; i < tids.length; i++) {
                int id = tids[i];
                if (id == 0) continue;
                try {
                    View tab = a.findViewById(id);
                    if (tab == null || tab == bar) continue;
                    Drawable tb = tab.getBackground();
                    boolean clear = tb == null
                            || (tb instanceof ColorDrawable && Color.alpha(((ColorDrawable) tb).getColor()) == 0);
                    if (!clear) {
                        if (!sOrig.containsKey(tab)) sOrig.put(tab, tb);
                        swapBg(tab, new ColorDrawable(Color.TRANSPARENT));
                        changed = true;
                    }
                } catch (Throwable ignored) {}
            }

            Drawable cur = sApplied.get(bar);
            GlassDrawable g = cur instanceof GlassDrawable ? (GlassDrawable) cur : null;
            boolean stale = g == null || g.barView() != bar || g.dark != dark
                    || g.density != density || !g.params.same(params);
            if (stale) {
                g = new GlassDrawable(bar, dark, density, params);
                sApplied.put(bar, g);
                changed = true;
            }
            if (bar.getBackground() != g) {
                swapBg(bar, g);
                changed = true;
            }
        }
        watch(bar);
        if (changed) {
            bar.invalidate();
            logThrottled(bar, "barra de vidro ativa em " + bar.getClass().getSimpleName()
                    + " dark=" + dark + " h=" + bar.getHeight() + " " + params.summary());
        }
        return changed;
    }

    private static Activity findActivity(Context c) {
        while (c != null) {
            if (c instanceof Activity) return (Activity) c;
            if (c instanceof ContextWrapper) c = ((ContextWrapper) c).getBaseContext();
            else return null;
        }
        return null;
    }

    // Se o conteúdo atrás da barra rolar, invalida a barra pra regravar o backdrop.
    // Nada de reaplicar background no preDraw: setBackground durante o layout/animacao do
    // app dispara requestLayout e travava o Reels no meio da transicao.
    private static void watch(final View bar) {
        synchronized (sWatched) {
            if (sWatched.containsKey(bar)) return;
            sWatched.put(bar, Boolean.TRUE);
        }
        final ViewTreeObserver.OnScrollChangedListener scroll = new ViewTreeObserver.OnScrollChangedListener() {
            @Override
            public void onScrollChanged() {
                try { bar.invalidate(); } catch (Throwable ignored) {}
            }
        };
        bar.getViewTreeObserver().addOnScrollChangedListener(scroll);
        bar.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(View v) {}
            @Override
            public void onViewDetachedFromWindow(View v) {
                try {
                    if (v.getViewTreeObserver().isAlive()) {
                        v.getViewTreeObserver().removeOnScrollChangedListener(scroll);
                    }
                } catch (Throwable ignored) {}
                synchronized (sWatched) { sWatched.remove(v); }
            }
        });
    }

    private static boolean isDark(Activity a, View bar) {
        Drawable bg;
        synchronized (sOrig) { bg = sOrig.get(bar); }
        if (bg instanceof ColorDrawable) {
            int c = ((ColorDrawable) bg).getColor();
            if (Color.alpha(c) > 200) {
                int lum = (Color.red(c) * 299 + Color.green(c) * 587 + Color.blue(c) * 114) / 1000;
                return lum < 140;
            }
        }
        int mode = a.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        return mode == Configuration.UI_MODE_NIGHT_YES;
    }

    private static boolean related(View a, View b) {
        View v = a;
        while (v != null) {
            if (v == b) return true;
            ViewParent p = v.getParent();
            v = p instanceof View ? (View) p : null;
        }
        v = b;
        while (v != null) {
            if (v == a) return true;
            ViewParent p = v.getParent();
            v = p instanceof View ? (View) p : null;
        }
        return false;
    }

    static final class GlassDrawable extends Drawable {
        private final WeakReference<View> barRef;
        private final boolean dark;
        private final float density;
        private final Params params;
        private final float hInset;
        private final float vInset;
        private final float stroke;
        private final Paint tint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint sheen = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint edge = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();
        private final Path capsule = new Path();
        private float radius;
        private ColorFilter filter;

        // backdrop (API 29+) com efeito (API 31+) e lente AGSL (API 33+)
        private RenderNode backdrop;
        private int fxW, fxH;
        private int lastW, lastH;
        private long lastRecordAt;
        private boolean fxFailed;
        private final Rect origPadding = new Rect();
        private final int origW, origH;

        GlassDrawable(View bar, boolean dark, float density, Params params) {
            this.barRef = new WeakReference<View>(bar);
            this.dark = dark;
            this.density = density;
            this.params = params;
            this.hInset = params.insetH * density;
            this.vInset = params.insetV * density;
            this.stroke = 1.2f * density;
            rim.setStyle(Paint.Style.STROKE);
            rim.setStrokeWidth(stroke);
            // herda padding/tamanho intrínseco do background original: trocar o drawable
            // não pode mudar a medição da barra (era o que mexia no layout do Reels)
            Drawable orig = null;
            synchronized (sOrig) { orig = sOrig.get(bar); }
            int w = -1, h = -1;
            if (orig != null) {
                Rect pad = new Rect();
                if (orig.getPadding(pad)) origPadding.set(pad);
                w = orig.getIntrinsicWidth();
                h = orig.getIntrinsicHeight();
            }
            origW = w;
            origH = h;
        }

        @Override
        public boolean getPadding(Rect padding) {
            padding.set(origPadding);
            return origPadding.left != 0 || origPadding.top != 0
                    || origPadding.right != 0 || origPadding.bottom != 0;
        }

        @Override
        public int getIntrinsicWidth() {
            return origW;
        }

        @Override
        public int getIntrinsicHeight() {
            return origH;
        }

        View barView() {
            return barRef.get();
        }

        @Override
        protected void onBoundsChange(Rect b) {
            r.set(b.left + hInset, b.top + vInset, b.right - hInset, b.bottom - vInset);
            if (r.width() <= stroke * 2 || r.height() <= stroke * 2) {
                r.setEmpty();
                capsule.reset();
                return;
            }
            r.inset(stroke * 0.5f, stroke * 0.5f);
            radius = r.height() * 0.5f;
            capsule.reset();
            capsule.addRoundRect(r, radius, radius, Path.Direction.CW);

            int top, mid, bot;
            if (dark) {
                top = argb(0xFF, 0xFF, 0xFF, 0x3D * params.tint);
                mid = argb(0x10, 0x12, 0x18, 0x1F * params.tint);
                bot = argb(0x1C, 0x20, 0x2C, 0x3A * params.tint);
            } else {
                top = argb(0xFF, 0xFF, 0xFF, 0xA8 * params.tint);
                mid = argb(0xFF, 0xFF, 0xFF, 0x4D * params.tint);
                bot = argb(0xFF, 0xFF, 0xFF, 0x85 * params.tint);
            }
            tint.setShader(new LinearGradient(r.left, r.top, r.left, r.bottom,
                    new int[]{top, mid, bot}, new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP));

            int sheenTop = dark
                    ? argb(0xFF, 0xFF, 0xFF, 0x5A * params.sheen)
                    : argb(0xFF, 0xFF, 0xFF, 0xBF * params.sheen);
            sheen.setShader(new LinearGradient(r.left, r.top, r.left,
                    r.top + r.height() * 0.42f, sheenTop, 0x00FFFFFF, Shader.TileMode.CLAMP));

            int rimA = clamp255(255f * (dark ? params.rim : Math.min(1f, params.rim + 0.15f)));
            rim.setShader(new LinearGradient(r.left, r.top, r.left, r.bottom,
                    new int[]{Color.argb(rimA, 255, 255, 255), Color.argb(clamp255(rimA * 0.35f), 255, 255, 255)},
                    new float[]{0f, 1f}, Shader.TileMode.CLAMP));
            // brilho superior (fio de luz) desbotando nas pontas: acaba com o aspect de "cru"
            int edgeA = dark ? 0x66 : 0xCC;
            edge.setShader(new LinearGradient(r.left, r.top, r.right, r.top,
                    new int[]{0x00FFFFFF, Color.argb(edgeA, 255, 255, 255), 0x00FFFFFF},
                    new float[]{0.06f, 0.5f, 0.94f}, Shader.TileMode.CLAMP));
            if (filter != null) {
                tint.setColorFilter(filter);
                sheen.setColorFilter(filter);
                rim.setColorFilter(filter);
            }
        }

        private static int argb(int r, int g, int b, float alpha) {
            return Color.argb(clamp255(alpha), r, g, b);
        }

        private static int clamp255(float v) {
            if (v < 0f) return 0;
            if (v > 255f) return 255;
            return (int) v;
        }

        private List<View> sources() {
            List<View> out = new ArrayList<>();
            final View bar = barView();
            if (bar == null) return out;
            // 1) conteúdo real atrás da barra (ViewPager2 do feed etc.)
            try {
                int[] sids = params.sourceIdArr;
                for (int i = 0; i < sids.length; i++) {
                    int id = sids[i];
                    if (id == 0) continue;
                    View v = bar.getRootView().findViewById(id);
                    if (v == null || v.getVisibility() != View.VISIBLE) continue;
                    if (v.getWidth() <= 0 || v.getHeight() <= 0) continue;
                    if (related(v, bar)) continue;
                    out.add(v);
                    break;
                }
            } catch (Throwable ignored) {}
            if (!out.isEmpty()) return out;
            // 2) irmãos visíveis antes da barra no mesmo ViewGroup
            ViewParent vp = bar.getParent();
            if (!(vp instanceof ViewGroup)) return out;
            ViewGroup parent = (ViewGroup) vp;
            int idx = parent.indexOfChild(bar);
            for (int i = 0; i < idx; i++) {
                View c = parent.getChildAt(i);
                if (c == null || c.getVisibility() != View.VISIBLE) continue;
                if (c.getWidth() <= 0 || c.getHeight() <= 0) continue;
                String n = c.getClass().getSimpleName();
                if (n.contains("ViewStub") || n.contains("Shadow")) continue;
                if (related(c, bar)) continue;
                out.add(c);
            }
            return out;
        }

        private void recordBackdrop(int w, int h) {
            if (fxFailed) return;
            final View bar = barView();
            if (bar == null) return;
            if (backdrop == null) {
                backdrop = new RenderNode("flex_glass_backdrop");
            }
            List<View> src = sources();
            backdrop.setPosition(0, 0, w, h);
            android.graphics.RecordingCanvas rc = backdrop.beginRecording(w, h);
            try {
                rc.drawColor(dark ? 0xFF0E1016 : 0xFFEDEFF3);
                int[] barLoc = new int[2];
                bar.getLocationInWindow(barLoc);
                float capLeft = barLoc[0] + r.left;
                float capTop = barLoc[1] + r.top;
                for (int i = 0; i < src.size(); i++) {
                    View s = src.get(i);
                    int[] sl = new int[2];
                    s.getLocationInWindow(sl);
                    float tx = sl[0] - capLeft;
                    float ty = sl[1] - capTop;
                    rc.save();
                    rc.translate(tx, ty);
                    rc.clipRect(0, 0, s.getWidth(), s.getHeight());
                    s.draw(rc);
                    rc.restore();
                }
            } finally {
                backdrop.endRecording();
            }
            if (Build.VERSION.SDK_INT >= 31 && (w != fxW || h != fxH)) {
                try {
                    backdrop.setRenderEffect(buildEffect(w, h));
                    fxW = w;
                    fxH = h;
                } catch (Throwable t) {
                    fxFailed = true;
                    XposedBridge.log(TAG + ": efeito falhou " + t);
                }
            }
        }

        private RenderEffect buildEffect(int w, int h) {
            float blurPx = Math.max(0.1f, params.blur * density);
            RenderEffect blur = RenderEffect.createBlurEffect(blurPx, blurPx, Shader.TileMode.CLAMP);
            ColorMatrix cm = new ColorMatrix();
            cm.setSaturation(params.sat);
            RenderEffect sat = RenderEffect.createColorFilterEffect(new ColorMatrixColorFilter(cm));
            RenderEffect fx = RenderEffect.createChainEffect(sat, blur);
            if (Build.VERSION.SDK_INT >= 33 && params.lensH > 0f) {
                try {
                    RuntimeShader rs = new RuntimeShader(REFRACTION_AGSL);
                    rs.setFloatUniform("size", (float) w, (float) h);
                    rs.setFloatUniform("offset", 0f, 0f);
                    float rr = Math.min(w, h) * 0.5f;
                    rs.setFloatUniform("cornerRadii", new float[]{rr, rr, rr, rr});
                    rs.setFloatUniform("refractionHeight", params.lensH * density);
                    rs.setFloatUniform("refractionAmount", params.lensA * density);
                    rs.setFloatUniform("depthEffect", params.depth);
                    RenderEffect lens = RenderEffect.createRuntimeShaderEffect(rs, "content");
                    fx = RenderEffect.createChainEffect(lens, fx);
                } catch (Throwable t) {
                    XposedBridge.log(TAG + ": lente AGSL falhou " + t);
                }
            }
            return fx;
        }

        @Override
        public void draw(Canvas canvas) {
            if (r.isEmpty()) return;
            boolean backdropDrawn = false;
            if (barView() != null && canvas.isHardwareAccelerated() && Build.VERSION.SDK_INT >= 29) {
                try {
                    int w = Math.max(1, Math.round(r.width()));
                    int h = Math.max(1, Math.round(r.height()));
                    long now = SystemClock.uptimeMillis();
                    // limita a regravacao do backdrop a ~40fps (rolagem rapida nao
                    // redesenha a tela inteira em cada callback de draw)
                    if (backdrop == null || w != lastW || h != lastH || now - lastRecordAt >= 24L) {
                        recordBackdrop(w, h);
                        lastW = w;
                        lastH = h;
                        lastRecordAt = now;
                    }
                    int save = canvas.save();
                    canvas.clipPath(capsule);
                    canvas.translate(r.left, r.top);
                    canvas.drawRenderNode(backdrop);
                    canvas.restoreToCount(save);
                    backdropDrawn = true;
                } catch (Throwable t) {
                    fxFailed = true;
                    XposedBridge.log(TAG + ": backdrop falhou " + t);
                }
            }
            int save = canvas.save();
            canvas.clipPath(capsule);
            if (!backdropDrawn) {
                Paint fallback = new Paint(Paint.ANTI_ALIAS_FLAG);
                fallback.setColor(dark ? 0xD01A1C24 : 0xD9FFFFFF);
                canvas.drawRect(r, fallback);
            }
            canvas.drawRect(r, tint);
            canvas.drawRect(r, sheen);
            float edgeH = Math.max(1.1f, 1.0f * density);
            canvas.drawRect(r.left + radius * 0.15f, r.top + stroke * 0.55f,
                    r.right - radius * 0.15f, r.top + stroke * 0.55f + edgeH, edge);
            canvas.restoreToCount(save);
            canvas.drawRoundRect(r, radius, radius, rim);
        }

        @Override
        public void setAlpha(int alpha) {
            tint.setAlpha(alpha);
            sheen.setAlpha(alpha);
            rim.setAlpha(alpha);
            edge.setAlpha(alpha);
            invalidateSelf();
        }

        @Override
        public void setColorFilter(ColorFilter cf) {
            filter = cf;
            tint.setColorFilter(cf);
            sheen.setColorFilter(cf);
            rim.setColorFilter(cf);
            edge.setColorFilter(cf);
            invalidateSelf();
        }

        @Override
        public ColorFilter getColorFilter() {
            return filter;
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }
}
