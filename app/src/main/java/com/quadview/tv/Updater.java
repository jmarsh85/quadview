package com.quadview.tv;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.os.Build;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * Checks GitHub for a newer QuadView build and installs it.
 * Android always asks for one confirm press on the TV before installing.
 */
final class Updater {

    static final String LATEST = "https://api.github.com/repos/jmarsh85/quadview/releases/latest";

    /** Last status message, shown on the TV and the phone remote. */
    static volatile String status = "";
    private static volatile boolean busy = false;

    private Updater() {}

    @SuppressWarnings("deprecation")
    static int currentBuild(Context c) {
        try {
            return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionCode;
        } catch (Exception e) {
            return 0;
        }
    }

    /** {build, url} of the newest release. Call off the main thread. */
    static JSONObject latest() throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(LATEST).openConnection();
        c.setRequestProperty("Accept", "application/vnd.github+json");
        c.setConnectTimeout(8000);
        c.setReadTimeout(8000);
        c.setUseCaches(false);
        int code = c.getResponseCode();
        if (code != 200) throw new IOException("GitHub HTTP " + code);
        JSONObject j = new JSONObject(Store.readStream(c.getInputStream()));
        String digits = j.optString("tag_name", "").replaceAll("\\D", "");
        int build = digits.isEmpty() ? 0 : Integer.parseInt(digits);
        String url = null;
        JSONArray assets = j.optJSONArray("assets");
        for (int i = 0; assets != null && i < assets.length(); i++) {
            JSONObject a = assets.getJSONObject(i);
            if (a.optString("name").endsWith(".apk")) url = a.optString("browser_download_url");
        }
        if (url == null) throw new IOException("No APK in the latest release");
        JSONObject r = new JSONObject();
        r.put("build", build);
        r.put("url", url);
        return r;
    }

    /** Checks, downloads and hands the APK to Android's installer, on a background thread. */
    static void updateInBackground(Context ctx) {
        final Context app = ctx.getApplicationContext();
        if (busy) return;
        busy = true;
        new Thread(() -> {
            try {
                status = "Checking GitHub…";
                JSONObject l = latest();
                int current = currentBuild(app);
                if (l.getInt("build") <= current) {
                    status = "Already up to date (build " + current + ")";
                    return;
                }
                status = "Downloading build " + l.getInt("build") + "…";
                install(app, l.getString("url"));
                status = "Confirm the install on the TV";
            } catch (Exception e) {
                status = "Update failed: " + e.getMessage();
            } finally {
                busy = false;
            }
        }).start();
    }

    private static void install(Context app, String apkUrl) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(apkUrl).openConnection();
        c.setInstanceFollowRedirects(true);
        c.setConnectTimeout(10000);
        c.setReadTimeout(30000);
        int code = c.getResponseCode();
        if (code != 200) throw new IOException("Download HTTP " + code);
        long len = c.getContentLengthLong();

        PackageInstaller pi = app.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams params =
                new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        int id = pi.createSession(params);
        try (PackageInstaller.Session session = pi.openSession(id)) {
            try (InputStream in = new BufferedInputStream(c.getInputStream());
                 OutputStream out = session.openWrite("QuadView.apk", 0, len > 0 ? len : -1)) {
                byte[] buf = new byte[65536];
                int r;
                while ((r = in.read(buf)) != -1) out.write(buf, 0, r);
                session.fsync(out);
            }
            int flags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= 31) flags |= PendingIntent.FLAG_MUTABLE;
            Intent cb = new Intent(app, UpdateReceiver.class);
            PendingIntent p = PendingIntent.getBroadcast(app, id, cb, flags);
            session.commit(p.getIntentSender());
        }
    }
}
