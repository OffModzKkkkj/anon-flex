// [MAHI68] SuiteBridge — ksu.exec/ksu.toast compatible bridge for the embedded anon-ksu WebUI.
package com.anon.flex;

import android.os.Handler;
import android.os.Looper;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;
import android.widget.Toast;

import org.json.JSONObject;

import java.lang.ref.WeakReference;

public class SuiteBridge {
    private final WeakReference<WebView> web;
    private final Handler main = new Handler(Looper.getMainLooper());

    public SuiteBridge(WebView w) {
        web = new WeakReference<WebView>(w);
    }

    private static String quote(String s) {
        return s == null ? "\"\"" : JSONObject.quote(s);
    }

    @JavascriptInterface
    public void exec(final String cmd, final String options, final String callback) {
        if (cmd == null || cmd.trim().length() == 0) {
            deliver(callback, -1, "", "empty command");
            return;
        }
        new Thread(new Runnable() {
            public void run() {
                String full = "export PATH=/data/adb/anon_phone/tools/bin:/data/adb/ksu/bin:/system/bin:/system/xbin:/vendor/bin:$PATH; "
                        + "cd /data/adb/anon_phone 2>/dev/null; " + cmd;
                Payload.Result r = Payload.sh(full, 180);
                deliver(callback, r.code, r.out, r.err);
            }
        }, "anon-suite").start();
    }

    private void deliver(final String cb, final int code, String out, String err) {
        if (cb == null || cb.length() == 0) return;
        if (out == null) out = "";
        if (err == null) err = "";
        if (out.length() > 4 * 1024 * 1024) out = out.substring(0, 4 * 1024 * 1024) + "\n[saida truncada]";
        final String js = "if (typeof window[" + quote(cb) + "] === 'function') window[" + quote(cb) + "]("
                + code + "," + quote(out) + "," + quote(err) + ");";
        main.post(new Runnable() {
            public void run() {
                WebView w = web.get();
                if (w == null) return;
                try { w.evaluateJavascript(js, null); } catch (Throwable ignored) {}
            }
        });
    }

    @JavascriptInterface
    public void toast(final String msg) {
        main.post(new Runnable() {
            public void run() {
                try {
                    WebView w = web.get();
                    if (w == null) return;
                    Toast.makeText(w.getContext().getApplicationContext(), String.valueOf(msg), Toast.LENGTH_SHORT).show();
                } catch (Throwable ignored) {}
            }
        });
    }
}
