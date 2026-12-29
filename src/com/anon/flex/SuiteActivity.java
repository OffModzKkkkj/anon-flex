// [MAHI68] SuiteActivity — embedded anon-ksu WebUI: every module function lives in the APK now.
package com.anon.flex;

import android.app.Activity;
import android.content.Context;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.ViewGroup;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.TextView;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.Map;

public class SuiteActivity extends Activity {
    private WebView web;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        TextView loading = new TextView(this);
        loading.setText("[MAHI68] preparando runtime anon...");
        loading.setTextColor(Color.parseColor("#4CC9F0"));
        loading.setGravity(Gravity.CENTER);
        loading.setBackgroundColor(Color.parseColor("#05070C"));
        setContentView(loading, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        new Thread(new Runnable() {
            public void run() {
                final Context ctx = getApplicationContext();
                boolean ok = false;
                for (int i = 0; i < 3 && !ok; i++) {
                    ok = Payload.ensure(ctx);
                    if (!ok) try { Thread.sleep(1200); } catch (Throwable ignored) {}
                }
                final boolean ready = ok;
                runOnUiThread(new Runnable() {
                    public void run() {
                        if (isFinishing()) return;
                        showSuite(ready);
                    }
                });
            }
        }, "anon-suite-prep").start();
    }

    private void showSuite(boolean ready) {
        web = new WebView(this);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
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
        web.setBackgroundColor(Color.parseColor("#05070C"));
        web.setWebChromeClient(new WebChromeClient());
        web.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest req) {
                Uri u = req == null ? null : req.getUrl();
                if (u == null) return null;
                String p = u.getPath();
                if (p == null) return null;
                while (p.startsWith("/")) p = p.substring(1);
                if (!p.matches("[A-Za-z0-9_.\\-]+")) return notFound();
                try {
                    InputStream is = getAssets().open("webroot/" + p);
                    String mime = p.endsWith(".css") ? "text/css"
                            : p.endsWith(".js") ? "application/javascript"
                            : p.endsWith(".html") ? "text/html" : "application/octet-stream";
                    return new WebResourceResponse(mime, "utf-8", is);
                } catch (IOException e) {
                    return notFound();
                }
            }

            private WebResourceResponse notFound() {
                Map<String, String> h = new HashMap<String, String>();
                return new WebResourceResponse("text/plain", "utf-8", 404, "Not Found", h,
                        new ByteArrayInputStream(new byte[0]));
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return true;
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                return true;
            }
        });
        web.addJavascriptInterface(new SuiteBridge(web), "AnonNative");

        String html = null;
        try {
            InputStream is = getAssets().open("webroot/index.html");
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
            is.close();
            html = new String(bos.toByteArray(), "UTF-8");
        } catch (Throwable ignored) {}
        if (html == null) {
            html = "<html><body style='background:#05070c;color:#f22;font-family:monospace'>"
                    + "[MAHI68] webroot ausente no APK</body></html>";
        }
        setContentView(web, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        web.loadDataWithBaseURL("https://anon.suite.local/index.html", html, "text/html", "UTF-8", null);
    }

    @Override
    public void onBackPressed() {
        if (web != null && web.canGoBack()) {
            web.goBack();
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        try {
            if (web != null) {
                web.removeJavascriptInterface("AnonNative");
                web.loadUrl("about:blank");
                web.destroy();
            }
        } catch (Throwable ignored) {}
        web = null;
        super.onDestroy();
    }
}
