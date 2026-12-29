// [MAHI68] FlexEntry — LSPosed/Xposed entry for ANON Flex (Android runtime explorer).
package com.anon.flex;

import android.app.Activity;
import android.view.KeyEvent;
import android.view.MotionEvent;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

public class FlexEntry implements IXposedHookLoadPackage {
    private static final String TAG = "AnonFlex";

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) throws Throwable {
        if (lpparam == null || lpparam.packageName == null) return;
        if ("com.anon.flex".equals(lpparam.packageName)) return;
        try {
            String dataDir = lpparam.appInfo == null ? null : lpparam.appInfo.dataDir;
            String apkPath = lpparam.appInfo == null ? null : lpparam.appInfo.sourceDir;
            if (apkPath == null && lpparam.appInfo != null) apkPath = lpparam.appInfo.publicSourceDir;
            FlexBridge.attach(lpparam.packageName, lpparam.processName, lpparam.classLoader, dataDir, apkPath);
            try {
                if (IgPort.wanted(dataDir)) IgPort.install(lpparam);
            } catch (Throwable ignored) {}
            try {
                DexCapture.install(lpparam.classLoader, dataDir, lpparam.packageName);
            } catch (Throwable ignored) {}

            XposedHelpers.findAndHookMethod(Activity.class, "onResume", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (param.thisObject instanceof Activity) {
                        TriggerWatcher.onResume((Activity) param.thisObject);
                    }
                }
            });

            XposedHelpers.findAndHookMethod(Activity.class, "dispatchTouchEvent", MotionEvent.class, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (param.thisObject instanceof Activity && param.args != null
                            && param.args.length > 0 && param.args[0] instanceof MotionEvent) {
                        TriggerWatcher.onTouch((Activity) param.thisObject, (MotionEvent) param.args[0]);
                    }
                }
            });

            XposedHelpers.findAndHookMethod(Activity.class, "dispatchKeyEvent", KeyEvent.class, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (param.thisObject instanceof Activity && param.args != null
                            && param.args.length > 0 && param.args[0] instanceof KeyEvent) {
                        if (TriggerWatcher.onKey((Activity) param.thisObject, (KeyEvent) param.args[0])) {
                            param.setResult(Boolean.TRUE);
                        }
                    }
                }
            });

            XposedBridge.log(TAG + ": hooked " + lpparam.packageName + "/" + lpparam.processName);
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": hook failed " + lpparam.packageName + " " + t);
        }
    }
}
