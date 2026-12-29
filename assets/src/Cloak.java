// [MAHI68] Cloak — camuflagem no processo do app alvo (ação "cloak"): esconde root/LSPosed/Xposed
// de checagens comuns. Hooks de File.exists/isFile/isDirectory/canRead, Runtime.exec/ProcessBuilder
// e filtragem de stack trace. Instalado uma vez por processo na primeira activity hookada.
package com.anon.flex;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Locale;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

final class Cloak {
    private Cloak() {}

    private static final String TAG = "AnonFlex/Cloak";
    private static volatile boolean sInstalled = false;
    private static final ThreadLocal<Boolean> sBusy = new ThreadLocal<Boolean>();
    private static volatile boolean sHideFiles = true;
    private static volatile boolean sHideExec = true;
    private static volatile boolean sHideStack = true;

    private static final String[] SUSPECT = {
            "/su", "superuser", "magisk", "kernelsu", "ksud", "apatch",
            "lsposed", "lspd", "xposed", "edxposed", "riru", "zygisk", "/data/adb",
            "daemonsu", "frida", "substrate"
    };

    private static boolean suspiciousPath(String p) {
        if (p == null || p.length() == 0) return false;
        String low = p.toLowerCase(Locale.US);
        if (low.endsWith("/su") || low.contains("/su/") || low.equals("su")) return true;
        for (int i = 0; i < SUSPECT.length; i++) {
            if (low.contains(SUSPECT[i])) return true;
        }
        return false;
    }

    private static boolean suspiciousCmd(String c) {
        if (c == null || c.length() == 0) return false;
        String low = " " + c.toLowerCase(Locale.US) + " ";
        return low.contains("which su") || low.contains(" su ") || low.contains("/su ")
                || low.contains("magisk") || low.contains("ksud") || low.contains("kernelsu")
                || low.contains("lsposed") || low.contains("xposed") || low.contains("frida");
    }

    private static boolean suspiciousFrame(StackTraceElement e) {
        if (e == null) return false;
        String c = e.getClassName();
        if (c == null) return false;
        String low = c.toLowerCase(Locale.US);
        return low.contains("xposed") || low.contains("lsposed") || low.contains("de.robv")
                || low.contains("epic.hook") || low.contains("frida");
    }

    static synchronized void apply(String pkg, org.json.JSONObject args) {
        if (args != null) {
            sHideFiles = args.optBoolean("files", true);
            sHideExec = args.optBoolean("exec", true);
            sHideStack = args.optBoolean("stack", true);
        }
        if (sInstalled) return;
        sInstalled = true;
        try {
            if (sHideFiles) {
                hookFile("java.io.File", "exists", false);
                hookFile("java.io.File", "isFile", false);
                hookFile("java.io.File", "isDirectory", false);
                hookFile("java.io.File", "canRead", false);
                hookFile("java.io.File", "canExecute", false);
                hookFile("java.io.File", "lastModified", true);
                hookFile("java.io.File", "length", true);
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": files hook erro " + t);
        }
        try {
            if (sHideExec) {
                XC_MethodHook execHook = new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (Boolean.TRUE.equals(sBusy.get())) return;
                        try {
                            String cmd = "";
                            if (param.args != null && param.args.length > 0) {
                                Object a0 = param.args[0];
                                if (a0 instanceof String) cmd = (String) a0;
                                else if (a0 instanceof String[]) {
                                    StringBuilder sb = new StringBuilder();
                                    String[] arr = (String[]) a0;
                                    for (int i = 0; i < arr.length; i++) sb.append(arr[i]).append(' ');
                                    cmd = sb.toString();
                                } else if (a0 != null) cmd = String.valueOf(a0);
                            }
                            if (suspiciousCmd(cmd)) param.setThrowable(new IOException("Cannot run program"));
                        } catch (Throwable ignored) {}
                    }
                };
                hookAll("java.lang.Runtime", "exec", execHook);
                hookAll("java.lang.ProcessBuilder", "start", execHook);
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": exec hook erro " + t);
        }
        try {
            if (sHideStack) {
                XC_MethodHook stackHook = new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (Boolean.TRUE.equals(sBusy.get())) return;
                        try {
                            sBusy.set(Boolean.TRUE);
                            Object r = param.getResult();
                            if (!(r instanceof StackTraceElement[])) return;
                            StackTraceElement[] all = (StackTraceElement[]) r;
                            ArrayList<StackTraceElement> keep = new ArrayList<StackTraceElement>(all.length);
                            for (int i = 0; i < all.length; i++) {
                                if (!suspiciousFrame(all[i])) keep.add(all[i]);
                            }
                            if (keep.size() != all.length) {
                                param.setResult(keep.toArray(new StackTraceElement[keep.size()]));
                            }
                        } catch (Throwable ignored) {
                        } finally {
                            sBusy.remove();
                        }
                    }
                };
                hookAll("java.lang.Throwable", "getStackTrace", stackHook);
                hookAll("java.lang.Thread", "getStackTrace", stackHook);
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": stack hook erro " + t);
        }
        XposedBridge.log(TAG + ": cloak ativo em " + pkg + " files=" + sHideFiles + " exec=" + sHideExec + " stack=" + sHideStack);
    }

    private static void hookFile(String cls, String method, final boolean longResult) {
        XC_MethodHook h = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (Boolean.TRUE.equals(sBusy.get())) return;
                try {
                    if (!(param.thisObject instanceof File)) return;
                    File f = (File) param.thisObject;
                    if (suspiciousPath(f.getPath())) {
                        if (longResult) param.setResult(Long.valueOf(0L));
                        else param.setResult(Boolean.FALSE);
                    }
                } catch (Throwable ignored) {}
            }
        };
        hookAll(cls, method, h);
    }

    private static void hookAll(String cls, final String method, XC_MethodHook h) {
        try {
            Class<?> c = Class.forName(cls);
            XposedBridge.hookAllMethods(c, method, h);
        } catch (Throwable t) {
            XposedBridge.log(TAG + " hook " + cls + "." + method + " erro " + t);
        }
    }
}
