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
import java.util.Locale;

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

    // ---------- automatic history ----------

    private static final int MAX_HISTORY = 150;
    private static final int MAX_LAYOUTS = 20;

    static JSONArray history(Context c) {
        try {
            return new JSONArray(prefs(c).getString("history", "[]"));
        } catch (Exception e) {
            return new JSONArray();
        }
    }

    static JSONArray layouts(Context c) {
        try {
            return new JSONArray(prefs(c).getString("layouts", "[]"));
        } catch (Exception e) {
            return new JSONArray();
        }
    }

    /** Remembers a page a pane played (most recent first, no duplicates). */
    static synchronized void recordVisit(Context c, String url, String title) {
        if (url == null || !url.startsWith("http")) return;
        String lower = url.toLowerCase(java.util.Locale.US);
        if (lower.contains("login") || lower.contains("signin") || lower.contains("sign-in")
                || lower.contains("/auth") || lower.contains("accounts.google")) return;
        try {
            JSONArray old = history(c), out = new JSONArray();
            JSONObject entry = new JSONObject();
            int count = 1;
            String keepTitle = title;
            for (int i = 0; i < old.length(); i++) {
                JSONObject o = old.getJSONObject(i);
                if (o.optString("url").equals(url)) {
                    count = o.optInt("count", 1) + 1;
                    if (keepTitle == null || keepTitle.isEmpty() || keepTitle.startsWith("http")) {
                        keepTitle = o.optString("title");
                    }
                }
            }
            entry.put("url", url);
            entry.put("title", keepTitle == null ? "" : keepTitle);
            entry.put("time", System.currentTimeMillis());
            entry.put("count", count);
            out.put(entry);
            for (int i = 0; i < old.length() && out.length() < MAX_HISTORY; i++) {
                JSONObject o = old.getJSONObject(i);
                if (!o.optString("url").equals(url)) out.put(o);
            }
            prefs(c).edit().putString("history", out.toString()).apply();
        } catch (JSONException ignored) {
        }
    }

    /** Remembers a grid that was launched, for "Recent layouts". */
    static synchronized void recordLayout(Context c, String[] urls) {
        try {
            JSONArray panes = new JSONArray();
            for (String u : urls) panes.put(u);
            String key = panes.toString();
            JSONArray old = layouts(c), out = new JSONArray();
            JSONObject entry = new JSONObject();
            entry.put("panes", panes);
            entry.put("time", System.currentTimeMillis());
            out.put(entry);
            for (int i = 0; i < old.length() && out.length() < MAX_LAYOUTS; i++) {
                JSONObject o = old.getJSONObject(i);
                JSONArray p = o.optJSONArray("panes");
                if (p != null && !p.toString().equals(key)) out.put(o);
            }
            prefs(c).edit().putString("layouts", out.toString()).apply();
        } catch (JSONException ignored) {
        }
    }

    // ---------- searches and sources ----------

    private static final int MAX_SEARCHES = 30;

    static void clearSearches(Context c) {
        prefs(c).edit().putString("searches", "[]").apply();
    }

    static JSONArray searches(Context c) {
        try {
            return new JSONArray(prefs(c).getString("searches", "[]"));
        } catch (Exception e) {
            return new JSONArray();
        }
    }

    /** Remembers a search typed on the TV or the phone (most recent first). */
    static synchronized void recordSearch(Context c, String q) {
        if (q == null || q.trim().isEmpty()) return;
        q = q.trim();
        JSONArray old = searches(c), out = new JSONArray();
        out.put(q);
        for (int i = 0; i < old.length() && out.length() < MAX_SEARCHES; i++) {
            String s = old.optString(i, "");
            if (!s.equalsIgnoreCase(q)) out.put(s);
        }
        prefs(c).edit().putString("searches", out.toString()).apply();
    }

    /** Sites you've played from, built from history: host, plays, last time, last link. */
    static JSONArray sources(Context c) {
        JSONArray hist = history(c);
        java.util.LinkedHashMap<String, JSONObject> map = new java.util.LinkedHashMap<>();
        for (int i = 0; i < hist.length(); i++) {
            JSONObject h = hist.optJSONObject(i);
            if (h == null) continue;
            String url = h.optString("url");
            String host = host(url);
            if (host.isEmpty()) continue;
            try {
                JSONObject s = map.get(host);
                if (s == null) {
                    s = new JSONObject();
                    s.put("host", host);
                    s.put("plays", 0);
                    s.put("time", h.optLong("time"));
                    s.put("url", url);
                    s.put("title", h.optString("title"));
                    map.put(host, s);
                }
                s.put("plays", s.optInt("plays") + h.optInt("count", 1));
            } catch (JSONException ignored) {
            }
        }
        JSONArray out = new JSONArray();
        for (JSONObject s : map.values()) out.put(s);
        return out;
    }

    static String host(String url) {
        if (url == null) return "";
        try {
            String h = android.net.Uri.parse(url).getHost();
            return h == null ? "" : h.replaceFirst("^www\\.", "").replaceFirst("^m\\.", "");
        } catch (Exception e) {
            return "";
        }
    }

    // ---------- favorite YouTube channels ----------

    static JSONArray favorites(Context c) {
        try {
            return new JSONArray(prefs(c).getString("favorites", "[]"));
        } catch (Exception e) {
            return new JSONArray();
        }
    }

    static JSONObject favorite(Context c, String id) {
        JSONArray f = favorites(c);
        for (int i = 0; i < f.length(); i++) {
            JSONObject o = f.optJSONObject(i);
            if (o != null && o.optString("id").equals(id)) return o;
        }
        return null;
    }

    /** Adds (or refreshes) a channel: {id, name, handle, avatar}. */
    static synchronized void addFavorite(Context c, JSONObject ch) throws JSONException {
        String id = ch.optString("id");
        if (id.isEmpty()) throw new JSONException("No channel id");
        JSONArray old = favorites(c), out = new JSONArray();
        boolean replaced = false;
        for (int i = 0; i < old.length(); i++) {
            JSONObject o = old.getJSONObject(i);
            if (o.optString("id").equals(id)) {
                out.put(ch);
                replaced = true;
            } else {
                out.put(o);
            }
        }
        if (!replaced) out.put(ch);
        prefs(c).edit().putString("favorites", out.toString()).apply();
    }

    static synchronized void removeFavorite(Context c, String id) throws JSONException {
        JSONArray old = favorites(c), out = new JSONArray();
        for (int i = 0; i < old.length(); i++) {
            JSONObject o = old.getJSONObject(i);
            if (!o.optString("id").equals(id)) out.put(o);
        }
        prefs(c).edit().putString("favorites", out.toString()).apply();
    }

    // ---------- this TV's permanent name for the phone remote ----------

    /** e.g. "quadview-shield" -> http://quadview-shield.local:8765 (never changes, unlike the IP). */
    static String tvName(Context c) {
        String n = prefs(c).getString("tvName", null);
        if (n != null && !n.isEmpty()) return n;
        String maker = android.os.Build.MANUFACTURER == null ? "" : android.os.Build.MANUFACTURER;
        String model = android.os.Build.MODEL == null ? "" : android.os.Build.MODEL;
        if (maker.equalsIgnoreCase("Amazon")) return "quadview-firetv";
        if (model.toUpperCase(Locale.US).contains("SHIELD")) return "quadview-shield";
        return "quadview-tv";
    }

    /** Saves a new name (letters, digits, dashes) and returns the cleaned value. */
    static String setTvName(Context c, String raw) {
        String n = raw == null ? "" : raw.trim().toLowerCase(Locale.US)
                .replaceAll("\\.local$", "").replaceAll("[^a-z0-9-]+", "-").replaceAll("(^-+|-+$)", "");
        if (n.isEmpty()) return tvName(c);
        if (!n.startsWith("quadview")) n = "quadview-" + n;
        if (n.length() > 40) n = n.substring(0, 40);
        prefs(c).edit().putString("tvName", n).apply();
        return n;
    }

    // ---------- quick links ----------

    private static final String DEFAULT_QUICK_LINKS = "["
            + "{\"name\":\"BowlTV\",\"url\":\"https://www.bowltv.com/\",\"desktop\":true},"
            + "{\"name\":\"Bowling TV\",\"url\":\"https://www.watchbowling.tv/\",\"sub\":["
            + "{\"name\":\"Watch Live\",\"url\":\"https://www.watchbowling.tv/live\"}]}]";

    /** Sites to jump to directly ("quickLinks" in presets.json, or the built-in pair). */
    static JSONArray quickLinks(Context c) {
        JSONArray q = onlineConfig(c).optJSONArray("quickLinks");
        if (q != null && q.length() > 0) return q;
        try {
            return new JSONArray(DEFAULT_QUICK_LINKS);
        } catch (JSONException e) {
            return new JSONArray();
        }
    }

    /** The quick link for a site, or null. */
    static JSONObject quickLinkFor(Context c, String host) {
        JSONArray q = quickLinks(c);
        for (int i = 0; i < q.length(); i++) {
            JSONObject o = q.optJSONObject(i);
            if (o != null && host(o.optString("url")).equals(host)) return o;
        }
        return null;
    }

    static synchronized void clearHistory(Context c) {
        prefs(c).edit().putString("history", "[]").putString("layouts", "[]").putString("searches", "[]").apply();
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
