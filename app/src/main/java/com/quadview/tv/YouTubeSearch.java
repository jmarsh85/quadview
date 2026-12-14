package com.quadview.tv;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.Iterator;

/**
 * Searches YouTube by reading its normal results page (no API key needed).
 * If YouTube changes its page this may return nothing; the rest of the app is unaffected.
 */
final class YouTubeSearch {

    private static final String UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) "
                    + "Chrome/131.0.0.0 Safari/537.36";

    private YouTubeSearch() {}

    static JSONArray search(String query, boolean liveOnly) throws Exception {
        String url = "https://www.youtube.com/results?hl=en&gl=US&search_query="
                + URLEncoder.encode(query, "UTF-8")
                + (liveOnly ? "&sp=EgJAAQ%253D%253D" : "");
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setRequestProperty("User-Agent", UA);
        c.setRequestProperty("Accept-Language", "en-US,en;q=0.9");
        c.setRequestProperty("Cookie", "CONSENT=YES+1; SOCS=CAI");
        c.setConnectTimeout(8000);
        c.setReadTimeout(10000);
        int code = c.getResponseCode();
        if (code != 200) throw new IOException("YouTube HTTP " + code);
        String html = Store.readStream(c.getInputStream());

        JSONObject data = extract(html);
        JSONArray out = new JSONArray();
        if (data != null) walk(data, out, 24);
        return out;
    }

    private static JSONObject extract(String html) {
        String[] markers = {"var ytInitialData = ", "window[\"ytInitialData\"] = ", "ytInitialData = "};
        for (String m : markers) {
            int start = html.indexOf(m);
            if (start < 0) continue;
            start += m.length();
            int end = html.indexOf(";</script>", start);
            if (end < 0) continue;
            try {
                return new JSONObject(html.substring(start, end));
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    private static void walk(Object node, JSONArray out, int max) {
        if (out.length() >= max || node == null) return;
        if (node instanceof JSONObject) {
            JSONObject o = (JSONObject) node;
            JSONObject vr = o.optJSONObject("videoRenderer");
            if (vr != null) add(vr, out);
            JSONObject cr = o.optJSONObject("channelRenderer");
            if (cr != null) addChannel(cr, out);
            Iterator<String> keys = o.keys();
            while (keys.hasNext()) {
                String k = keys.next();
                if (!k.equals("videoRenderer") && !k.equals("channelRenderer")) walk(o.opt(k), out, max);
            }
        } else if (node instanceof JSONArray) {
            JSONArray a = (JSONArray) node;
            for (int i = 0; i < a.length() && out.length() < max; i++) walk(a.opt(i), out, max);
        }
    }

    private static void add(JSONObject vr, JSONArray out) {
        String id = vr.optString("videoId", "");
        if (id.length() != 11) return;
        try {
            String raw = vr.toString();
            JSONObject r = new JSONObject();
            r.put("id", id);
            r.put("url", "https://www.youtube.com/watch?v=" + id);
            r.put("title", text(vr.optJSONObject("title")));
            r.put("channel", text(vr.optJSONObject("ownerText")));
            r.put("length", text(vr.optJSONObject("lengthText")));
            r.put("views", text(vr.optJSONObject("shortViewCountText")));
            r.put("live", raw.contains("BADGE_STYLE_TYPE_LIVE_NOW") || raw.contains("\"style\":\"LIVE\""));
            r.put("thumb", "https://i.ytimg.com/vi/" + id + "/mqdefault.jpg");
            out.put(r);
        } catch (Exception ignored) {
        }
    }

    /** A channel in the results, so it can be opened and added to favorites. */
    private static void addChannel(JSONObject cr, JSONArray out) {
        String id = cr.optString("channelId", "");
        if (!id.startsWith("UC")) return;
        try {
            JSONObject r = new JSONObject();
            r.put("type", "channel");
            r.put("id", id);
            r.put("title", text(cr.optJSONObject("title")));
            String handle = text(cr.optJSONObject("subscriberCountText"));
            String subs = text(cr.optJSONObject("videoCountText"));
            if (!handle.startsWith("@")) { String t = handle; handle = subs; subs = t; }
            r.put("handle", handle.startsWith("@") ? handle : "");
            r.put("subs", subs);
            JSONObject th = cr.optJSONObject("thumbnail");
            JSONArray ts = th == null ? null : th.optJSONArray("thumbnails");
            if (ts != null && ts.length() > 0) {
                String u = ts.getJSONObject(ts.length() - 1).optString("url");
                r.put("thumb", u.startsWith("//") ? "https:" + u : u);
            }
            out.put(r);
        } catch (Exception ignored) {
        }
    }

    private static String text(JSONObject t) {
        if (t == null) return "";
        if (t.has("simpleText")) return t.optString("simpleText");
        JSONArray runs = t.optJSONArray("runs");
        if (runs == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < runs.length(); i++) {
            JSONObject r = runs.optJSONObject(i);
            if (r != null) sb.append(r.optString("text"));
        }
        return sb.toString();
    }
}
