package com.quadview.tv;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URL;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Favorite YouTube channels without an API key:
 * channel details from the channel page, recent videos from YouTube's public RSS feed,
 * and live / upcoming status from the channel's /live page.
 */
final class YouTubeChannels {

    private static final String UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) "
                    + "Chrome/131.0.0.0 Safari/537.36";
    private static final Pattern CHANNEL_ID = Pattern.compile("(UC[A-Za-z0-9_-]{22})");
    private static final long LIVE_CACHE_MS = 3 * 60 * 1000;
    private static final Map<String, JSONObject> LIVE = new ConcurrentHashMap<>();
    private static final Map<String, Long> LIVE_AT = new ConcurrentHashMap<>();
    private static final ExecutorService POOL = Executors.newFixedThreadPool(4);

    private YouTubeChannels() {}

    static String get(String url) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setRequestProperty("User-Agent", UA);
        c.setRequestProperty("Accept-Language", "en-US,en;q=0.9");
        c.setRequestProperty("Cookie", "CONSENT=YES+1; SOCS=CAI");
        c.setConnectTimeout(8000);
        c.setReadTimeout(12000);
        int code = c.getResponseCode();
        if (code != 200) throw new IOException("YouTube HTTP " + code);
        return Store.readStream(c.getInputStream());
    }

    /** "@handle", a channel link, or a UC… id → {id, name, handle, avatar}. */
    static JSONObject resolve(String input) throws Exception {
        String s = input.trim();
        String url;
        Matcher idm = CHANNEL_ID.matcher(s);
        if (s.matches("(?i).*youtube\\.com/.*") || s.matches("(?i).*youtu\\.be/.*")) {
            url = s.matches("(?i)^https?://.*") ? s : "https://" + s;
        } else if (idm.find() && s.length() <= 26) {
            url = "https://www.youtube.com/channel/" + idm.group(1);
        } else {
            String handle = s.startsWith("@") ? s : "@" + s.replace(" ", "");
            url = "https://www.youtube.com/" + handle;
        }
        String html = get(url);
        String id = first(html, "\"externalId\":\"(UC[A-Za-z0-9_-]{22})\"",
                "itemprop=\"identifier\" content=\"(UC[A-Za-z0-9_-]{22})\"",
                "\"channelId\":\"(UC[A-Za-z0-9_-]{22})\"");
        if (id == null) throw new Exception("Couldn't find that channel");
        JSONObject ch = new JSONObject();
        ch.put("id", id);
        ch.put("name", unescapeHtml(nz(first(html, "<meta property=\"og:title\" content=\"([^\"]*)\""))));
        ch.put("avatar", nz(first(html, "<meta property=\"og:image\" content=\"([^\"]*)\"")));
        ch.put("handle", nz(first(html, "\"canonicalBaseUrl\":\"/(@[^\"]+)\"", "\"vanityChannelUrl\":\"https?://www\\.youtube\\.com/(@[^\"]+)\"")));
        if (ch.optString("name").isEmpty()) ch.put("name", ch.optString("handle", id));
        return ch;
    }

    /** Up to 15 most recent uploads from the channel's RSS feed. */
    static JSONArray recent(String channelId) throws Exception {
        String xml = get("https://www.youtube.com/feeds/videos.xml?channel_id=" + channelId);
        JSONArray out = new JSONArray();
        SimpleDateFormat iso = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US);
        String[] entries = xml.split("<entry>");
        for (int i = 1; i < entries.length; i++) {
            String e = entries[i];
            String vid = first(e, "<yt:videoId>([^<]+)</yt:videoId>");
            if (vid == null) continue;
            JSONObject v = new JSONObject();
            v.put("id", vid);
            v.put("url", "https://www.youtube.com/watch?v=" + vid);
            v.put("title", unescapeHtml(nz(first(e, "<title>([^<]*)</title>"))));
            v.put("thumb", "https://i.ytimg.com/vi/" + vid + "/mqdefault.jpg");
            String pub = first(e, "<published>([^<]+)</published>");
            try {
                if (pub != null) v.put("time", iso.parse(pub).getTime());
            } catch (Exception ignored) {
            }
            String views = first(e, "<media:statistics views=\"(\\d+)\"");
            if (views != null) v.put("views", Long.parseLong(views));
            out.put(v);
        }
        return out;
    }

    /** {live, upcoming, videoId, title, url, thumb, start} from the channel's /live page (cached 3 min). */
    static JSONObject live(String channelId, boolean force) {
        Long at = LIVE_AT.get(channelId);
        if (!force && at != null && System.currentTimeMillis() - at < LIVE_CACHE_MS) return LIVE.get(channelId);
        JSONObject r = new JSONObject();
        try {
            r.put("live", false);
            r.put("upcoming", false);
            String html = get("https://www.youtube.com/channel/" + channelId + "/live");
            int vd = html.indexOf("\"videoDetails\":{");
            if (vd >= 0) {
                String seg = html.substring(vd, Math.min(html.length(), vd + 6000));
                String vid = first(seg, "\"videoId\":\"([A-Za-z0-9_-]{11})\"");
                boolean isLive = seg.contains("\"isLive\":true") || html.contains("\"isLiveNow\":true");
                boolean upcoming = seg.contains("\"isUpcoming\":true");
                if (vid != null && (isLive || upcoming)) {
                    r.put("live", isLive && !upcoming);
                    r.put("upcoming", upcoming);
                    r.put("videoId", vid);
                    r.put("url", "https://www.youtube.com/watch?v=" + vid);
                    r.put("thumb", "https://i.ytimg.com/vi/" + vid + "/mqdefault.jpg");
                    String t = first(seg, "\"title\":\"((?:[^\"\\\\]|\\\\.)*)\"");
                    if (t != null) {
                        try {
                            r.put("title", new JSONObject("{\"t\":\"" + t + "\"}").getString("t"));
                        } catch (Exception e) {
                            r.put("title", t);
                        }
                    }
                    String start = first(html, "\"scheduledStartTime\":\"(\\d+)\"");
                    if (start != null) r.put("start", Long.parseLong(start) * 1000L);
                }
            }
        } catch (Exception ignored) {
            // network trouble: report not live rather than failing the whole list
        }
        LIVE.put(channelId, r);
        LIVE_AT.put(channelId, System.currentTimeMillis());
        return r;
    }

    /** Favorites with live status; live ones first, then upcoming, then the rest in your order. */
    static JSONArray favoritesWithStatus(Context c, boolean force) {
        JSONArray favs = Store.favorites(c);
        List<Future<JSONObject>> jobs = new ArrayList<>();
        for (int i = 0; i < favs.length(); i++) {
            final JSONObject f = favs.optJSONObject(i);
            if (f == null) continue;
            jobs.add(POOL.submit(() -> {
                JSONObject copy = new JSONObject(f.toString());
                copy.put("status", live(f.optString("id"), force));
                return copy;
            }));
        }
        List<JSONObject> live = new ArrayList<>(), upcoming = new ArrayList<>(), rest = new ArrayList<>();
        for (Future<JSONObject> j : jobs) {
            try {
                JSONObject f = j.get(20, TimeUnit.SECONDS);
                JSONObject st = f.optJSONObject("status");
                if (st != null && st.optBoolean("live")) live.add(f);
                else if (st != null && st.optBoolean("upcoming")) upcoming.add(f);
                else rest.add(f);
            } catch (Exception ignored) {
            }
        }
        JSONArray out = new JSONArray();
        for (JSONObject f : live) out.put(f);
        for (JSONObject f : upcoming) out.put(f);
        for (JSONObject f : rest) out.put(f);
        return out;
    }

    /** Channel page for drilling in: details, live status, recent uploads. */
    static JSONObject channel(Context c, String id, boolean force) throws Exception {
        JSONObject out = new JSONObject();
        JSONObject fav = Store.favorite(c, id);
        out.put("favorite", fav != null);
        if (fav != null) out.put("channel", fav);
        else out.put("channel", resolve(id));
        out.put("status", live(id, force));
        out.put("videos", recent(id));
        return out;
    }

    // ---------- helpers ----------

    private static String first(String text, String... patterns) {
        for (String p : patterns) {
            Matcher m = Pattern.compile(p).matcher(text);
            if (m.find()) return m.group(1);
        }
        return null;
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }

    static String unescapeHtml(String s) {
        return s.replace("&amp;", "&").replace("&quot;", "\"").replace("&#39;", "'")
                .replace("&lt;", "<").replace("&gt;", ">").replace("&#x27;", "'");
    }
}
