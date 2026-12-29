// [MAHI68] Screen — tela/funções injetadas no próprio app alvo via mod JS.
// spec: /data/adb/anon_phone/bridge/targets/<pkg>.json (ponte ksu <-> flex).
// o mod gerado hooka android.app.Activity.onCreate e adiciona um botão flutuante
// que abre um painel com as funções (cmd/root/toast/url/js) dentro do app.
package com.anon.flex;

import android.app.Activity;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

class Screen {
    static final String BRIDGE = "/data/adb/anon_phone/bridge";
    static final String TARGETS = BRIDGE + "/targets";
    static final int MAX_BUTTONS = 12;

    private Screen() {}

    private static boolean validPkg(String pkg) {
        return pkg != null && pkg.matches("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+") && pkg.length() <= 160;
    }

    static String modId(String pkg) {
        return "screen_" + pkg.replaceAll("[^A-Za-z0-9]", "_");
    }

    private static String trim(String s, int max) {
        if (s == null) return "";
        s = s.trim();
        return s.length() > max ? s.substring(0, max) : s;
    }

    private static String label(Activity a, String pkg) {
        try {
            PackageManager pm = a.getPackageManager();
            ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
            CharSequence c = pm.getApplicationLabel(ai);
            return c == null ? pkg : c.toString();
        } catch (Throwable t) {
            return pkg;
        }
    }

    static String get(Activity a, String pkg) {
        try {
            if (!validPkg(pkg)) return result(false, "error", "pacote inválido");
            Payload.Result r = Payload.sh("cat '" + TARGETS + "/" + pkg + ".json' 2>/dev/null", 8);
            String out = r.out == null ? "" : r.out.trim();
            if (out.length() > 0 && out.startsWith("{")) {
                JSONObject o = new JSONObject(out);
                o.put("ok", true);
                o.put("exists", true);
                o.put("pkg", pkg);
                o.put("label", label(a, pkg));
                o.put("modId", modId(pkg));
                return o.toString();
            }
            JSONObject o = new JSONObject();
            o.put("ok", true);
            o.put("exists", false);
            o.put("pkg", pkg);
            o.put("label", label(a, pkg));
            o.put("modId", modId(pkg));
            o.put("title", label(a, pkg));
            o.put("short", "ANON");
            o.put("buttons", new JSONArray());
            return o.toString();
        } catch (Throwable t) {
            return result(false, "error", String.valueOf(t));
        }
    }

    static String save(Activity a, String pkg, String json) {
        try {
            if (!validPkg(pkg)) return result(false, "error", "pacote inválido");
            JSONObject in = new JSONObject(json == null || json.trim().length() == 0 ? "{}" : json);
            String title = trim(in.optString("title", label(a, pkg)), 60);
            if (title.length() == 0) title = label(a, pkg);
            String shortName = trim(in.optString("short", "ANON"), 6);
            if (shortName.length() == 0) shortName = "ANON";
            JSONArray bin = in.optJSONArray("buttons");
            JSONArray buttons = new JSONArray();
            if (bin != null) {
                for (int i = 0; i < bin.length() && buttons.length() < MAX_BUTTONS; i++) {
                    JSONObject b = bin.optJSONObject(i);
                    if (b == null) continue;
                    String lbl = trim(b.optString("label", ""), 40);
                    String kind = trim(b.optString("kind", "cmd"), 12);
                    if (!"cmd".equals(kind) && !"toast".equals(kind) && !"url".equals(kind) && !"js".equals(kind)) kind = "cmd";
                    String val = "";
                    if ("cmd".equals(kind)) val = trim(b.optString("cmd", ""), 600);
                    else if ("toast".equals(kind)) val = trim(b.optString("text", b.optString("cmd", "")), 300);
                    else if ("url".equals(kind)) val = trim(b.optString("url", ""), 600);
                    else val = b.optString("code", "");
                    if (val.length() == 0) continue;
                    if (lbl.length() == 0) lbl = ("cmd".equals(kind) ? "rodar " : kind + " ") + (buttons.length() + 1);
                    JSONObject o = new JSONObject();
                    o.put("label", lbl);
                    o.put("kind", kind);
                    if ("cmd".equals(kind)) {
                        o.put("cmd", val);
                        o.put("root", b.optBoolean("root", false));
                    } else if ("toast".equals(kind)) o.put("text", val);
                    else if ("url".equals(kind)) o.put("url", val);
                    else o.put("code", val);
                    buttons.put(o);
                }
            }
            if (buttons.length() == 0) return result(false, "error", "tela sem funções — adicione ao menos uma linha");

            JSONObject spec = new JSONObject();
            spec.put("pkg", pkg);
            spec.put("title", title);
            spec.put("short", shortName);
            spec.put("buttons", buttons);
            spec.put("updated", System.currentTimeMillis() / 1000L);

            String b64 = Base64.encodeToString(spec.toString().getBytes("UTF-8"), Base64.NO_WRAP);
            String cmd =
                "mkdir -p '" + TARGETS + "' && " +
                "printf '%s' '" + b64 + "' | base64 -d > '" + TARGETS + "/" + pkg + ".json.tmp' && " +
                "mv -f '" + TARGETS + "/" + pkg + ".json.tmp' '" + TARGETS + "/" + pkg + ".json' && " +
                "chmod 644 '" + TARGETS + "/" + pkg + ".json' && " +
                "sh /data/adb/anon_phone/tools/bridge.sh event app screen 'tela " + pkg.replace("'", "") + " (" + buttons.length() + ")' >/dev/null 2>&1; echo OK";
            Payload.Result r = Payload.sh(cmd, 20);
            if (r.out == null || r.out.indexOf("OK") < 0) return result(false, "error", "falha ao gravar a ponte: " + (r.err == null ? "" : r.err));

            JSONObject mod = new JSONObject();
            mod.put("id", modId(pkg));
            mod.put("name", "tela · " + title);
            mod.put("desc", "tela injetada no próprio app alvo: botão flutuante + painel de funções (bridge/targets/" + pkg + ".json)");
            mod.put("pkg", pkg);
            mod.put("enabled", true);
            JSONArray units = new JSONArray();
            JSONObject u = new JSONObject();
            u.put("type", "js");
            u.put("class", "android.app.Activity");
            u.put("method", "onCreate");
            u.put("params", "android.os.Bundle");
            u.put("phase", "after");
            u.put("code", template(spec));
            units.put(u);
            mod.put("units", units);
            String saved = Mods.save(a, mod.toString());
            JSONObject res = new JSONObject(saved);
            res.put("ok", res.optBoolean("ok", false));
            res.put("pkg", pkg);
            res.put("modId", modId(pkg));
            res.put("buttons", buttons.length());
            return res.toString();
        } catch (Throwable t) {
            return result(false, "error", String.valueOf(t));
        }
    }

    static String remove(Activity a, String pkg) {
        try {
            if (!validPkg(pkg)) return result(false, "error", "pacote inválido");
            Payload.sh("rm -f '" + TARGETS + "/" + pkg + ".json' 2>/dev/null; echo OK", 8);
            String r = Mods.remove(a, modId(pkg));
            JSONObject o = new JSONObject(r);
            o.put("pkg", pkg);
            o.put("removedScreen", true);
            return o.toString();
        } catch (Throwable t) {
            return result(false, "error", String.valueOf(t));
        }
    }

    // JS injetado no processo do app alvo (Rhino, roda dentro do hook Activity.onCreate)
    private static String template(JSONObject spec) {
        String json = spec.toString();
        return ""
            + "(function(){"
            + "try{"
            + "var act=H.self;if(!act)return;"
            + "var P=Packages;"
            + "if(!(act instanceof P.android.app.Activity))return;"
            + "try{if(act.isFinishing())return;}catch(e0){}"
            + "var win=act.getWindow();if(!win)return;"
            + "var decor=win.getDecorView();if(!decor)return;"
            + "if(decor.findViewWithTag('anon_screen'))return;"
            + "var spec=" + json + ";"
            + "var ctx=act;var dm=ctx.getResources().getDisplayMetrics();var dens=dm.density;"
            + "function dp(x){return Math.round(x*dens);}"
            + "var root=new P.android.widget.FrameLayout(ctx);"
            + "root.setTag('anon_screen');"
            + "root.setClipChildren(false);"
            + "var fab=new P.android.widget.TextView(ctx);"
            + "fab.setText(String(spec.short||'ANON'));"
            + "fab.setTextSize(2,11);"
            + "fab.setTextColor(P.android.graphics.Color.parseColor('#FF0A0A0A'));"
            + "fab.setBackgroundColor(P.android.graphics.Color.parseColor('#E6C8FF3D'));"
            + "fab.setGravity(17);"
            + "var fabLp=new P.android.widget.FrameLayout.LayoutParams(dp(46),dp(46),P.android.view.Gravity.BOTTOM|P.android.view.Gravity.END);"
            + "fabLp.setMargins(0,0,dp(10),dp(110));"
            + "root.addView(fab,fabLp);"
            + "var panel=new P.android.widget.LinearLayout(ctx);"
            + "panel.setOrientation(1);"
            + "panel.setBackgroundColor(P.android.graphics.Color.parseColor('#F2F2F2'));"
            + "panel.setPadding(dp(10),dp(10),dp(10),dp(10));"
            + "panel.setVisibility(8);"
            + "var pLp=new P.android.widget.FrameLayout.LayoutParams(-1,-2,P.android.view.Gravity.BOTTOM);"
            + "pLp.setMargins(dp(10),0,dp(10),dp(10));"
            + "root.addView(panel,pLp);"
            + "var tt=new P.android.widget.TextView(ctx);"
            + "tt.setText(String(spec.title||'ANON'));"
            + "tt.setTextColor(P.android.graphics.Color.parseColor('#FF000000'));"
            + "tt.setTextSize(2,14);"
            + "panel.addView(tt);"
            + "function run(b){try{"
            + "if(b.kind==='cmd'){var argv=b.root?['su','-c',String(b.cmd)]:['/system/bin/sh','-c',String(b.cmd)];P.java.lang.Runtime.getRuntime().exec(argv);}"
            + "else if(b.kind==='toast'){P.android.widget.Toast.makeText(ctx,String(b.text||''),0).show();}"
            + "else if(b.kind==='url'){ctx.startActivity(new P.android.content.Intent(P.android.content.Intent.ACTION_VIEW,P.android.net.Uri.parse(String(b.url))));}"
            + "else if(b.kind==='js'){eval(String(b.code));}"
            + "}catch(e2){H.log('screen action '+b.label+': '+e2);}}"
            + "var btns=spec.buttons||[];"
            + "for(var i=0;i<btns.length;i++){"
            + "var b=btns[i];"
            + "var btn=new P.android.widget.Button(ctx);"
            + "btn.setText(String(b.label||('fn '+(i+1))));"
            + "btn.setAllCaps(false);"
            + "btn.setTextSize(2,13);"
            + "(function(bb){btn.setOnClickListener(new P.android.view.View.OnClickListener({onClick:function(v){run(bb);H.log('screen click '+bb.label);}}));})(b);"
            + "panel.addView(btn);"
            + "}"
            + "var close=new P.android.widget.Button(ctx);"
            + "close.setText('fechar');close.setTextSize(2,11);"
            + "close.setOnClickListener(new P.android.view.View.OnClickListener({onClick:function(v){panel.setVisibility(8);}}));"
            + "panel.addView(close);"
            + "fab.setOnClickListener(new P.android.view.View.OnClickListener({onClick:function(v){panel.setVisibility(panel.getVisibility()===8?0:8);}}));"
            + "decor.addView(root);"
            + "H.log('screen injected '+String(spec.pkg)+' btns='+btns.length);"
            + "}catch(e){H.log('screen inject err: '+e);}"
            + "})();";
    }

    private static String result(boolean ok, String k, String v) {
        try {
            JSONObject o = new JSONObject();
            o.put("ok", ok);
            o.put(k, v);
            return o.toString();
        } catch (Throwable t) {
            return "{\"ok\":false}";
        }
    }
}
