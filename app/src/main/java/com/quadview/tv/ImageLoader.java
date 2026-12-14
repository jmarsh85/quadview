package com.quadview.tv;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.LruCache;
import android.widget.ImageView;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Small thumbnail loader with a memory cache (no libraries). */
final class ImageLoader {

    private static final LruCache<String, Bitmap> CACHE = new LruCache<>(80);
    private static final ExecutorService POOL = Executors.newFixedThreadPool(3);
    private static final Pattern YT = Pattern.compile(
            "(?:embed/|[?&]v=|youtu\\.be/|/live/|/shorts/)([A-Za-z0-9_-]{11})");

    private ImageLoader() {}

    /** YouTube thumbnail for a link, or null if it isn't a YouTube video. */
    static String youTubeThumb(String url) {
        if (url == null) return null;
        Matcher m = YT.matcher(url);
        return m.find() ? "https://i.ytimg.com/vi/" + m.group(1) + "/mqdefault.jpg" : null;
    }

    static void load(final String url, final ImageView into) {
        if (url == null || !url.startsWith("http")) return;
        into.setTag(R.id.qv_image_url, url);
        Bitmap cached = CACHE.get(url);
        if (cached != null) {
            into.setImageBitmap(cached);
            return;
        }
        POOL.execute(() -> {
            try {
                HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
                c.setConnectTimeout(6000);
                c.setReadTimeout(8000);
                Bitmap b;
                try (InputStream in = c.getInputStream()) {
                    BitmapFactory.Options o = new BitmapFactory.Options();
                    o.inPreferredConfig = Bitmap.Config.RGB_565;
                    b = BitmapFactory.decodeStream(in, null, o);
                }
                if (b == null) return;
                if (b.getWidth() > 480) {
                    b = Bitmap.createScaledBitmap(b, 480, Math.max(1, b.getHeight() * 480 / b.getWidth()), true);
                }
                CACHE.put(url, b);
                final Bitmap fb = b;
                into.post(() -> {
                    if (url.equals(into.getTag(R.id.qv_image_url))) into.setImageBitmap(fb);
                });
            } catch (Exception ignored) {
            }
        });
    }
}
