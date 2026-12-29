// [MAHI68] WelcomeActivity — standalone WebUI host for ANON Flex.
package com.anon.flex;

import android.app.Activity;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.view.ViewGroup;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

public class WelcomeActivity extends Activity {
    private WebView web;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        web = new WebView(this);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setSupportZoom(false);
        s.setBuiltInZoomControls(false);
        s.setDisplayZoomControls(false);
        s.setTextZoom(100);
        s.setMediaPlaybackRequiresUserGesture(true);
        if (Build.VERSION.SDK_INT >= 21) {
            s.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        }
        web.setBackgroundColor(Color.parseColor("#0B1118"));
        web.setWebChromeClient(new WebChromeClient());
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                return true;
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, android.webkit.WebResourceRequest request) {
                return true;
            }
        });
        web.addJavascriptInterface(new FlexBridge(this), "FlexNative");
        web.loadDataWithBaseURL("https://anon.flex.local/", UiAssets.fullHtml(), "text/html", "UTF-8", null);
        setContentView(web, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        final android.content.Context app = getApplicationContext();
        new Thread(new Runnable() {
            public void run() {
                try { Payload.ensure(app); } catch (Throwable ignored) {}
            }
        }, "anon-payload").start();
        try {
            String cli = getIntent() == null ? null : getIntent().getStringExtra("anon_cmd");
            if (cli != null && cli.trim().length() > 0) FlexCli.exec(this, cli);
        } catch (Throwable ignored) {}
    }

    // avalia JS na pagina (usado por "ui:<delayMs>:<js>" no CLI e testes)
    void evalUi(final String js, final long delayMs) {
        if (js == null || js.trim().length() == 0) return;
        Runnable r = new Runnable() {
            public void run() {
                try {
                    if (web != null) web.evaluateJavascript(js, null);
                } catch (Throwable ignored) {}
            }
        };
        try {
            if (delayMs > 0) new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(r, delayMs);
            else runOnUiThread(r);
        } catch (Throwable ignored) {}
    }

    // avalia JS e grava o resultado JSON em files/cli.out ("uiout:<delayMs>:<js>")
    void evalUiOut(final String js, final long delayMs) {
        if (js == null || js.trim().length() == 0) return;
        Runnable r = new Runnable() {
            public void run() {
                try {
                    if (web == null) return;
                    web.evaluateJavascript(js, new android.webkit.ValueCallback<String>() {
                        public void onReceiveValue(String v) {
                            java.io.FileOutputStream fos = null;
                            try {
                                java.io.File f = new java.io.File(getFilesDir(), "cli.out");
                                fos = new java.io.FileOutputStream(f);
                                String txt = v == null ? "null" : String.valueOf(v);
                                fos.write(txt.getBytes("UTF-8"));
                                fos.flush();
                            } catch (Throwable ignored) {
                            } finally {
                                if (fos != null) try { fos.close(); } catch (Throwable ignored) {}
                            }
                        }
                    });
                } catch (Throwable ignored) {}
            }
        };
        try {
            if (delayMs > 0) new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(r, delayMs);
            else runOnUiThread(r);
        } catch (Throwable ignored) {}
    }

    @Override
    protected void onDestroy() {
        try {
            if (web != null) {
                web.removeJavascriptInterface("FlexNative");
                web.loadUrl("about:blank");
                web.destroy();
            }
        } catch (Throwable ignored) {}
        web = null;
        super.onDestroy();
    }
}
