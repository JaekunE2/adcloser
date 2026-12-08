package com.ccd.adcloser;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * Checks the PUBLIC GitHub Releases API for a newer version and reports it to the UI, which offers to open the
 * release page in the browser (the user installs the APK themselves). Privacy: the repo is public, so the call
 * carries NO token and NO personal data — only a generic User-Agent. The only thing GitHub learns is the device
 * IP, same as opening the page in a browser. No download or silent install happens here.
 */
final class UpdateChecker {

    private static final String LATEST_API =
            "https://api.github.com/repos/JaekunE2/adcloser/releases/latest";
    private static final String RELEASES_PAGE =
            "https://github.com/JaekunE2/adcloser/releases/latest";
    private static final long CHECK_EVERY_MS = 6L * 60L * 60L * 1000L;   // at most once every 6 hours

    interface Cb { void onUpdate(String newVersion, String url); }

    private UpdateChecker() { }

    /**
     * @param currentVersion the installed versionName (e.g. "4.6")
     * @param force          ignore the throttle (e.g. a manual "check now")
     * @param cb             called on the MAIN thread only when a newer, non-draft/non-prerelease version exists
     */
    static void check(Context ctx, final String currentVersion, boolean force, final Cb cb) {
        final SharedPreferences p = ctx.getSharedPreferences(Prefs.NAME, Context.MODE_PRIVATE);
        long last = p.getLong(Prefs.UPDATE_CHECK_AT, 0L);
        long now = System.currentTimeMillis();

        if (!force && now - last < CHECK_EVERY_MS) {
            // Within the throttle window: surface a cached result without hitting the network.
            String cached = p.getString(Prefs.UPDATE_VER, "");
            String url = p.getString(Prefs.UPDATE_URL, RELEASES_PAGE);
            if (!cached.isEmpty() && isNewer(cached, currentVersion)) cb.onUpdate(cached, url);
            return;
        }

        new Thread(() -> {
            HttpURLConnection c = null;
            try {
                c = (HttpURLConnection) new URL(LATEST_API).openConnection();
                c.setConnectTimeout(8000);
                c.setReadTimeout(8000);
                c.setRequestProperty("Accept", "application/vnd.github+json");
                c.setRequestProperty("User-Agent", "adcloser-app");   // generic; no user identity
                int code = c.getResponseCode();
                if (code != 200) return;
                String body = readStream(c.getInputStream(), 1 << 16);
                JSONObject o = new JSONObject(body);
                if (o.optBoolean("draft", false) || o.optBoolean("prerelease", false)) return;
                String tag = o.optString("tag_name", "").trim();
                String latest = (tag.startsWith("v") || tag.startsWith("V")) ? tag.substring(1) : tag;
                String url = o.optString("html_url", "");
                if (url.isEmpty()) url = RELEASES_PAGE;
                if (latest.isEmpty()) return;

                p.edit()
                        .putLong(Prefs.UPDATE_CHECK_AT, System.currentTimeMillis())
                        .putString(Prefs.UPDATE_VER, latest)
                        .putString(Prefs.UPDATE_URL, url)
                        .apply();

                if (isNewer(latest, currentVersion)) {
                    final String fv = latest, fu = url;
                    new Handler(Looper.getMainLooper()).post(() -> cb.onUpdate(fv, fu));
                }
            } catch (Exception ignored) {
                // offline / rate-limited / parse error → stay silent, try again next window
            } finally {
                if (c != null) c.disconnect();
            }
        }).start();
    }

    /** true when dotted version a is strictly newer than b (e.g. "4.6" > "4.5", "4.10" > "4.9"). */
    static boolean isNewer(String a, String b) {
        String[] pa = a.split("\\."), pb = b.split("\\.");
        int n = Math.max(pa.length, pb.length);
        for (int i = 0; i < n; i++) {
            int x = i < pa.length ? parse(pa[i]) : 0;
            int y = i < pb.length ? parse(pb[i]) : 0;
            if (x != y) return x > y;
        }
        return false;
    }

    private static int parse(String s) {
        int v = 0;
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch < '0' || ch > '9') break;
            v = v * 10 + (ch - '0');
        }
        return v;
    }

    private static String readStream(InputStream is, int cap) throws Exception {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n, total = 0;
        while ((n = is.read(buf)) != -1) { total += n; if (total > cap) break; bo.write(buf, 0, n); }
        is.close();
        return bo.toString("UTF-8");
    }
}
