// [MAHI68] FlexPanel — in-app overlay WebView hosted inside the target Activity.
package com.anon.flex;

import android.app.Activity;
import android.graphics.Color;
import android.os.Build;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import java.lang.ref.WeakReference;

public final class FlexPanel {
    private static WeakReference<Activity> sHost = new WeakReference<Activity>(null);
    private static FlexPanel sPanel = null;

    private final Activity host;
    private final WebView web;
    private final ViewGroup container;

    private FlexPanel(Activity host, ViewGroup container, WebView web) {
        this.host = host;
        this.container = container;
        this.web = web;
    }

    public static void onHostResume(Activity activity) {
        sHost = new WeakReference<Activity>(activity);
        if (sPanel != null && sPanel.host != activity) {
            closePanel();
        }
    }

    public static Activity currentHost() {
        Activity a = sHost != null ? sHost.get() : null;
        return a;
    }

    public static WebView currentWeb() {
        FlexPanel p = sPanel;
        return p == null ? null : p.web;
    }

    public static boolean isOpenFor(Activity activity) {
        return sPanel != null && sPanel.host == activity && sPanel.container.getParent() != null;
    }

    public static void toggle(Activity activity) {
        if (activity == null) return;
        if (isOpenFor(activity)) {
            closePanel();
        } else {
            open(activity);
        }
    }

    public static void closeFor(Activity activity) {
        if (sPanel != null && sPanel.host == activity) closePanel();
    }

    public static void closePanel() {
        FlexPanel p = sPanel;
        sPanel = null;
        if (p == null) return;
        try {
            ViewGroup parent = (ViewGroup) p.container.getParent();
            if (parent != null) parent.removeView(p.container);
        } catch (Throwable ignored) {}
        try {
            p.web.removeJavascriptInterface("FlexNative");
            p.web.loadUrl("about:blank");
            p.web.destroy();
        } catch (Throwable ignored) {}
    }

    private static void open(final Activity activity) {
        closePanel();
        try {
            final WebView web = new WebView(activity);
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
            web.addJavascriptInterface(new FlexBridge(activity), "FlexNative");
            web.loadDataWithBaseURL("https://anon.flex.local/", UiAssets.fullHtml(), "text/html", "UTF-8", null);

            final ViewGroup decor = (ViewGroup) activity.getWindow().getDecorView();
            final ViewGroup container = new ViewGroup(activity) {
                @Override
                protected void onLayout(boolean changed, int l, int t, int r, int b) {
                    web.layout(0, 0, r - l, b - t);
                }
            };
            container.setBackgroundColor(Color.parseColor("#F20A0E14"));
            container.addView(web, new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            decor.addView(container, new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            container.bringToFront();

            sPanel = new FlexPanel(activity, container, web);
        } catch (Throwable t) {
            Alog.log("panel open failed: " + t);
        }
    }
}
