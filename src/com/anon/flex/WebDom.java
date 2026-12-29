// [MAHI68] WebDom — inspeciona WebViews do app alvo em pedaços: DOM lazy (filhos sob demanda),
// busca limitada, nó (attrs/estilo/texto/html) e ações (click/scroll/setvalue) + eval.
package com.anon.flex;

import android.app.Activity;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.ValueCallback;
import android.webkit.WebView;

import org.json.JSONObject;
import org.json.JSONTokener;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

final class WebDom {
    private WebDom() {}

    private static final int MAX_WEBS = 12;

    private static final String RESOLVE_JS =
            "var __root=document.documentElement;" +
            "function __el(p){var e=__root;if(!e)return null;if(!p)return e;" +
            "var a=String(p).split('/');for(var i=0;i<a.length;i++){var k=parseInt(a[i],10);" +
            "if(!(k>=0&&e.children&&k<e.children.length))return null;e=e.children[k];}return e;}";

    private static final String DOC_JS =
            "(function(){try{var r=document.documentElement;return JSON.stringify({ok:true," +
            "url:String(location.href),title:String(document.title),ready:String(document.readyState)," +
            "iw:innerWidth,ih:innerHeight,dpr:devicePixelRatio," +
            "sw:r?r.scrollWidth:0,sh:r?r.scrollHeight:0,nodes:document.getElementsByTagName('*').length});" +
            "}catch(e){return JSON.stringify({ok:false,error:String(e)});}})()";

    // ---- descoberta de WebViews no processo --------------------------------

    private static void collect(View v, ArrayList<WebView> out, WebView skip, int[] count) {
        if (v == null || out.size() >= MAX_WEBS || count[0] >= 9000) return;
        count[0]++;
        if (v instanceof WebView) {
            if (v != skip) out.add((WebView) v);
            return;
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            int n = g.getChildCount();
            for (int i = 0; i < n; i++) collect(g.getChildAt(i), out, skip, count);
        }
    }

    private static void addRoots(Activity a, ArrayList<WebView> out, WebView skip, int[] count) {
        try { collect(a.getWindow().getDecorView(), out, skip, count); } catch (Throwable ignored) {}
        // outras janelas do processo (diálogos, popups) — melhor esforço via WindowManagerGlobal
        try {
            Class<?> wmg = Class.forName("android.view.WindowManagerGlobal");
            Object inst = wmg.getMethod("getInstance").invoke(null);
            Field f = wmg.getDeclaredField("mViews");
            f.setAccessible(true);
            Object l = f.get(inst);
            if (l instanceof List) {
                for (Object ro : (List<?>) l) {
                    if (ro == null) continue;
                    View rv = null;
                    try { rv = (View) ro.getClass().getMethod("getView").invoke(ro); }
                    catch (Throwable t1) {
                        try {
                            Field fv = ro.getClass().getDeclaredField("mView");
                            fv.setAccessible(true);
                            rv = (View) fv.get(ro);
                        } catch (Throwable ignored) {}
                    }
                    if (rv != null) collect(rv, out, skip, count);
                }
            }
        } catch (Throwable ignored) {}
    }

    private static ArrayList<WebView> gather(Activity a) throws Exception {
        final WebView skip = FlexPanel.currentWeb();
        final Activity act = a;
        return Inspector.onUi(a, new Callable<ArrayList<WebView>>() {
            public ArrayList<WebView> call() {
                ArrayList<WebView> out = new ArrayList<WebView>();
                addRoots(act, out, skip, new int[]{0});
                return out;
            }
        });
    }

    private static WebView pick(Activity a, int vid) throws Exception {
        ArrayList<WebView> webs = gather(a);
        if (vid < 0 || vid >= webs.size()) return null;
        return webs.get(vid);
    }

    // ---- eval assíncrono no WebView ----------------------------------------

    private static String evalRaw(final WebView w, String script, long timeoutMs) throws Exception {
        if (w == null) return null;
        if (Looper.myLooper() == Looper.getMainLooper())
            throw new IllegalStateException("eval bloqueante na thread principal");
        final String[] box = new String[2];
        final CountDownLatch latch = new CountDownLatch(1);
        w.post(new Runnable() {
            public void run() {
                try {
                    w.evaluateJavascript(script, new ValueCallback<String>() {
                        public void onReceiveValue(String v) {
                            box[0] = v;
                            latch.countDown();
                        }
                    });
                } catch (Throwable t) {
                    box[1] = String.valueOf(t);
                    latch.countDown();
                }
            }
        });
        if (!latch.await(timeoutMs, TimeUnit.MILLISECONDS)) return null;
        if (box[1] != null) throw new RuntimeException(box[1]);
        return box[0];
    }

    private static JSONObject err(String msg) throws Exception {
        JSONObject o = new JSONObject();
        o.put("ok", false);
        o.put("error", msg);
        return o;
    }

    private static JSONObject evalObj(WebView w, String script, long timeoutMs) throws Exception {
        String raw = evalRaw(w, script, timeoutMs);
        if (raw == null) return err("timeout: o webview não respondeu (página ocupada?)");
        if ("null".equals(raw)) return err("sem resposta (a página ainda não rodou JS?)");
        try {
            Object dec = new JSONTokener(raw).nextValue();
            if (dec instanceof String) {
                String s = (String) dec;
                if (s.length() == 0) return err("resposta vazia");
                Object inner = new JSONTokener(s).nextValue();
                if (inner instanceof JSONObject) return (JSONObject) inner;
                return err("resposta inesperada");
            }
            if (dec instanceof JSONObject) return (JSONObject) dec;
            return err("resposta inesperada");
        } catch (Throwable t) {
            return err("json inválido: " + t);
        }
    }

    private static boolean validPath(String p) {
        if (p == null) return true;
        p = p.trim();
        if (p.length() == 0) return true;
        if (p.length() > 160) return false;
        return p.matches("[0-9]{1,6}(/[0-9]{1,6}){0,40}");
    }

    // ---- API ---------------------------------------------------------------

    static String list(final Activity a) throws Exception {
        JSONObject out = new JSONObject();
        try {
            ArrayList<WebView> webs = gather(a);
            org.json.JSONArray arr = new org.json.JSONArray();
            for (int i = 0; i < webs.size(); i++) {
                final WebView w = webs.get(i);
                JSONObject o = Inspector.onUi(a, new Callable<JSONObject>() {
                    public JSONObject call() throws Exception {
                        JSONObject o = new JSONObject();
                        int[] loc = new int[2];
                        try { w.getLocationOnScreen(loc); } catch (Throwable ignored) {}
                        o.put("v", 0);
                        o.put("cls", w.getClass().getName());
                        o.put("x", loc[0]);
                        o.put("y", loc[1]);
                        o.put("w", w.getWidth());
                        o.put("h", w.getHeight());
                        o.put("vis", w.getVisibility() == View.VISIBLE);
                        String u = null;
                        try { u = w.getUrl(); } catch (Throwable ignored) {}
                        o.put("url", u == null ? "" : u);
                        return o;
                    }
                });
                o.put("v", i);
                try {
                    JSONObject doc = evalObj(w, DOC_JS, 1500);
                    o.put("doc", doc);
                } catch (Throwable t) {
                    o.put("doc_err", String.valueOf(t));
                }
                arr.put(o);
            }
            out.put("ok", true);
            out.put("count", webs.size());
            out.put("webs", arr);
            out.put("hint", webs.isEmpty()
                    ? "nenhum WebView nesta janela (abra um app com WebView e acione o overlay dentro dele)"
                    : "");
            return out.toString();
        } catch (Throwable t) {
            return err("falha ao listar webviews: " + t).toString();
        }
    }

    static String children(Activity a, int vid, String path) throws Exception {
        JSONObject out = new JSONObject();
        try {
            String p = path == null ? "" : path.trim();
            if (!validPath(p)) return err("path inválido").toString();
            final WebView w = pick(a, vid);
            if (w == null) return err("webview #" + vid + " não encontrado (recarregue)").toString();
            String script = "(function(){try{" + RESOLVE_JS +
                    "var pw=" + JSONObject.quote(p) + ";var el=__el(pw);if(!el)return JSON.stringify({ok:false,error:'nó não encontrado (dom mudou? recarregue)'});" +
                    "var kids=el.children||[];var L=150;var out=[];" +
                    "function sm(t,n){t=String(t||'');return t.length>n?t.slice(0,n-1)+'…':t;}" +
                    "for(var i=0;i<kids.length&&i<L;i++){var c=kids[i];var t=c.tagName?c.tagName.toLowerCase():'?';" +
                    "var rc=c.getBoundingClientRect?c.getBoundingClientRect():{left:0,top:0,width:0,height:0};" +
                    "var tx='';for(var k=0;k<c.childNodes.length&&tx.length<70;k++){var nd=c.childNodes[k];if(nd.nodeType===3){var s=(nd.nodeValue||'').replace(/\\s+/g,' ').trim();if(s)tx+=(tx?' ':'')+s;}}" +
                    "tx=sm(tx,70);" +
                    "var at={};var ks=['id','class','href','src','type','name','placeholder','alt','title','role','aria-label','value'];" +
                    "for(var q=0;q<ks.length;q++){var av=c.getAttribute&&c.getAttribute(ks[q]);if(av!==null&&av!==undefined&&av!=='')at[ks[q]]=sm(av,120);}" +
                    "var kind=t;if(t==='a')kind='link';else if(t==='button'||at['role']==='button')kind='button';" +
                    "else if(t==='input'||t==='textarea'||t==='select')kind='input';" +
                    "else if(t==='img'||t==='svg'||t==='canvas'||t==='video'||t==='audio')kind='media';" +
                    "else if(t==='iframe')kind='iframe';else if(t==='script'||t==='style'||t==='link'||t==='meta'||t==='noscript')kind='meta';" +
                    "var disp='';try{disp=getComputedStyle(c).display;}catch(e){}" +
                    "var vis=!(disp==='none'||(rc.width===0&&rc.height===0));" +
                    "var cp=pw?pw+'/'+i:String(i);" +
                    "out.push({p:cp,t:t,k:kind,x:tx,c:c.children?c.children.length:0,v:vis," +
                    "r:[Math.round(rc.left),Math.round(rc.top),Math.round(rc.width),Math.round(rc.height)],a:at});}" +
                    "return JSON.stringify({ok:true,path:pw,tag:el.tagName?el.tagName.toLowerCase():'?',count:kids.length,shown:out.length,items:out," +
                    "doc:{iw:innerWidth,ih:innerHeight,sx:Math.round(scrollX),sy:Math.round(scrollY),dpr:devicePixelRatio," +
                    "sw:document.documentElement?document.documentElement.scrollWidth:0,sh:document.documentElement?document.documentElement.scrollHeight:0}});" +
                    "}catch(e){return JSON.stringify({ok:false,error:String(e)});}})()";
            return evalObj(w, script, 4000).toString();
        } catch (Throwable t) {
            return err("falha nos filhos: " + t).toString();
        }
    }

    static String node(Activity a, int vid, String path) throws Exception {
        try {
            String p = path == null ? "" : path.trim();
            if (!validPath(p)) return err("path inválido").toString();
            final WebView w = pick(a, vid);
            if (w == null) return err("webview #" + vid + " não encontrado (recarregue)").toString();
            String script = "(function(){try{" + RESOLVE_JS +
                    "var pw=" + JSONObject.quote(p) + ";var el=__el(pw);if(!el)return JSON.stringify({ok:false,error:'nó não encontrado'});" +
                    "var at=[];var aa=el.attributes||[];for(var i=0;i<aa.length&&i<60;i++)at.push([aa[i].name,String(aa[i].value).slice(0,200)]);" +
                    "var st={};try{var cs=getComputedStyle(el);var sk=['display','position','visibility','opacity','color','background-color','font-size','font-weight','z-index','pointer-events','overflow','cursor','text-align','border-radius'];" +
                    "for(var j=0;j<sk.length;j++)st[sk[j]]=String(cs.getPropertyValue(sk[j])).slice(0,80);}catch(e){}" +
                    "var rc=el.getBoundingClientRect?el.getBoundingClientRect():{left:0,top:0,width:0,height:0};" +
                    "var ht=el.outerHTML||'';if(ht.length>2400)ht=ht.slice(0,2400)+'…';" +
                    "var tx='';try{tx=el.innerText||el.textContent||'';}catch(e){tx=el.textContent||'';}if(tx.length>1600)tx=tx.slice(0,1600)+'…';" +
                    "var abs='';try{if(el.href)abs=String(el.href);else if(el.src)abs=String(el.src);}catch(e){}" +
                    "var val=null,chk=null,dis=null;try{if(el.value!==undefined)val=String(el.value).slice(0,300);}catch(e){}" +
                    "try{if(el.checked!==undefined)chk=!!el.checked;}catch(e){}try{if(el.disabled!==undefined)dis=!!el.disabled;}catch(e){}" +
                    "return JSON.stringify({ok:true,path:pw,t:el.tagName?el.tagName.toLowerCase():'?',attrs:at,style:st," +
                    "rect:[Math.round(rc.left),Math.round(rc.top),Math.round(rc.width),Math.round(rc.height)],html:ht,text:tx,abs:abs," +
                    "value:val,checked:chk,disabled:dis,kids:el.children?el.children.length:0," +
                    "parent:el.parentElement?el.parentElement.tagName.toLowerCase():''});" +
                    "}catch(e){return JSON.stringify({ok:false,error:String(e)});}})()";
            return evalObj(w, script, 3000).toString();
        } catch (Throwable t) {
            return err("falha no nó: " + t).toString();
        }
    }

    static String search(Activity a, int vid, String query) throws Exception {
        try {
            String q = query == null ? "" : query.trim();
            if (q.length() == 0) return err("busca vazia").toString();
            if (q.length() > 120) q = q.substring(0, 120);
            final WebView w = pick(a, vid);
            if (w == null) return err("webview #" + vid + " não encontrado (recarregue)").toString();
            String script = "(function(){try{" +
                    "var qv=" + JSONObject.quote(q) + ";var lq=qv.toLowerCase();var root=document.documentElement;" +
                    "if(!root)return JSON.stringify({ok:false,error:'sem documento'});" +
                    "var out=[];var visited=0;var CAP=6000;var MAXR=40;" +
                    "function pathOf(el){var parts=[];while(el&&el.parentElement){var p=el.parentElement;var idx=Array.prototype.indexOf.call(p.children,el);if(idx<0)break;parts.unshift(idx);el=p;}return parts.join('/');}" +
                    "function ownT(el){var o='';for(var i=0;i<el.childNodes.length&&o.length<110;i++){var n=el.childNodes[i];if(n.nodeType===3){var s=(n.nodeValue||'').replace(/\\s+/g,' ').trim();if(s)o+=(o?' ':'')+s;}}return o;}" +
                    "function push(el){var r=el.getBoundingClientRect?el.getBoundingClientRect():{left:0,top:0,width:0,height:0};var tx=ownT(el);if(tx.length>90)tx=tx.slice(0,90)+'…';" +
                    "out.push({p:pathOf(el),t:el.tagName?el.tagName.toLowerCase():'?',x:tx,r:[Math.round(r.left),Math.round(r.top),Math.round(r.width),Math.round(r.height)],v:!!(el.offsetParent||r.width||r.height)});}" +
                    "if(lq){try{var nl=document.querySelectorAll(qv);for(var i=0;i<nl.length&&out.length<MAXR;i++)push(nl[i]);}catch(e){}" +
                    "if(out.length===0){var walk=function(el,depth){if(!el||out.length>=MAXR||visited>=CAP||depth>40)return;visited++;" +
                    "var tag=el.tagName?el.tagName.toLowerCase():'';var cls=(typeof el.className==='string')?el.className:'';" +
                    "var al=el.getAttribute?String(el.getAttribute('aria-label')||''):'';var ph=el.getAttribute?String(el.getAttribute('placeholder')||''):'';" +
                    "var hay=(tag+' '+(el.id||'')+' '+cls+' '+ownT(el)+' '+al+' '+ph).toLowerCase();if(hay.indexOf(lq)>=0)push(el);" +
                    "var ks=el.children||[];for(var j=0;j<ks.length;j++)walk(ks[j],depth+1);};walk(root,0);}}" +
                    "return JSON.stringify({ok:true,count:out.length,visited:visited,items:out});" +
                    "}catch(e){return JSON.stringify({ok:false,error:String(e)});}})()";
            return evalObj(w, script, 5000).toString();
        } catch (Throwable t) {
            return err("falha na busca: " + t).toString();
        }
    }

    static String action(Activity a, int vid, String path, String act, String value) throws Exception {
        try {
            String p = path == null ? "" : path.trim();
            if (!validPath(p)) return err("path inválido").toString();
            String ac = act == null ? "" : act.trim().toLowerCase();
            if (!ac.matches("click|scroll|focus|blur|setvalue|clear")) return err("ação inválida (click|scroll|focus|blur|setvalue|clear)").toString();
            String val = value == null ? "" : value;
            if (val.length() > 4000) val = val.substring(0, 4000);
            final WebView w = pick(a, vid);
            if (w == null) return err("webview #" + vid + " não encontrado (recarregue)").toString();
            String script = "(function(){try{" + RESOLVE_JS +
                    "var pw=" + JSONObject.quote(p) + ";var el=__el(pw);if(!el)return JSON.stringify({ok:false,error:'nó não encontrado'});" +
                    "var act=" + JSONObject.quote(ac) + ";var val=" + JSONObject.quote(val) + ";" +
                    "if(act==='click'){try{el.scrollIntoView({block:'center',inline:'center'});}catch(e){}el.click();}" +
                    "else if(act==='scroll'){el.scrollIntoView({block:'center',inline:'center'});}" +
                    "else if(act==='focus'){el.focus();}else if(act==='blur'){el.blur();}" +
                    "else if(act==='setvalue'||act==='clear'){var vv=act==='clear'?'':val;" +
                    "var proto=el.tagName==='TEXTAREA'?HTMLTextAreaElement.prototype:(el.tagName==='SELECT'?HTMLSelectElement.prototype:HTMLInputElement.prototype);" +
                    "var d=Object.getOwnPropertyDescriptor(proto,'value');try{if(d&&d.set)d.set.call(el,vv);else el.value=vv;}catch(e){el.value=vv;}" +
                    "try{el.dispatchEvent(new Event('input',{bubbles:true}));el.dispatchEvent(new Event('change',{bubbles:true}));}catch(e){}}" +
                    "return JSON.stringify({ok:true,act:act,path:pw});" +
                    "}catch(e){return JSON.stringify({ok:false,error:String(e)});}})()";
            return evalObj(w, script, 3000).toString();
        } catch (Throwable t) {
            return err("falha na ação: " + t).toString();
        }
    }

    static String eval(Activity a, int vid, String code) throws Exception {
        try {
            String c = code == null ? "" : code.trim();
            if (c.length() == 0) return err("código vazio").toString();
            if (c.length() > 3000) return err("código grande demais (max 3000)").toString();
            final WebView w = pick(a, vid);
            if (w == null) return err("webview #" + vid + " não encontrado (recarregue)").toString();
            String script = "(function(){try{var c=" + JSONObject.quote(c) + ";var v=eval(c);var t=typeof v;var s;" +
                    "if(v===undefined)s='';else{try{s=JSON.stringify(v);}catch(e){s=String(v);}if(s===undefined)s=String(v);}" +
                    "if(s.length>4000)s=s.slice(0,4000)+'…';" +
                    "return JSON.stringify({ok:true,type:t,value:s});" +
                    "}catch(e){return JSON.stringify({ok:false,error:String(e)});}})()";
            return evalObj(w, script, 3500).toString();
        } catch (Throwable t) {
            return err("falha no eval: " + t).toString();
        }
    }
}
