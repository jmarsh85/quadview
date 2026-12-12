package com.quadview.tv;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.nio.charset.StandardCharsets;
import java.util.Collections;

/** Preset storage shared by the TV screens and the phone remote. */
final class Store {

    private Store() {}

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("qv", Context.MODE_PRIVATE);
    }

    /** presets.json from GitHub (last good copy), or the built-in copy. */
    static JSONObject onlineConfig(Context c) {
        String s = prefs(c).getString("presets", null);
        if (s == null) s = readAsset(c, "presets.json");
        try {
            return new JSONObject(s);
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    /** Presets saved on this TV from the phone remote. */
    static JSONArray localPresets(Context c) {
        try {
            return new JSONArray(prefs(c).getString("local_presets", "[]"));
        } catch (Exception e) {
            return new JSONArray();
        }
    }

    static synchronized void saveLocal(Context c, JSONObject p) throws JSONException {
        String name = p.optString("name", "").trim();
        if (name.isEmpty()) throw new JSONException("A name is required");
        p.put("name", name);
        JSONArray arr = localPresets(c), out = new JSONArray();
        boolean replaced = false;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.getJSONObject(i);
            if (o.optString("name").equals(name)) {
                out.put(p);
                replaced = true;
            } else {
                out.put(o);
            }
        }
        if (!replaced) out.put(p);
        prefs(c).edit().putString("local_presets", out.toString()).apply();
    }

    static synchronized void deleteLocal(Context c, String name) throws JSONException {
        JSONArray arr = localPresets(c), out = new JSONArray();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.getJSONObject(i);
            if (!o.optString("name").equals(name)) out.put(o);
        }
        prefs(c).edit().putString("local_presets", out.toString()).apply();
    }

    /** Builds the intent that opens a preset's grid, or null if it has no links. */
    static Intent intentFor(Context c, JSONObject cfg, JSONObject p) {
        JSONArray panes = p.optJSONArray("panes");
        if (panes == null) return null;
        java.util.List<String> urls = new java.util.ArrayList<>();
        for (int i = 0; i < panes.length() && urls.size() < 4; i++) {
            String u = panes.optString(i, "").trim();
            if (!u.isEmpty()) urls.add(u);
        }
        if (urls.isEmpty()) return null;

        Intent i = new Intent(c, QuadActivity.class);
        i.putExtra("urls", urls.toArray(new String[0]));
        i.putExtra("audio", p.optInt("audio", 0));
        i.putExtra("videoOnly", p.optBoolean("videoOnly", cfg.optBoolean("videoOnly", false)));
        i.putExtra("desktop", p.optBoolean("desktopMode", cfg.optBoolean("desktopMode", false)));
        return i;
    }

    static String readAsset(Context c, String name) {
        try (InputStream in = c.getAssets().open(name)) {
            return readStream(in);
        } catch (IOException e) {
            return name.endsWith(".json") ? "{\"presets\":[]}" : "";
        }
    }

    static String readStream(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int r;
        while ((r = in.read(buf)) != -1) out.write(buf, 0, r);
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    /** The TV's address on the home network, e.g. 192.168.1.50. */
    static String localIp() {
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                    if (a instanceof Inet4Address && a.isSiteLocalAddress()) return a.getHostAddress();
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }
}
