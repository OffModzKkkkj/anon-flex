// [MAHI68] IgPort — motor do InstaGlass (com.maciasdxv.igglass) empacotado no ANON Flex.
// O dex original do InstaGlass vai como classes2.dex; aqui so chamamos o HookEntry dele
// quando alguma regra ativa pede "glass:iglass" no app alvo.
package com.anon.flex;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;

import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

final class IgPort {
    private IgPort() {}

    private static final String TAG = "AnonFlex/IgPort";
    private static volatile boolean sLoaded = false;

    static boolean wanted(String dataDir) {
        if (dataDir != null && hasToken(new File(dataDir, "files/flex-mods.json"))) return true;
        return hasToken(new File("/data/local/tmp/anon-flex-rules.json"));
    }

    private static boolean hasToken(File f) {
        FileInputStream in = null;
        try {
            if (f == null || !f.isFile() || !f.canRead()) return false;
            in = new FileInputStream(f);
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] b = new byte[8192];
            int n;
            while (bo.size() < 2 * 1024 * 1024 && (n = in.read(b)) > 0) bo.write(b, 0, n);
            String s = new String(bo.toByteArray(), "UTF-8");
            return s.contains("glass:iglass");
        } catch (Throwable t) {
            return false;
        } finally {
            if (in != null) try { in.close(); } catch (Throwable ignored) {}
        }
    }

    static boolean install(XC_LoadPackage.LoadPackageParam lpparam) {
        if (sLoaded || lpparam == null) return false;
        if (!"com.instagram.android".equals(lpparam.packageName)) return false;
        if (lpparam.processName != null && !"com.instagram.android".equals(lpparam.processName)) return false;
        try {
            Class<?> c = Class.forName("com.maciasdxv.igglass.HookEntry", true, IgPort.class.getClassLoader());
            Object entry = c.newInstance();
            java.lang.reflect.Method m = c.getMethod("handleLoadPackage", XC_LoadPackage.LoadPackageParam.class);
            m.invoke(entry, lpparam);
            sLoaded = true;
            XposedBridge.log(TAG + ": InstaGlass armado (via ANON Flex) em " + lpparam.packageName);
            return true;
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": falha ao armar InstaGlass: " + t);
            return false;
        }
    }
}
