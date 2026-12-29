// [MAHI68] PixNotifyService — escuta notificacoes do Nubank, detecta PIX recebido e grava
// um JSON por evento em Download/MTK/pixnotify (MediaStore no Android 10+).
package com.anon.flex;

import android.app.Notification;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.provider.Settings;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class PixNotifyService extends NotificationListenerService {
    private static final String TAG = "AnonFlex/PixNotify";
    private static final String PREFS = "anon_flex_pixnotify";
    private static final String KEY_RECENT = "recent_keys";
    private static final int MAX_RECENT = 50;
    private static final String DIR_REL = "Download/MTK/pixnotify";

    private static final Pattern PIX_WORD = Pattern.compile("pix", Pattern.CASE_INSENSITIVE);
    private static final Pattern RECEIVED_WORD = Pattern.compile(
            "recebeu|recebido|recebida|entrada|transfer|caiu", Pattern.CASE_INSENSITIVE);
    private static final Pattern NEGATIVE_WORD = Pattern.compile(
            "enviad|enviou|pagou|pagamento|transferiu|transferindo|agendad|saque|d[eé]bit",
            Pattern.CASE_INSENSITIVE);
    // R$ 1.234,56 ou R$1234,56
    private static final Pattern VALUE_RE = Pattern.compile(
            "R\\$\\s*([0-9]{1,3}(?:\\.[0-9]{3})*|[0-9]+),([0-9]{2})");

    private static volatile String lastEventJson = "";

    private static boolean isNubankPackage(String pkg) {
        if (pkg == null) return false;
        if ("com.nu.production".equals(pkg)) return true;
        String lp = pkg.toLowerCase(Locale.US);
        return lp.contains("nubank") || lp.contains("nu.production");
    }

    private static void collect(Object o, List<String> out) {
        if (o == null || out == null) return;
        try {
            if (o instanceof CharSequence) {
                String s = o.toString().trim();
                if (s.length() > 0) out.add(s);
            } else if (o instanceof CharSequence[]) {
                CharSequence[] arr = (CharSequence[]) o;
                for (int i = 0; i < arr.length; i++) {
                    if (arr[i] != null) {
                        String s = arr[i].toString().trim();
                        if (s.length() > 0) out.add(s);
                    }
                }
            } else if (o instanceof Object[]) {
                Object[] arr = (Object[]) o;
                for (int i = 0; i < arr.length; i++) collect(arr[i], out);
            }
        } catch (Throwable ignored) {}
    }

    private static String joinUnique(List<String> parts) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.size(); i++) {
            String s = parts.get(i);
            if (s == null || s.length() == 0) continue;
            if (sb.length() > 0 && sb.indexOf(s) >= 0) continue;
            if (sb.length() > 0) sb.append('\n');
            sb.append(s);
        }
        return sb.toString();
    }

    // procura " de " ignorando "de R$ ..." e "de valor ..."
    private static int senderDeIndex(String lowerAll, String text, int start) {
        int search = Math.max(0, start);
        while (true) {
            int p = lowerAll.indexOf(" de ", search);
            if (p < 0) return -1;
            String after = text.substring(p + 4).trim().toLowerCase(Locale.US);
            if (!after.startsWith("r$") && !after.startsWith("valor")) return p;
            search = p + 4;
        }
    }

    private static String extractSender(String text) {
        try {
            if (text == null) return "";
            String lowerAll = text.toLowerCase(Locale.US);
            int from = 0;
            Matcher vm = VALUE_RE.matcher(text);
            if (vm.find()) from = vm.end();
            int idx = senderDeIndex(lowerAll, text, from);
            if (idx < 0) idx = senderDeIndex(lowerAll, text, 0);
            if (idx < 0) return "";
            String s = text.substring(idx + 4).trim();
            int nl = s.indexOf('\n');
            if (nl >= 0) s = s.substring(0, nl);
            String sl = s.toLowerCase(Locale.US);
            String[] cuts = {" - ", " | ", ", ", ". ", " as ", " às ", " no ", " na ", " em ", " com "};
            for (int i = 0; i < cuts.length; i++) {
                int c = sl.indexOf(cuts[i]);
                if (c > 0) {
                    s = s.substring(0, c);
                    sl = s.toLowerCase(Locale.US);
                }
            }
            s = s.trim();
            while (s.length() > 0 && ",.;:-".indexOf(s.charAt(s.length() - 1)) >= 0) {
                s = s.substring(0, s.length() - 1).trim();
            }
            if (s.length() > 60) s = s.substring(0, 60).trim();
            return s;
        } catch (Throwable t) {
            return "";
        }
    }

    // retorna true se a chave ja foi processada; senao grava no historico (ultimas 50)
    private static synchronized boolean isDuplicate(Context ctx, String key) {
        try {
            SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            String raw = sp.getString(KEY_RECENT, "");
            String[] arr = raw.length() == 0 ? new String[0] : raw.split("\n");
            for (int i = 0; i < arr.length; i++) {
                if (key.equals(arr[i])) return true;
            }
            StringBuilder nb = new StringBuilder();
            int start = Math.max(0, arr.length - (MAX_RECENT - 1));
            for (int i = start; i < arr.length; i++) {
                if (arr[i] != null && arr[i].length() > 0) nb.append(arr[i]).append('\n');
            }
            nb.append(key);
            sp.edit().putString(KEY_RECENT, nb.toString()).apply();
            return false;
        } catch (Throwable t) {
            return false;
        }
    }

    private static void writeEventFile(Context ctx, String name, byte[] bytes) {
        if (ctx == null) return;
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                ContentResolver cr = ctx.getContentResolver();
                ContentValues cv = new ContentValues();
                cv.put(MediaStore.Downloads.DISPLAY_NAME, name);
                cv.put(MediaStore.Downloads.MIME_TYPE, "application/json");
                cv.put(MediaStore.Downloads.RELATIVE_PATH, DIR_REL);
                cv.put(MediaStore.Downloads.IS_PENDING, 1);
                Uri uri = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
                if (uri == null) {
                    Log.w(TAG, "MediaStore insert retornou null");
                    return;
                }
                try {
                    OutputStream os = cr.openOutputStream(uri);
                    if (os == null) throw new java.io.IOException("openOutputStream null");
                    try {
                        os.write(bytes);
                        os.flush();
                    } finally {
                        try { os.close(); } catch (Throwable ignored) {}
                    }
                    ContentValues done = new ContentValues();
                    done.put(MediaStore.Downloads.IS_PENDING, 0);
                    cr.update(uri, done, null, null);
                } catch (Throwable t) {
                    Log.w(TAG, "falha ao gravar " + name + ": " + t);
                    try { cr.delete(uri, null, null); } catch (Throwable ignored) {}
                }
            } else {
                File dir = new File(Environment.getExternalStoragePublicDirectory(
                        Environment.DIRECTORY_DOWNLOADS), "MTK/pixnotify");
                if (!dir.exists() && !dir.mkdirs()) {
                    Log.w(TAG, "nao cria " + dir);
                    return;
                }
                File f = new File(dir, name);
                FileOutputStream fo = new FileOutputStream(f);
                try {
                    fo.write(bytes);
                    fo.flush();
                } finally {
                    try { fo.close(); } catch (Throwable ignored) {}
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "writeEventFile: " + t);
        }
    }

    // Separa a decisao/parse do callback para permitir autoteste sem notification real.
    static JSONObject parsePix(String pkg, String title, String texto, long post) {
        try {
            if (texto == null || texto.length() == 0) return null;
            if (!PIX_WORD.matcher(texto).find()) return null;
            if (NEGATIVE_WORD.matcher(texto).find()) return null;
            boolean received = RECEIVED_WORD.matcher(texto).find();
            boolean hasRs = texto.contains("R$");
            if (!(received || hasRs)) return null;
            Matcher vm = VALUE_RE.matcher(texto);
            if (!vm.find()) return null;
            long cents;
            try {
                String whole = vm.group(1).replace(".", "");
                String frac = vm.group(2);
                cents = Long.parseLong(whole) * 100L + Long.parseLong(frac);
            } catch (Throwable t) {
                return null;
            }
            if (cents <= 0) return null;
            JSONObject ev = new JSONObject();
            ev.put("valor_cents", cents);
            ev.put("titulo", title == null ? "" : title);
            ev.put("texto", texto);
            ev.put("pkg", pkg == null ? "" : pkg);
            ev.put("postado_em", post);
            ev.put("remetente", extractSender(texto));
            return ev;
        } catch (Throwable t) {
            return null;
        }
    }

    // autoteste deterministico: amostras ficticias de PIX recebido/enviado e formato de valor.
    static String selfTest() {
        JSONObject out = new JSONObject();
        JSONArray cases = new JSONArray();
        int pass = 0, fail = 0;
        try {
            String[][] good = {
                {"recebido_valor_primeiro", "Pix recebido", "Você recebeu um Pix de R$ 1.234,56 de João Silva", "123456", "João Silva"},
                {"recebido_sem_valor_primeiro", "Nubank", "Pix recebido de Maria Souza no valor de R$ 50,00", "5000", "Maria Souza"},
                {"transferencia_recebida", "Pix recebido", "Transferência de R$ 1.000,00 de Empresa XYZ Ltda", "100000", "Empresa XYZ Ltda"},
                {"titulo_e_texto_curto", "Pix recebido", "R$ 50,00 de Ana Paula", "5000", "Ana Paula"}
            };
            for (int i = 0; i < good.length; i++) {
                JSONObject c = new JSONObject();
                c.put("case", good[i][0]);
                JSONObject ev = parsePix("com.nu.production", good[i][1], good[i][2], 123L);
                boolean ok = ev != null
                        && ev.optLong("valor_cents", -1L) == Long.parseLong(good[i][3])
                        && good[i][4].equals(ev.optString("remetente", ""));
                if (ev != null) {
                    c.put("cents", ev.optLong("valor_cents", -1L));
                    c.put("remetente", ev.optString("remetente", ""));
                } else {
                    c.put("error", "rejeitado");
                }
                c.put("ok", ok);
                cases.put(c);
                if (ok) pass++; else fail++;
            }
            String[][] bad = {
                {"pix_enviado", "Pix enviado", "Você enviou um Pix de R$ 200,00 para João Silva"},
                {"pix_transferido", "Nubank", "Você transferiu um Pix de R$ 30,00 para Maria"},
                {"sem_pix", "Nubank", "Compra aprovada no cartão de R$ 89,90"},
                {"valor_zero", "Pix recebido", "Você recebeu um Pix de R$ 0,00 de Fulano"},
                {"sem_valor", "Pix recebido", "Pix recebido de João Silva"}
            };
            for (int i = 0; i < bad.length; i++) {
                JSONObject c = new JSONObject();
                c.put("case", bad[i][0]);
                JSONObject ev = parsePix("com.nu.production", bad[i][1], bad[i][2], 123L);
                boolean ok = ev == null;
                c.put("ok", ok);
                if (!ok) c.put("unexpected", ev.toString());
                cases.put(c);
                if (ok) pass++; else fail++;
            }
        } catch (Throwable t) {
            fail++;
            try { out.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
        }
        try {
            out.put("ok", fail == 0);
            out.put("pass", pass);
            out.put("fail", fail);
            out.put("cases", cases);
        } catch (Throwable ignored) {}
        return out.toString();
    }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        try {
            if (sbn == null) return;
            String pkg = sbn.getPackageName();
            if (!isNubankPackage(pkg)) return;
            Notification n = sbn.getNotification();
            if (n == null) return;
            Bundle extras = n.extras;
            if (extras == null) return;

            List<String> parts = new ArrayList<String>();
            Object titleObj = extras.get(Notification.EXTRA_TITLE);
            collect(titleObj, parts);
            collect(extras.get(Notification.EXTRA_TEXT), parts);
            collect(extras.get(Notification.EXTRA_BIG_TEXT), parts);
            collect(extras.get(Notification.EXTRA_SUB_TEXT), parts);
            collect(extras.get(Notification.EXTRA_TEXT_LINES), parts);
            String title = titleObj == null ? "" : titleObj.toString();
            String texto = joinUnique(parts);
            if (texto.length() == 0) return;

            JSONObject ev = parsePix(pkg, title, texto, sbn.getPostTime());
            if (ev == null) return;
            long post = ev.optLong("postado_em", sbn.getPostTime());
            String key = sbn.getKey() + "|" + post + "|" + Integer.toHexString(texto.hashCode());
            Context ctx = getApplicationContext();
            if (ctx == null) ctx = this;
            if (isDuplicate(ctx, key)) return;
            String evStr = ev.toString();
            lastEventJson = evStr;

            long epochMs = System.currentTimeMillis();
            long cents = ev.optLong("valor_cents", 0L);
            String fn = "pix_" + epochMs + "_" + cents + ".json";
            writeEventFile(ctx, fn, evStr.getBytes("UTF-8"));
        } catch (Throwable t) {
            Log.w(TAG, "onNotificationPosted: " + t);
        }
    }

    public static String statusJson(Context ctx) {
        JSONObject out = new JSONObject();
        try {
            boolean enabled = false;
            try {
                if (ctx != null) {
                    String list = Settings.Secure.getString(
                            ctx.getContentResolver(), "enabled_notification_listeners");
                    if (list != null) {
                        enabled = list.contains("com.anon.flex");
                        try {
                            String me = ctx.getPackageName();
                            if (!enabled && me != null && me.length() > 0) enabled = list.contains(me);
                        } catch (Throwable ignored) {}
                    }
                }
            } catch (Throwable ignored) {}
            out.put("ok", true);
            out.put("enabled", enabled);
            String last = lastEventJson;
            if (last != null && last.length() > 0) {
                try {
                    out.put("last", new JSONObject(last));
                } catch (Throwable t) {
                    out.put("last", last);
                }
            } else {
                out.put("last", "");
            }
            out.put("dir", DIR_REL);
        } catch (Throwable t) {
            try { out.put("ok", false); out.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
        }
        return out.toString();
    }
}
