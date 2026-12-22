package com.quadview.tv;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.text.TextUtils;
import android.util.LruCache;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** TV home screen: rows of cards (recent layouts, saved layouts, recently played, tools). */
public class PickerActivity extends Activity {

    static volatile PickerActivity current;

    private static final int BG = 0xFF0B0D10;
    private static final int SURFACE = 0xFF171B21;
    private static final int TEXT = 0xFFEEF1F5;
    private static final int MUTED = 0xFF8B93A0;
    private static final int CAPTION = 0xFFC9CED6;
    private static final int ACCENT = 0xFF4C9DFF;

    private static final Pattern YT = Pattern.compile(
            "(?:embed/|[?&]v=|youtu\\.be/|/live/|/shorts/)([A-Za-z0-9_-]{11})");

    private static final LruCache<String, Bitmap> IMAGES = new LruCache<>(60);
    private static final ExecutorService LOADER = Executors.newFixedThreadPool(3);

    private LinearLayout rowsBox;
    private TextView status;
    private TextView remoteChip;
    private String source = "built-in";
    private int latestBuild = 0;
    private JSONArray liveFavs = new JSONArray();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        current = this;

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(BG);
        scroll.setFillViewport(true);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(56), dp(32), 0, dp(40));

        // Header: logo + name, phone remote address on the right
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(0, 0, dp(56), 0);
        header.addView(logo(), new LinearLayout.LayoutParams(dp(26), dp(26)));
        TextView title = text("QuadView", 28, TEXT, true);
        title.setPadding(dp(14), 0, 0, 0);
        header.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        remoteChip = text("", 14, MUTED, false);
        remoteChip.setPadding(dp(16), dp(8), dp(16), dp(8));
        remoteChip.setBackground(rounded(SURFACE, dp(18)));
        header.addView(remoteChip);

        status = text("", 13, MUTED, false);
        status.setPadding(0, dp(6), dp(56), 0);

        rowsBox = new LinearLayout(this);
        rowsBox.setOrientation(LinearLayout.VERTICAL);

        root.addView(header);
        root.addView(status);
        root.addView(rowsBox);
        scroll.addView(root);
        setContentView(scroll);

        if (Store.prefs(this).getString("presets", null) != null) source = "saved copy";
        rebuild();
        fetchRemote();
        checkForUpdate();
    }

    @Override
    protected void onResume() {
        super.onResume();
        QuadViewApp.visible++;
        String ip = Store.localIp();
        remoteChip.setText(ip == null ? "Phone remote: no network"
                : "Phone remote  \u00B7  " + Store.tvName(this) + ".local:" + RemoteServer.PORT + "   (" + ip + ")");
        rebuild(); // pick up history from the grid you just left
        checkLiveFavorites();
    }

    /** Looks up which favorite channels are live (cached for a few minutes) and shows them first. */
    private void checkLiveFavorites() {
        if (Store.favorites(this).length() == 0) return;
        new Thread(() -> {
            JSONArray all = YouTubeChannels.favoritesWithStatus(this, false);
            JSONArray live = new JSONArray();
            for (int i = 0; i < all.length(); i++) {
                JSONObject f = all.optJSONObject(i);
                JSONObject st = f == null ? null : f.optJSONObject("status");
                if (st != null && st.optBoolean("live")) live.put(f);
            }
            runOnUiThread(() -> {
                boolean changed = !live.toString().equals(liveFavs.toString());
                liveFavs = live;
                if (changed) rebuild();
            });
        }).start();
    }

    @Override
    public boolean dispatchKeyEvent(android.view.KeyEvent e) {
        QuadViewApp.noteKey(e); // remember remote vs keyboard for text boxes
        return super.dispatchKeyEvent(e);
    }

    @Override
    protected void onPause() {
        super.onPause();
        QuadViewApp.visible--;
    }

    @Override
    protected void onDestroy() {
        if (current == this) current = null;
        super.onDestroy();
    }

    // ---------- data ----------

    private void fetchRemote() {
        final String base = getString(R.string.presets_url);
        if (base == null || base.trim().isEmpty()) return;
        new Thread(() -> {
            try {
                String url = base + (base.contains("?") ? "&" : "?") + "t=" + System.currentTimeMillis();
                HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
                c.setConnectTimeout(8000);
                c.setReadTimeout(8000);
                c.setUseCaches(false);
                int code = c.getResponseCode();
                if (code != 200) throw new IOException("HTTP " + code);
                final String body = Store.readStream(c.getInputStream());
                new JSONObject(body); // validate before saving
                Store.prefs(this).edit().putString("presets", body).apply();
                runOnUiThread(() -> {
                    source = "online";
                    rebuild();
                });
            } catch (Exception e) {
                final String msg = e.getMessage();
                runOnUiThread(() -> status.setText("Presets: " + source + " (online update failed: " + msg + ")"));
            }
        }).start();
    }

    private void checkForUpdate() {
        new Thread(() -> {
            try {
                int b = Updater.latest().getInt("build");
                runOnUiThread(() -> {
                    latestBuild = b;
                    if (b > Updater.currentBuild(this)) rebuild();
                });
            } catch (Exception ignored) {
            }
        }).start();
    }

    /** Shows installer progress for up to a minute. */
    private void pollUpdateStatus(int tries) {
        if (tries > 60) return;
        status.postDelayed(() -> {
            String s = Updater.status;
            if (!s.isEmpty()) status.setText(s);
            if (!s.startsWith("Confirm") && !s.startsWith("Already") && !s.startsWith("Update failed")
                    && !s.startsWith("Updated") && !s.startsWith("Install didn't")) {
                pollUpdateStatus(tries + 1);
            }
        }, 1000);
    }

    // ---------- screen ----------

    /** Redraws all rows, keeping focus on the same card when possible. */
    void rebuild() {
        View f = getCurrentFocus();
        Object focusedKey = f == null ? null : f.getTag();

        final JSONObject cfg = Store.onlineConfig(this);
        rowsBox.removeAllViews();
        List<View> cards = new ArrayList<>();

        int cur = Updater.currentBuild(this);
        if (latestBuild > cur) {
            View u = toolCard("⬇", "Update available", "Build " + latestBuild + " · you have " + cur,
                    "tool:update", v -> {
                        Updater.updateInBackground(this);
                        pollUpdateStatus(0);
                    });
            addRow("New version", single(u), cards);
        }

        // Live now from favorite YouTube channels
        if (liveFavs.length() > 0) {
            LinearLayout liveRow = cardRow();
            for (int i = 0; i < liveFavs.length(); i++) {
                JSONObject lf = liveFavs.optJSONObject(i);
                JSONObject st = lf == null ? null : lf.optJSONObject("status");
                if (st == null) continue;
                JSONObject p = new JSONObject();
                try {
                    p.put("panes", new JSONArray().put(st.optString("url")));
                } catch (Exception ignored) {
                }
                liveRow.addView(layoutCard(cfg, p, st.optString("title", lf.optString("name")),
                        "\uD83D\uDD34 LIVE \u00B7 " + lf.optString("name"), "live:" + lf.optString("id")));
            }
            addRow("Live now from your favorites", liveRow, cards);
        }

        // Browse: search plus the sites you've played from (built from history)
        LinearLayout browseRow = cardRow();
        browseRow.addView(toolCard("\u2315", "Search & browse", "History, YouTube or a link", "tool:browse", v -> {
            Intent i = new Intent(this, BrowseActivity.class);
            i.putExtra("fromHome", true);
            startActivity(i);
        }));
        java.util.Set<String> quickHosts = new java.util.HashSet<>();
        JSONArray quick = Store.quickLinks(this);
        for (int i = 0; i < quick.length(); i++) {
            final JSONObject ql = quick.optJSONObject(i);
            if (ql == null) continue;
            final String url = ql.optString("url");
            quickHosts.add(Store.host(url));
            LinearLayout card = baseCard("quick:" + url);
            card.addView(previewFor(new JSONArray().put(url)), new LinearLayout.LayoutParams(dp(200), dp(113)));
            addCaption(card, ql.optString("name", host(url)), ql.optString("group", host(url)), 200);
            card.setOnClickListener(v -> {
                JSONArray sub = ql.optJSONArray("sub");
                if (sub != null && sub.length() > 0) {
                    // Sites with sections open their own page in Browse (home, sections, sign-in, history)
                    Intent it = new Intent(this, BrowseActivity.class);
                    it.putExtra("fromHome", true);
                    it.putExtra("source", Store.host(url));
                    startActivity(it);
                } else {
                    Intent it = new Intent(this, QuadActivity.class);
                    it.putExtra("urls", new String[]{url});
                    it.putExtra("desktop", ql.has("desktop") ? ql.optBoolean("desktop") : cfg.optBoolean("desktopMode", false));
                    it.putExtra("nav", true);
                    startActivity(it);
                }
            });
            browseRow.addView(card);
        }
        browseRow.addView(toolCard("\u2605", "Favorites", Store.favorites(this).length() + " YouTube channels", "tool:favs", v -> {
            Intent it = new Intent(this, BrowseActivity.class);
            it.putExtra("fromHome", true);
            it.putExtra("filter", "favs");
            startActivity(it);
        }));
        JSONArray sources = Store.sources(this);
        for (int i = 0; i < sources.length() && i < 10; i++) {
            final JSONObject src = sources.optJSONObject(i);
            if (src == null) continue;
            final String h = src.optString("host");
            if (quickHosts.contains(h)) continue;
            LinearLayout card = baseCard("source:" + h);
            card.addView(previewFor(new JSONArray().put(src.optString("url"))), new LinearLayout.LayoutParams(dp(200), dp(113)));
            int plays = src.optInt("plays");
            addCaption(card, h, plays + (plays == 1 ? " play" : " plays") + " \u00B7 " + ago(src.optLong("time")), 200);
            card.setOnClickListener(v -> {
                Intent it = new Intent(this, BrowseActivity.class);
                it.putExtra("fromHome", true);
                it.putExtra("source", h);
                startActivity(it);
            });
            browseRow.addView(card);
        }
        addRow("Browse", browseRow, cards);

        // Continue: recent layouts
        JSONArray lays = Store.layouts(this);
        LinearLayout recentRow = cardRow();
        for (int i = 0; i < lays.length() && i < 10; i++) {
            JSONObject l = lays.optJSONObject(i);
            if (l == null) continue;
            JSONArray panes = l.optJSONArray("panes");
            JSONObject p = new JSONObject();
            try {
                p.put("panes", panes);
            } catch (Exception ignored) {
            }
            recentRow.addView(layoutCard(cfg, p, hostsOf(panes), ago(l.optLong("time")), "recent:" + panes));
        }
        addRow("Continue", recentRow, cards);

        // Saved layouts: from phone first, then presets.json
        LinearLayout savedRow = cardRow();
        JSONArray local = Store.localPresets(this);
        for (int i = 0; i < local.length(); i++) {
            JSONObject p = local.optJSONObject(i);
            if (p != null) savedRow.addView(layoutCard(cfg, p, p.optString("name", "Saved"),
                    paneCount(p.optJSONArray("panes")) + " · saved from phone", "saved:" + p.optString("name")));
        }
        JSONArray online = cfg.optJSONArray("presets");
        int onlineCount = online == null ? 0 : online.length();
        for (int i = 0; i < onlineCount; i++) {
            JSONObject p = online.optJSONObject(i);
            if (p != null) savedRow.addView(layoutCard(cfg, p, p.optString("name", "Preset " + (i + 1)),
                    paneCount(p.optJSONArray("panes")) + " · presets.json", "preset:" + i));
        }
        addRow("Saved layouts", savedRow, cards);

        // Recently played single links
        JSONArray hist = Store.history(this);
        LinearLayout histRow = cardRow();
        for (int i = 0; i < hist.length() && i < 12; i++) {
            JSONObject h = hist.optJSONObject(i);
            if (h == null) continue;
            String url = h.optString("url");
            JSONObject p = new JSONObject();
            try {
                p.put("panes", new JSONArray().put(url));
            } catch (Exception ignored) {
            }
            String t = h.optString("title", "").replace(" - YouTube", "").trim();
            if (t.isEmpty() || t.startsWith("http")) t = host(url);
            histRow.addView(layoutCard(cfg, p, t, host(url) + " · " + ago(h.optLong("time")), "hist:" + url));
        }
        addRow("Recently played", histRow, cards);

        // Tools
        LinearLayout tools = cardRow();
        final String loginUrl = cfg.optString("loginUrl", "");
        if (!loginUrl.isEmpty()) {
            tools.addView(toolCard("→", "Sign in / browse", host(loginUrl), "tool:login", v -> {
                Intent i = new Intent(this, QuadActivity.class);
                i.putExtra("urls", new String[]{loginUrl});
                i.putExtra("login", true);
                i.putExtra("desktop", cfg.optBoolean("desktopMode", false));
                startActivity(i);
            }));
        }
        if (latestBuild <= cur) {
            tools.addView(toolCard("⬇", "Check for update", "Build " + cur, "tool:update", v -> {
                Updater.updateInBackground(this);
                pollUpdateStatus(0);
            }));
        }
        if (!QuadViewApp.canOpenFromBackground(this)) {
            tools.addView(toolCard("\u2197", "Let the phone open QuadView", "Allow \"Display over other apps\"", "tool:overlay", v -> {
                try {
                    startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            android.net.Uri.parse("package:" + getPackageName())));
                } catch (Exception e) {
                    status.setText("This TV has no setting for it. From a computer: adb shell appops set "
                            + getPackageName() + " SYSTEM_ALERT_WINDOW allow");
                }
            }));
        }
        tools.addView(toolCard("\u270E", "Remote name", Store.tvName(this) + ".local", "tool:name", v -> {
            final android.widget.EditText in = new android.widget.EditText(this);
            in.setSingleLine(true);
            in.setText(Store.tvName(this).replaceFirst("^quadview-", ""));
            in.setShowSoftInputOnFocus(!QuadViewApp.lastKeyboard);
            new android.app.AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setTitle("Name for this TV")
                    .setMessage("The phone remote opens at quadview-NAME.local:8765, which keeps working when the IP changes.")
                    .setView(in)
                    .setPositiveButton("Save", (d, w) -> {
                        Store.setTvName(this, in.getText().toString());
                        MdnsResponder.announce(this);
                        recreate();
                    })
                    .setNegativeButton("Cancel", null)
                    .show();
        }));
        tools.addView(toolCard("↻", "Reload presets", "From GitHub", "tool:reload", v -> {
            status.setText("Updating presets…");
            fetchRemote();
        }));
        addRow("Tools", tools, cards);

        status.setText("Presets: " + source + " · " + onlineCount + " online, " + local.length()
                + " saved from phone · build " + cur);

        // Focus: the same card as before, else the first card
        View target = null;
        for (View c : cards) {
            if (focusedKey != null && focusedKey.equals(c.getTag())) target = c;
        }
        if (target == null && !cards.isEmpty()) target = cards.get(0);
        if (target != null) target.requestFocus();
    }

    private void addRow(String title, LinearLayout row, List<View> cards) {
        if (row.getChildCount() == 0) return;
        TextView t = text(title, 16, MUTED, true);
        t.setPadding(0, dp(26), 0, dp(10));
        rowsBox.addView(t);
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        hs.setClipToPadding(false);
        hs.setClipChildren(false);
        hs.setPadding(0, dp(6), dp(56), dp(14));
        hs.addView(row);
        rowsBox.addView(hs);
        for (int i = 0; i < row.getChildCount(); i++) cards.add(row.getChildAt(i));
    }

    private LinearLayout cardRow() {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setClipChildren(false);
        r.setClipToPadding(false);
        r.setPadding(dp(4), dp(4), dp(4), dp(4));
        return r;
    }

    private LinearLayout single(View v) {
        LinearLayout r = cardRow();
        r.addView(v);
        return r;
    }

    // ---------- cards ----------

    private View layoutCard(JSONObject cfg, JSONObject preset, String title, String sub, String key) {
        LinearLayout card = baseCard(key);
        card.addView(previewFor(preset.optJSONArray("panes")), new LinearLayout.LayoutParams(dp(272), dp(153)));
        addCaption(card, title, sub, 272);
        card.setOnClickListener(v -> {
            Intent i = Store.intentFor(this, cfg, preset);
            if (i != null) startActivity(i);
        });
        return card;
    }

    private View toolCard(String symbol, String title, String sub, String key, View.OnClickListener click) {
        LinearLayout card = baseCard(key);
        FrameLayout preview = new FrameLayout(this);
        preview.setBackground(rounded(SURFACE, dp(14)));
        preview.setClipToOutline(true);
        TextView s = text(symbol, 40, ACCENT, false);
        s.setGravity(Gravity.CENTER);
        preview.addView(s, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        card.addView(preview, new LinearLayout.LayoutParams(dp(200), dp(113)));
        addCaption(card, title, sub, 200);
        card.setOnClickListener(click);
        return card;
    }

    private LinearLayout baseCard(String key) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setFocusable(true);
        card.setClickable(true);
        card.setTag(key);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = dp(24);
        card.setLayoutParams(lp);
        card.setOnFocusChangeListener((v, has) -> {
            LinearLayout c = (LinearLayout) v;
            v.animate().scaleX(has ? 1.05f : 1f).scaleY(has ? 1.05f : 1f).setDuration(140).start();
            View preview = c.getChildAt(0);
            if (preview instanceof FrameLayout) ((FrameLayout) preview).setForeground(has ? ring() : null);
            if (c.getChildCount() > 1 && c.getChildAt(1) instanceof TextView) {
                ((TextView) c.getChildAt(1)).setTextColor(has ? 0xFFFFFFFF : CAPTION);
            }
        });
        return card;
    }

    private void addCaption(LinearLayout card, String title, String sub, int widthDp) {
        TextView t = text(title, 16, CAPTION, true);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        t.setMaxWidth(dp(widthDp));
        t.setPadding(dp(2), dp(10), 0, 0);
        TextView s = text(sub, 13, MUTED, false);
        s.setSingleLine(true);
        s.setEllipsize(TextUtils.TruncateAt.END);
        s.setMaxWidth(dp(widthDp));
        s.setPadding(dp(2), dp(2), 0, 0);
        card.addView(t);
        card.addView(s);
    }

    /** Mini picture of the grid: 1 full, 2 side by side, 3–4 as 2×2. */
    private FrameLayout previewFor(JSONArray panes) {
        FrameLayout box = new FrameLayout(this);
        box.setBackground(rounded(0xFF000000, dp(14)));
        box.setClipToOutline(true);
        int n = panes == null ? 0 : Math.min(panes.length(), 4);
        LinearLayout grid = new LinearLayout(this);
        grid.setOrientation(LinearLayout.VERTICAL);
        grid.setPadding(dp(3), dp(3), dp(3), dp(3));
        int rows = n <= 2 ? 1 : 2, cols = n <= 1 ? 1 : 2, idx = 0;
        for (int r = 0; r < rows; r++) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            for (int c = 0; c < cols; c++) {
                View cell = idx < n ? tile(panes.optString(idx, "")) : new View(this);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
                lp.setMargins(dp(1), dp(1), dp(1), dp(1));
                row.addView(cell, lp);
                idx++;
            }
            grid.addView(row, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        }
        box.addView(grid, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        return box;
    }

    private View tile(String url) {
        FrameLayout t = new FrameLayout(this);
        String h = host(url);
        int hue = 0;
        for (char ch : h.toCharArray()) hue = (hue * 31 + ch) % 360;
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{
                android.graphics.Color.HSVToColor(new float[]{hue, .5f, .42f}),
                android.graphics.Color.HSVToColor(new float[]{(hue + 40) % 360, .5f, .22f})});
        g.setCornerRadius(dp(6));
        t.setBackground(g);
        t.setClipToOutline(true);
        TextView letter = text(h.isEmpty() ? "?" : h.substring(0, 1).toUpperCase(), 22, 0x66FFFFFF, true);
        letter.setGravity(Gravity.CENTER);
        t.addView(letter, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        Matcher m = YT.matcher(url);
        if (m.find()) {
            ImageView img = new ImageView(this);
            img.setScaleType(ImageView.ScaleType.CENTER_CROP);
            t.addView(img, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            loadImage("https://i.ytimg.com/vi/" + m.group(1) + "/mqdefault.jpg", img);
        }
        return t;
    }

    private void loadImage(final String url, final ImageView into) {
        Bitmap cached = IMAGES.get(url);
        if (cached != null) {
            into.setImageBitmap(cached);
            return;
        }
        into.setTag(url);
        LOADER.execute(() -> {
            try {
                HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
                c.setConnectTimeout(6000);
                c.setReadTimeout(8000);
                Bitmap b;
                try (InputStream in = c.getInputStream()) {
                    b = BitmapFactory.decodeStream(in);
                }
                if (b == null) return;
                IMAGES.put(url, b);
                final Bitmap fb = b;
                into.post(() -> {
                    if (url.equals(into.getTag())) into.setImageBitmap(fb);
                });
            } catch (Exception ignored) {
            }
        });
    }

    // ---------- small helpers ----------

    private View logo() {
        LinearLayout g = new LinearLayout(this);
        g.setOrientation(LinearLayout.VERTICAL);
        float[] alphas = {1f, .7f, .5f, .3f};
        int k = 0;
        for (int r = 0; r < 2; r++) {
            LinearLayout row = new LinearLayout(this);
            for (int c = 0; c < 2; c++) {
                View sq = new View(this);
                sq.setBackground(rounded(ACCENT, dp(2)));
                sq.setAlpha(alphas[k++]);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
                lp.setMargins(dp(1), dp(1), dp(1), dp(1));
                row.addView(sq, lp);
            }
            g.addView(row, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        }
        return g;
    }

    private GradientDrawable ring() {
        GradientDrawable d = new GradientDrawable();
        d.setColor(0x00000000);
        d.setCornerRadius(dp(14));
        d.setStroke(dp(3), 0xFFFFFFFF);
        return d;
    }

    private GradientDrawable rounded(int color, int radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(radius);
        return d;
    }

    private TextView text(String s, int sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return t;
    }

    private static String host(String url) {
        if (url == null) return "";
        try {
            String h = android.net.Uri.parse(url).getHost();
            return h == null ? url : h.replaceFirst("^www\\.", "");
        } catch (Exception e) {
            return url;
        }
    }

    private static String hostsOf(JSONArray panes) {
        LinkedHashSet<String> hs = new LinkedHashSet<>();
        for (int i = 0; panes != null && i < panes.length(); i++) hs.add(host(panes.optString(i)));
        return TextUtils.join(" + ", hs);
    }

    private static String paneCount(JSONArray panes) {
        int n = panes == null ? 0 : panes.length();
        return n + (n == 1 ? " pane" : " panes");
    }

    private static String ago(long t) {
        if (t <= 0) return "";
        long s = (System.currentTimeMillis() - t) / 1000;
        if (s < 60) return "just now";
        if (s < 3600) return (s / 60) + "m ago";
        if (s < 86400) return (s / 3600) + "h ago";
        return (s / 86400) + "d ago";
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
