// [MAHI68] AppTools — installed app inventory + live app management (Flex "apps" tab).
package com.anon.flex;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.PermissionInfo;
import android.content.pm.ProviderInfo;
import android.content.pm.ServiceInfo;
import android.net.Uri;
import android.provider.Settings;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.TimeUnit;

final class AppTools {
    private AppTools() {}

    private static final long CACHE_TTL_MS = 30000L;
    private static volatile long sCacheTime = 0L;
    private static volatile String sCacheJson = null;

    private static JSONObject ok(String key, Object val) {
        try {
            JSONObject o = new JSONObject();
            o.put("ok", true);
            if (key != null) o.put(key, val);
            return o;
        } catch (Throwable t) {
            return new JSONObject();
        }
    }

    private static JSONObject err(String msg) {
        try {
            return new JSONObject().put("ok", false).put("error", msg == null ? "error" : msg);
        } catch (Throwable t) {
            return new JSONObject();
        }
    }

    static String list(Activity a, String query) {
        try {
            if (a == null) return err("no activity").toString();
            String q = query == null ? "" : query.trim().toLowerCase();
            long now = System.currentTimeMillis();
            String cache = sCacheJson;
            if (cache == null || now - sCacheTime > CACHE_TTL_MS) {
                cache = buildList(a).toString();
                sCacheJson = cache;
                sCacheTime = now;
            }
            if (q.length() == 0) return cache;
            // filter server-side from cached json
            JSONObject root = new JSONObject(cache);
            JSONArray all = root.optJSONArray("apps");
            JSONArray out = new JSONArray();
            if (all != null) {
                for (int i = 0; i < all.length(); i++) {
                    JSONObject it = all.optJSONObject(i);
                    if (it == null) continue;
                    String pkg = it.optString("pkg", "").toLowerCase();
                    String label = it.optString("label", "").toLowerCase();
                    if (pkg.contains(q) || label.contains(q)) out.put(it);
                }
            }
            JSONObject r = new JSONObject();
            r.put("apps", out);
            r.put("count", out.length());
            r.put("total", root.optInt("total", 0));
            r.put("ts", root.optLong("ts", 0L));
            return r.toString();
        } catch (Throwable t) {
            return err(String.valueOf(t)).toString();
        }
    }

    private static JSONObject buildList(Activity a) throws Throwable {
        PackageManager pm = a.getPackageManager();
        List<ApplicationInfo> apps = pm.getInstalledApplications(0);
        ArrayList<JSONObject> rows = new ArrayList<JSONObject>();
        int total = apps == null ? 0 : apps.size();
        String self = a.getPackageName();
        if (apps != null) {
            for (ApplicationInfo ai : apps) {
                if (ai == null) continue;
                try {
                    JSONObject o = new JSONObject();
                    o.put("pkg", ai.packageName);
                    String label;
                    try {
                        label = String.valueOf(ai.loadLabel(pm));
                    } catch (Throwable t) {
                        label = ai.packageName;
                    }
                    o.put("label", label);
                    o.put("uid", ai.uid);
                    boolean sys = (ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
                    boolean updatedSys = (ai.flags & ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0;
                    o.put("system", sys && !updatedSys);
                    o.put("enabled", ai.enabled);
                    o.put("stopped", (ai.flags & ApplicationInfo.FLAG_STOPPED) != 0);
                    o.put("apk", ai.sourceDir == null ? "" : ai.sourceDir);
                    o.put("self", ai.packageName.equals(self));
                    String ver = "";
                    try {
                        PackageInfo pi = pm.getPackageInfo(ai.packageName, 0);
                        ver = pi.versionName == null ? "" : pi.versionName;
                        o.put("versionCode", pi.getLongVersionCode());
                    } catch (Throwable ignored) {}
                    o.put("version", ver);
                    boolean launchable = false;
                    try {
                        launchable = pm.getLaunchIntentForPackage(ai.packageName) != null;
                    } catch (Throwable ignored) {}
                    o.put("launchable", launchable);
                    rows.add(o);
                } catch (Throwable ignored) {}
            }
        }
        Collections.sort(rows, new Comparator<JSONObject>() {
            public int compare(JSONObject x, JSONObject y) {
                boolean xs = x.optBoolean("system", false);
                boolean ys = y.optBoolean("system", false);
                if (xs != ys) return xs ? 1 : -1;
                int c = x.optString("label", "").compareToIgnoreCase(y.optString("label", ""));
                if (c != 0) return c;
                return x.optString("pkg", "").compareTo(y.optString("pkg", ""));
            }
        });
        JSONArray arr = new JSONArray();
        for (JSONObject o : rows) arr.put(o);
        JSONObject root = new JSONObject();
        root.put("apps", arr);
        root.put("count", arr.length());
        root.put("total", total);
        root.put("ts", System.currentTimeMillis());
        return root;
    }

    static String info(Activity a, String pkg) {
        try {
            if (a == null) return err("no activity").toString();
            if (!valid(pkg)) return err("invalid package").toString();
            PackageManager pm = a.getPackageManager();
            int flags = PackageManager.GET_PERMISSIONS | PackageManager.GET_ACTIVITIES
                    | PackageManager.GET_SERVICES | PackageManager.GET_RECEIVERS
                    | PackageManager.GET_PROVIDERS;
            PackageInfo pi = pm.getPackageInfo(pkg, flags);
            ApplicationInfo ai = pi.applicationInfo;
            JSONObject o = new JSONObject();
            o.put("ok", true);
            o.put("pkg", pkg);
            o.put("label", ai == null ? pkg : String.valueOf(ai.loadLabel(pm)));
            o.put("versionName", pi.versionName == null ? "" : pi.versionName);
            o.put("versionCode", pi.getLongVersionCode());
            o.put("uid", pi.applicationInfo == null ? 0 : pi.applicationInfo.uid);
            o.put("system", ai != null && (ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0);
            o.put("enabled", ai != null && ai.enabled);
            o.put("dataDir", ai == null ? "" : String.valueOf(ai.dataDir));
            o.put("sourceDir", ai == null ? "" : String.valueOf(ai.sourceDir));
            o.put("targetSdk", pi.applicationInfo == null ? 0 : pi.applicationInfo.targetSdkVersion);
            o.put("minSdk", pi.applicationInfo == null ? 0 : pi.applicationInfo.minSdkVersion);
            boolean launchable = false;
            try {
                launchable = pm.getLaunchIntentForPackage(pkg) != null;
            } catch (Throwable ignored) {}
            o.put("launchable", launchable);

            JSONArray perms = new JSONArray();
            if (pi.requestedPermissions != null) {
                for (String p : pi.requestedPermissions) {
                    JSONObject po = new JSONObject();
                    po.put("name", p);
                    boolean granted = false;
                    try {
                        granted = pm.checkPermission(p, pkg) == PackageManager.PERMISSION_GRANTED;
                    } catch (Throwable ignored) {}
                    po.put("granted", granted);
                    perms.put(po);
                }
            }
            o.put("permissions", perms);

            o.put("activities", namesOf(pi.activities));
            o.put("services", namesOf(pi.services));
            o.put("receivers", namesOf(pi.receivers));
            o.put("providers", providerNames(pi.providers));
            return o.toString();
        } catch (Throwable t) {
            return err(String.valueOf(t)).toString();
        }
    }

    private static JSONArray namesOf(ActivityInfo[] arr) throws Throwable {
        JSONArray out = new JSONArray();
        if (arr == null) return out;
        for (int i = 0; i < arr.length && i < 120; i++) {
            if (arr[i] != null) out.put(arr[i].name);
        }
        return out;
    }

    private static JSONArray namesOf(ServiceInfo[] arr) throws Throwable {
        JSONArray out = new JSONArray();
        if (arr == null) return out;
        for (int i = 0; i < arr.length && i < 120; i++) {
            if (arr[i] != null) out.put(arr[i].name);
        }
        return out;
    }

    private static JSONArray providerNames(ProviderInfo[] arr) throws Throwable {
        JSONArray out = new JSONArray();
        if (arr == null) return out;
        for (int i = 0; i < arr.length && i < 120; i++) {
            if (arr[i] != null) out.put(arr[i].name);
        }
        return out;
    }

    private static boolean valid(String s) {
        return s != null && s.length() > 0 && s.matches("[A-Za-z0-9_.]+");
    }

    private static JSONObject runRoot(String cmd) {
        Process p = null;
        try {
            String su = new java.io.File("/system/bin/su").exists() ? "/system/bin/su" : "su";
            ProcessBuilder pb = new ProcessBuilder(su, "-c", cmd);
            pb.redirectErrorStream(true);
            p = pb.start();
            final StringBuilder sb = new StringBuilder();
            final Process fp = p;
            Thread reader = new Thread(new Runnable() {
                public void run() {
                    try {
                        BufferedReader br = new BufferedReader(new InputStreamReader(fp.getInputStream(), "UTF-8"));
                        String line;
                        int total = 0;
                        while ((line = br.readLine()) != null) {
                            if (total < 4000) {
                                sb.append(line).append('\n');
                                total += line.length() + 1;
                            }
                        }
                    } catch (Throwable ignored) {}
                }
            });
            reader.start();
            boolean done = p.waitFor(8, TimeUnit.SECONDS);
            if (!done) {
                p.destroyForcibly();
                return err("root command timed out (grant root in KernelSU Manager, then retry)");
            }
            reader.join(1000);
            int rc = p.exitValue();
            JSONObject o = new JSONObject();
            o.put("ok", rc == 0);
            if (rc != 0) o.put("error", "exit " + rc);
            o.put("exit", rc);
            o.put("output", sb.toString().trim());
            return o;
        } catch (Throwable t) {
            if (p != null) try { p.destroyForcibly(); } catch (Throwable ignored) {}
            return err(String.valueOf(t));
        }
    }

    static String action(Activity a, String pkg, String action, String arg) {
        try {
            if (a == null) return err("no activity").toString();
            if (!valid(pkg)) return err("invalid package").toString();
            String act = action == null ? "" : action.trim();
            if ("info".equals(act)) return info(a, pkg);
            if ("launch".equals(act)) {
                Intent i = a.getPackageManager().getLaunchIntentForPackage(pkg);
                if (i == null) return err("no launcher activity").toString();
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                a.startActivity(i);
                return ok("pkg", pkg).put("action", "launch").toString();
            }
            if ("details".equals(act)) {
                Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + pkg));
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                a.startActivity(i);
                return ok("pkg", pkg).put("action", "details").toString();
            }
            if ("stop".equals(act) || "force-stop".equals(act)) {
                JSONObject r = runRoot("am force-stop " + pkg);
                r.put("action", "stop");
                r.put("pkg", pkg);
                return r.toString();
            }
            if ("clear".equals(act)) {
                JSONObject r = runRoot("pm clear " + pkg);
                r.put("action", "clear");
                r.put("pkg", pkg);
                return r.toString();
            }
            if ("disable".equals(act)) {
                JSONObject r = runRoot("pm disable-user --user 0 " + pkg);
                r.put("action", "disable");
                r.put("pkg", pkg);
                return r.toString();
            }
            if ("enable".equals(act)) {
                JSONObject r = runRoot("pm enable " + pkg);
                r.put("action", "enable");
                r.put("pkg", pkg);
                return r.toString();
            }
            if ("uninstall".equals(act)) {
                JSONObject r = runRoot("pm uninstall --user 0 " + pkg);
                r.put("action", "uninstall");
                r.put("pkg", pkg);
                return r.toString();
            }
            if ("grant".equals(act) || "revoke".equals(act)) {
                String perm = arg == null ? "" : arg.trim();
                if (!valid(perm) || perm.indexOf('.') < 0) return err("invalid permission").toString();
                String cmd = ("grant".equals(act) ? "pm grant " : "pm revoke ") + pkg + " " + perm;
                JSONObject r = runRoot(cmd);
                r.put("action", act);
                r.put("pkg", pkg);
                r.put("permission", perm);
                return r.toString();
            }
            return err("unknown action: " + act).toString();
        } catch (Throwable t) {
            return err(String.valueOf(t)).toString();
        }
    }
}
