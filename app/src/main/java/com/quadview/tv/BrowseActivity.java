package com.quadview.tv;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Browse panel on the TV. Slides over the grid (other panes keep playing) and returns
 * the chosen link for one pane. Opened from home, it starts a new full-screen pane instead.
 * Search covers history, YouTube and the links on the pane's own page; sources come from history.
 */
public class BrowseActivity extends Activity {

    private static final int PANEL = 0xF20E1115;
    private static final int SURFACE = 0xFF1A1F26;
    private static final int TEXT = 0xFFEEF1F5;
    private static final int MUTED = 0xFF8B93A0;
    private static final int ACCENT = 0xFF4C9DFF;

    private int pane, paneCount;
    private boolean fromHome;
    private String query = "";
    private String filter = "all"; // all | youtube | live | page | host:<site>

    private EditText search;
    private LinearLayout chips, list;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private static final Map<String, JSONArray> ytResults = new HashMap<>(); // kept between openings

    // Reopen where you left off (same search, filter and highlighted row) for 30 minutes
    private static String lastQuery = "", lastFilter = "all", lastFocus = null;
    private static long lastAt = 0;
    private String restoreFocus = null, keepKey = null;

    // Queue mode: OK adds to the pane's "Up next" list; Back returns them all
    private boolean queueMode = false;
    private final java.util.ArrayList<String> queuedUrls = new java.util.ArrayList<>();
    private final java.util.ArrayList<String> queuedTitles = new java.util.ArrayList<>();
    private String ytLoading = null;
    private JSONArray pageLinks = null;
    private boolean pageLoading = false;

    // Favorites / channel drill-in
    private JSONArray favStatus = null;
    private boolean favLoading = false;
    private final Map<String, JSONObject> chanData = new HashMap<>();
    private final java.util.Set<String> chanLoading = new java.util.HashSet<>();
    private final Map<String, String> chanNames = new HashMap<>();
    private String backFilter = "favs";

    private final Runnable rerender = this::renderList;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        pane = getIntent().getIntExtra("pane", 0);
        paneCount = getIntent().getIntExtra("paneCount", 0);
        fromHome = getIntent().getBooleanExtra("fromHome", false);
        queueMode = getIntent().getBooleanExtra("queue", false);
        String source = getIntent().getStringExtra("source");
        if (source != null && !source.isEmpty()) filter = "host:" + source;
        String startFilter = getIntent().getStringExtra("filter");
        if (startFilter != null && !startFilter.isEmpty()) filter = startFilter;
        boolean restore = (source == null || source.isEmpty()) && (startFilter == null || startFilter.isEmpty())
                && System.currentTimeMillis() - lastAt < 30 * 60 * 1000;
        if (restore) {
            query = lastQuery;
            filter = lastFilter;
            restoreFocus = lastFocus;
        }

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.HORIZONTAL);

        View scrim = new View(this);
        scrim.setBackgroundColor(fromHome ? 0xFF0B0D10 : 0x66000000);
        root.addView(scrim, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, fromHome ? 0.18f : 0.36f));

        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackgroundColor(PANEL);
        panel.setPadding(dp(40), dp(32), dp(40), dp(16));
        root.addView(panel, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, fromHome ? 0.82f : 0.64f));

        String heading = queueMode ? "Up next for pane " + (pane + 1) : fromHome ? "Find something to play"
                : pane < paneCount ? "Change pane " + (pane + 1) : "Add pane " + (pane + 1);
        TextView title = text(heading, 24, TEXT, true);
        panel.addView(title);
        TextView hint = text(queueMode
                ? "OK adds to the queue (add as many as you like). Back when done; they play in order as each one ends."
                : "Search your history and YouTube, pick a source, or type a link. Back to cancel.", 13, MUTED, false);
        hint.setPadding(0, dp(4), 0, dp(14));
        panel.addView(hint);

        search = new EditText(this);
        search.setSingleLine(true);
        search.setHint("Search or type a link");
        search.setHintTextColor(0xFF5D6470);
        search.setTextColor(TEXT);
        search.setTextSize(18);
        search.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        search.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        search.setPadding(dp(18), dp(12), dp(18), dp(12));
        search.setBackground(selectable(SURFACE, dp(12), true));
        search.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            public void onTextChanged(CharSequence s, int a, int b, int c) {}
            public void afterTextChanged(Editable s) {
                query = s.toString().trim();
                ui.removeCallbacks(rerender);
                ui.postDelayed(rerender, 250);
            }
        });
        search.setShowSoftInputOnFocus(!QuadViewApp.lastKeyboard);
        search.setOnKeyListener((v, code, ev) -> {
            if (ev.getAction() == KeyEvent.ACTION_DOWN && code == KeyEvent.KEYCODE_DPAD_DOWN) hideKeyboard();
            return false;
        });
        search.setOnEditorActionListener((v, action, e) -> {
            boolean enter = e != null && e.getKeyCode() == KeyEvent.KEYCODE_ENTER && e.getAction() == KeyEvent.ACTION_DOWN;
            if (action != EditorInfo.IME_ACTION_NONE || enter) {
                submit();
                return true;
            }
            return false;
        });
        panel.addView(search, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        HorizontalScrollView chipScroll = new HorizontalScrollView(this);
        chipScroll.setHorizontalScrollBarEnabled(false);
        chipScroll.setPadding(0, dp(14), 0, dp(6));
        chipScroll.setClipToPadding(false);
        chips = new LinearLayout(this);
        chips.setOrientation(LinearLayout.HORIZONTAL);
        chipScroll.addView(chips);
        panel.addView(chipScroll);

        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(0, 0, 0, dp(40));
        scroll.addView(list);
        panel.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(root);
        getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));

        if (restore && !query.isEmpty()) {
            search.setText(query);
            search.setSelection(query.length());
        }
        renderChips();
        renderList();
        if (restoreFocus != null && focusKey(restoreFocus)) {
            restoreFocus = null;
        } else if (filter.startsWith("host:") && list.getChildCount() > 0) {
            focusFirstRow();
        } else {
            search.requestFocus();
        }
    }

    static boolean hasHardwareKeyboard(android.content.Context c) {
        android.content.res.Configuration cfg = c.getResources().getConfiguration();
        return cfg.keyboard == android.content.res.Configuration.KEYBOARD_QWERTY
                && cfg.hardKeyboardHidden != android.content.res.Configuration.HARDKEYBOARDHIDDEN_YES;
    }

    /** Brings up the TV's on-screen keyboard for the search box (remote users). */
    @SuppressWarnings("deprecation")
    private void showKeyboard() {
        search.setShowSoftInputOnFocus(true);
        search.requestFocus();
        final android.view.inputmethod.InputMethodManager imm =
                (android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (imm == null) return;
        if (!imm.showSoftInput(search, android.view.inputmethod.InputMethodManager.SHOW_FORCED)) {
            // some TVs only accept it a moment later, or via the older "toggle" call
            search.postDelayed(() -> {
                if (!imm.showSoftInput(search, android.view.inputmethod.InputMethodManager.SHOW_FORCED)) {
                    imm.toggleSoftInput(android.view.inputmethod.InputMethodManager.SHOW_FORCED, 0);
                }
            }, 150);
        }
    }

    private void hideKeyboard() {
        android.view.inputmethod.InputMethodManager imm =
                (android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (imm != null) imm.hideSoftInputFromWindow(search.getWindowToken(), 0);
    }

    private void saveState() {
        lastQuery = query;
        lastFilter = filter.equals("page") ? "all" : filter;
        View f = getCurrentFocus();
        lastFocus = f != null && f.getTag() != null && isInside(f, list) ? String.valueOf(f.getTag()) : null;
        lastAt = System.currentTimeMillis();
    }

    /** Focus the row whose tag is key; true if found. */
    private boolean focusKey(String key) {
        if (key == null) return false;
        for (int i = 0; i < list.getChildCount(); i++) {
            View v = list.getChildAt(i);
            if (v.isFocusable() && key.equals(String.valueOf(v.getTag()))) {
                v.requestFocus();
                return true;
            }
        }
        return false;
    }

    private View lastFocusable() {
        for (int i = list.getChildCount() - 1; i >= 0; i--) {
            View v = list.getChildAt(i);
            if (v.isFocusable()) return v;
        }
        return null;
    }

    @Override
    protected void onResume() {
        super.onResume();
        QuadViewApp.visible++;
    }

    @Override
    protected void onPause() {
        super.onPause();
        QuadViewApp.visible--;
        saveState();
        hideKeyboard();
    }

    // ---------- actions ----------

    private void submit() {
        hideKeyboard();
        if (query.isEmpty()) return;
        if (query.matches("^@[\\w.\\-]+$")) { // a YouTube @handle: open that channel
            final String h = query;
            note("Looking up " + h + "\u2026");
            new Thread(() -> {
                try {
                    JSONObject ch = YouTubeChannels.resolve(h);
                    ui.post(() -> openChannel(ch.optString("id"), ch.optString("name")));
                } catch (Exception e) {
                    ui.post(() -> toast("Couldn't find " + h));
                }
            }).start();
            return;
        }
        if (looksLikeUrl(query)) {
            choose(query.matches("(?i)^https?://.*") ? query : "https://" + query);
            return;
        }
        Store.recordSearch(this, query);
        if (filter.startsWith("host:") || filter.equals("page")) {
            renderList();
        } else {
            fetchYouTube(query, filter.equals("live"));
        }
        focusFirstRow();
    }

    private void choose(String url) {
        choose(url, false);
    }

    /** nav: open with page navigation on (for site pages you'll click around in). */
    private void choose(String url, boolean nav) {
        if (queueMode) {
            chooseRow(url, Store.host(url));
            return;
        }
        if (!query.isEmpty() && !looksLikeUrl(query)) Store.recordSearch(this, query);
        saveState();
        if (fromHome) {
            JSONObject cfg = Store.onlineConfig(this);
            JSONObject ql = Store.quickLinkFor(this, Store.host(url));
            Intent i = new Intent(this, QuadActivity.class);
            i.putExtra("urls", new String[]{url});
            i.putExtra("desktop", ql != null && ql.has("desktop") ? ql.optBoolean("desktop") : cfg.optBoolean("desktopMode", false));
            i.putExtra("videoOnly", cfg.optBoolean("videoOnly", false));
            i.putExtra("nav", nav);
            startActivity(i);
        } else {
            setResult(RESULT_OK, new Intent().putExtra("url", url).putExtra("pane", pane).putExtra("nav", nav));
        }
        finish();
    }

    /** A result was picked: play it, or in queue mode add it to "Up next" and stay open. */
    private void chooseRow(String url, String title) {
        if (url == null) return;
        if (queueMode) {
            if (!query.isEmpty() && !looksLikeUrl(query)) Store.recordSearch(this, query);
            queuedUrls.add(url);
            queuedTitles.add(title == null ? Store.host(url) : title);
            toast("Up next (" + queuedUrls.size() + "): " + (title == null ? Store.host(url) : title));
            return;
        }
        choose(url);
    }

    /** Quick link row: sites with sections open their own view (a sub-menu); others open directly. */
    private void quickRow(final JSONObject q) {
        final String url = q.optString("url"), name = q.optString("name", Store.host(url));
        JSONArray sub = q.optJSONArray("sub");
        String hint = q.optString("group", Store.host(url));
        if (sub != null && sub.length() > 0) {
            row(url, null, name, hint + " \u00B7 " + (sub.length() + 1) + " pages", false, v -> {
                filter = "host:" + Store.host(url);
                renderChips();
                renderList();
                focusFirstRow();
            }, "\u203A");
        } else {
            row(url, null, name, hint, false, v -> choose(url, true), null);
        }
    }

    private void fetchYouTube(final String q, final boolean live) {
        final String key = (live ? "L:" : "A:") + q.toLowerCase(Locale.US);
        if (ytResults.containsKey(key) || key.equals(ytLoading)) {
            renderList();
            return;
        }
        ytLoading = key;
        renderList();
        new Thread(() -> {
            JSONArray r;
            try {
                r = YouTubeSearch.search(q, live);
            } catch (Exception e) {
                r = new JSONArray();
            }
            final JSONArray res = r;
            ui.post(() -> {
                ytResults.put(key, res);
                if (key.equals(ytLoading)) ytLoading = null;
                if (q.equals(query)) renderList();
            });
        }).start();
    }

    private void loadPageLinks() {
        if (pageLoading) return;
        pageLoading = true;
        new Thread(() -> {
            JSONArray r;
            try {
                r = QuadActivity.pageLinks(pane);
            } catch (Exception e) {
                r = new JSONArray();
            }
            final JSONArray res = r;
            ui.post(() -> {
                pageLinks = res;
                pageLoading = false;
                renderList();
            });
        }).start();
    }

    // ---------- chips ----------

    private void renderChips() {
        chips.removeAllViews();
        addChip("All", "all");
        addChip("YouTube", "youtube");
        addChip("Live", "live");
        addChip("\u2605 Favorites", "favs");
        addChip("Searches", "searches");
        if (!fromHome && pane < paneCount) addChip("On this page", "page");
        java.util.Set<String> seen = new java.util.HashSet<>();
        JSONArray quick = Store.quickLinks(this);
        for (int i = 0; i < quick.length(); i++) {
            JSONObject q = quick.optJSONObject(i);
            if (q == null) continue;
            String h = Store.host(q.optString("url"));
            if (h.isEmpty() || !seen.add(h)) continue;
            addChip(q.optString("name", h), "host:" + h);
        }
        JSONArray sources = Store.sources(this);
        for (int i = 0; i < sources.length() && i < 12; i++) {
            JSONObject s = sources.optJSONObject(i);
            if (s == null) continue;
            String h = s.optString("host");
            if (!seen.add(h)) continue;
            addChip(h + "  " + s.optInt("plays"), "host:" + h);
        }
    }

    private void addChip(String label, final String key) {
        TextView c = text(label, 15, key.equals(filter) ? ACCENT : 0xFFC9CED6, false);
        c.setPadding(dp(16), dp(8), dp(16), dp(8));
        c.setFocusable(true);
        c.setClickable(true);
        c.setSelected(key.equals(filter));
        c.setBackground(chipBackground());
        c.setOnClickListener(v -> {
            filter = filter.equals(key) && !key.equals("all") ? "all" : key;
            if (filter.equals("page")) pageLinks = null;
            renderChips();
            if (!query.isEmpty() && (filter.equals("youtube") || filter.equals("live") || filter.equals("all"))
                    && !looksLikeUrl(query)) {
                fetchYouTube(query, filter.equals("live"));
            } else {
                renderList();
            }
            // keep focus on the chip that was pressed
            for (int i = 0; i < chips.getChildCount(); i++) {
                View ch = chips.getChildAt(i);
                if (key.equals(ch.getTag())) ch.requestFocus();
            }
        });
        c.setTag(key);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = dp(8);
        chips.addView(c, lp);
    }

    // ---------- results ----------

    private void renderList() {
        View focused = getCurrentFocus();
        boolean focusInList = focused != null && isInside(focused, list);
        keepKey = focusInList && focused.getTag() != null ? String.valueOf(focused.getTag()) : null;
        list.removeAllViews();
        String q = query;

        if (!q.isEmpty() && looksLikeUrl(q)) {
            String url = q.matches("(?i)^https?://.*") ? q : "https://" + q;
            section("Open link");
            row(url, null, "Go to " + Store.host(url), url, false, null);
        }

        if (filter.equals("searches")) {
            JSONArray all = Store.searches(this);
            section("Search history");
            int n = 0;
            for (int i = 0; i < all.length(); i++) {
                String t = all.optString(i);
                if (!matches(q, t)) continue;
                searchRow(t);
                n++;
            }
            if (n == 0) note(all.length() == 0 ? "Searches you make show up here." : "No past searches match.");
            if (all.length() > 0) {
                row(null, null, "Clear search history", "Removes the list above", false, v -> {
                    Store.clearSearches(this);
                    renderList();
                    search.requestFocus();
                }, null);
            }
            finishRender(focusInList);
            return;
        }
        if (filter.equals("favs")) {
            favoritesSection(q);
            finishRender(focusInList);
            return;
        }
        if (filter.startsWith("chan:")) {
            channelSection(filter.substring(5));
            finishRender(focusInList);
            return;
        }

        if (filter.equals("page")) {
            section("Links on pane " + (pane + 1));
            if (pageLinks == null) {
                note("Loading links…");
                loadPageLinks();
            } else {
                int shown = 0;
                for (int i = 0; i < pageLinks.length(); i++) {
                    JSONObject l = pageLinks.optJSONObject(i);
                    if (l == null) continue;
                    String t = l.optString("title"), u = l.optString("url");
                    if (!matches(q, t, u)) continue;
                    row(u, l.optString("img"), t.isEmpty() ? Store.host(u) : t, u.replaceFirst("^https?://(www\\.)?", ""), false, null);
                    shown++;
                }
                if (shown == 0) note("No links found. Open a page with thumbnails (like a site's home page) in this pane first.");
            }
            finishRender(focusInList);
            return;
        }

        if (filter.equals("youtube") || filter.equals("live")) {
            youTubeSection(q, filter.equals("live"), true);
            finishRender(focusInList);
            return;
        }

        String host = filter.startsWith("host:") ? filter.substring(5) : null;
        JSONArray hist = Store.history(this);

        JSONArray quick = Store.quickLinks(this);
        if (host == null) {
            boolean any = false;
            for (int i = 0; i < quick.length(); i++) {
                JSONObject ql = quick.optJSONObject(i);
                if (ql == null || !matches(q, ql.optString("name"), ql.optString("url"), ql.optString("group"))) continue;
                if (!any) section("Quick links");
                any = true;
                quickRow(ql);
            }
        }

        JSONArray searches = Store.searches(this);
        if (host == null && searches.length() > 0) {
            if (q.isEmpty()) {
                section("Recent searches");
                for (int i = 0; i < searches.length() && i < 5; i++) searchRow(searches.optString(i));
                if (searches.length() > 5) {
                    row(null, null, "All searches (" + searches.length() + ")", "Your search history", false, v -> {
                        filter = "searches";
                        renderChips();
                        renderList();
                        focusFirstRow();
                    }, "\u203A");
                }
            } else if (!looksLikeUrl(q)) {
                int shownS = 0;
                for (int i = 0; i < searches.length() && shownS < 3; i++) {
                    String t = searches.optString(i);
                    if (t.equalsIgnoreCase(q) || !t.toLowerCase(Locale.US).contains(q.toLowerCase(Locale.US))) continue;
                    if (shownS == 0) section("Previous searches");
                    searchRow(t);
                    shownS++;
                }
            }
        }

        if (host != null) {
            JSONObject ql = Store.quickLinkFor(this, host);
            section(ql != null ? ql.optString("name", host) : host);
            final String home = ql != null ? ql.optString("url") : "https://" + host + "/";
            row(home, null, "Home page", "Opens with page navigation on", false, v -> choose(home, true), null);
            JSONArray sub = ql == null ? null : ql.optJSONArray("sub");
            for (int i = 0; sub != null && i < sub.length(); i++) {
                JSONObject sp = sub.optJSONObject(i);
                if (sp == null) continue;
                final String su = sp.optString("url");
                row(su, null, sp.optString("name", su), su.replaceFirst("^https?://(www\\.)?", ""), false, v -> choose(su, true), null);
            }
            String login = Store.onlineConfig(this).optString("loginUrl", "");
            if (!login.isEmpty() && Store.host(login).equals(host) && !login.equals(home)) {
                row(login, null, "Sign in", "Opens the sign-in page", false, v -> choose(login, true), null);
            }
            section("Played before");
        } else if (q.isEmpty()) {
            section("Recently played");
        } else {
            section("From your history");
        }
        int shown = 0, limit = host == null && !q.isEmpty() ? 8 : 40;
        for (int i = 0; i < hist.length() && shown < limit; i++) {
            JSONObject h = hist.optJSONObject(i);
            if (h == null) continue;
            String u = h.optString("url"), t = cleanTitle(h.optString("title"), u);
            if (host != null && !Store.host(u).equals(host)) continue;
            if (!matches(q, t, u)) continue;
            int count = h.optInt("count", 1);
            row(u, null, t, Store.host(u) + " · " + ago(h.optLong("time")) + (count > 1 ? " · played " + count + "×" : ""), false, null);
            shown++;
        }
        if (shown == 0) note(q.isEmpty() ? "Things you play show up here." : "Nothing in your history matches.");

        if (host == null && !q.isEmpty() && !looksLikeUrl(q)) youTubeSection(q, false, false);
        finishRender(focusInList);
    }

    private void youTubeSection(String q, boolean live, boolean standalone) {
        section(live ? "Live on YouTube" : "YouTube");
        if (q.isEmpty()) {
            note("Type a search above, then press Search on the keyboard.");
            return;
        }
        String key = (live ? "L:" : "A:") + q.toLowerCase(Locale.US);
        JSONArray res = ytResults.get(key);
        if (res == null) {
            if (key.equals(ytLoading)) {
                note("Searching YouTube…");
            } else {
                final boolean fl = live;
                row(null, null, "Search YouTube for “" + q + "”", "Press OK", false, v -> fetchYouTube(query, fl));
            }
            return;
        }
        if (res.length() == 0) {
            note("No YouTube results.");
            return;
        }
        for (int i = 0; i < res.length(); i++) {
            JSONObject v = res.optJSONObject(i);
            if (v == null) continue;
            if ("channel".equals(v.optString("type"))) {
                final String cid = v.optString("id"), nm = v.optString("title");
                String csub = "Channel" + (v.optString("handle").isEmpty() ? "" : " \u00B7 " + v.optString("handle"))
                        + (v.optString("subs").isEmpty() ? "" : " \u00B7 " + v.optString("subs"));
                row(null, v.optString("thumb"), nm, csub, false, x -> openChannel(cid, nm), "\u203A");
                continue;
            }
            String sub = v.optString("channel");
            boolean isLive = v.optBoolean("live");
            String extra = isLive ? "LIVE" : v.optString("length");
            if (!isLive && !v.optString("views").isEmpty()) sub += " · " + v.optString("views");
            row(v.optString("url"), v.optString("thumb"), v.optString("title"), sub, isLive, null, extra);
        }
    }

    // ---------- search history ----------

    private void searchRow(final String term) {
        row(null, null, "\u21BA  " + term, "Search again", false, v -> rerunSearch(term), null);
        View last = list.getChildAt(list.getChildCount() - 1);
        if (last != null) last.setTag("s:" + term);
    }

    private void rerunSearch(String term) {
        hideKeyboard();
        if (!filter.equals("youtube") && !filter.equals("live")) filter = "all";
        renderChips();
        search.setText(term);
        search.setSelection(term.length());
        query = term;
        Store.recordSearch(this, term);
        fetchYouTube(term, filter.equals("live"));
        focusFirstRow();
    }

    // ---------- favorites ----------

    private void favoritesSection(String q) {
        boolean handleLike = q.matches("^@[\\w.\\-]+$") || q.matches("(?i).*youtube\\.com/(@|channel/|c/).*");
        if (handleLike) {
            section("Add a channel");
            final String hq = q;
            row(null, null, "Add " + q + " to favorites", "Looks the channel up on YouTube", false, v -> addFavorite(hq), null);
        }
        if (favStatus == null) {
            section("Favorite channels");
            note("Checking who's live\u2026");
            loadFavorites(false);
            return;
        }
        if (favStatus.length() == 0) {
            section("Favorite channels");
            note("No favorites yet. Search YouTube for a channel, open it and choose Add to favorites, "
                    + "or type its @handle above and press Search.");
            return;
        }
        boolean anyLive = false;
        for (int i = 0; i < favStatus.length(); i++) {
            JSONObject f = favStatus.optJSONObject(i);
            JSONObject st = f == null ? null : f.optJSONObject("status");
            if (st == null || !(st.optBoolean("live") || st.optBoolean("upcoming"))) continue;
            if (!matches(q, f.optString("name"), f.optString("handle"), st.optString("title"))) continue;
            if (!anyLive) section("Live and upcoming");
            anyLive = true;
            boolean live = st.optBoolean("live");
            String sub = f.optString("name") + (live ? " \u00B7 live now" : " \u00B7 starts " + when(st.optLong("start")));
            row(st.optString("url"), st.optString("thumb"), st.optString("title", f.optString("name")), sub, live, null,
                    live ? "LIVE" : "SOON");
        }
        section("Favorite channels");
        for (int i = 0; i < favStatus.length(); i++) {
            final JSONObject f = favStatus.optJSONObject(i);
            if (f == null || !matches(q, f.optString("name"), f.optString("handle"))) continue;
            JSONObject st = f.optJSONObject("status");
            boolean live = st != null && st.optBoolean("live");
            boolean up = st != null && st.optBoolean("upcoming");
            String sub = live ? "Live now" : up ? "Upcoming" : f.optString("handle", "Channel");
            final String id = f.optString("id"), nm = f.optString("name");
            row(null, f.optString("avatar"), nm, sub + " \u00B7 recent videos", live, v -> openChannel(id, nm),
                    live ? "LIVE" : "\u203A");
        }
        row(null, null, "Check again", "Refresh live status", false, v -> {
            favStatus = null;
            renderList();
            loadFavorites(true);
        }, null);
    }

    private void loadFavorites(final boolean force) {
        if (favLoading) return;
        favLoading = true;
        new Thread(() -> {
            JSONArray r = YouTubeChannels.favoritesWithStatus(this, force);
            ui.post(() -> {
                favStatus = r;
                favLoading = false;
                if (filter.equals("favs")) renderList();
            });
        }).start();
    }

    private void addFavorite(final String input) {
        toast("Adding\u2026");
        new Thread(() -> {
            try {
                JSONObject ch = YouTubeChannels.resolve(input);
                Store.addFavorite(this, ch);
                ui.post(() -> {
                    toast("Added " + ch.optString("name"));
                    search.setText("");
                    favStatus = null;
                    renderList();
                });
            } catch (Exception e) {
                ui.post(() -> toast("Couldn't add: " + e.getMessage()));
            }
        }).start();
    }

    private void openChannel(String id, String name) {
        if (id == null || id.isEmpty()) return;
        if (!filter.startsWith("chan:")) backFilter = filter;
        chanNames.put(id, name);
        filter = "chan:" + id;
        renderChips();
        renderList();
        focusFirstRow();
    }

    private void channelSection(final String id) {
        section(chanNames.containsKey(id) ? chanNames.get(id) : "Channel");
        JSONObject d = chanData.get(id);
        if (d == null) {
            note("Loading channel\u2026");
            loadChannel(id, false);
            return;
        }
        if (d.has("error")) {
            note("Couldn't load this channel: " + d.optString("error"));
            return;
        }
        JSONObject st = d.optJSONObject("status");
        if (st != null && st.optBoolean("live")) {
            row(st.optString("url"), st.optString("thumb"), st.optString("title", "Live stream"), "Live now", true, null, "LIVE");
        } else if (st != null && st.optBoolean("upcoming")) {
            row(st.optString("url"), st.optString("thumb"), st.optString("title", "Upcoming stream"),
                    "Starts " + when(st.optLong("start")), false, null, "SOON");
        }
        final JSONObject ch = d.optJSONObject("channel");
        final boolean fav = d.optBoolean("favorite");
        row(null, ch == null ? null : ch.optString("avatar"), fav ? "Remove from favorites" : "\u2605  Add to favorites",
                ch == null ? "" : ch.optString("handle"), false, v -> {
                    try {
                        if (fav) Store.removeFavorite(this, id);
                        else if (ch != null) Store.addFavorite(this, ch);
                        d.put("favorite", !fav);
                        favStatus = null;
                        toast(fav ? "Removed" : "Added to favorites");
                    } catch (Exception ignored) {
                    }
                    renderList();
                }, null);
        JSONArray vids = d.optJSONArray("videos");
        section("Recent videos");
        if (vids == null || vids.length() == 0) note("No recent videos.");
        for (int i = 0; vids != null && i < vids.length(); i++) {
            JSONObject v = vids.optJSONObject(i);
            if (v == null) continue;
            String sub = ago(v.optLong("time")) + (v.has("views") ? " \u00B7 " + v.optLong("views") + " views" : "");
            row(v.optString("url"), v.optString("thumb"), v.optString("title"), sub, false, null);
        }
    }

    private void loadChannel(final String id, final boolean force) {
        if (!chanLoading.add(id)) return;
        new Thread(() -> {
            JSONObject r;
            try {
                r = YouTubeChannels.channel(this, id, force);
            } catch (Exception e) {
                r = new JSONObject();
                try {
                    r.put("error", e.getMessage());
                } catch (Exception ignored) {
                }
            }
            final JSONObject res = r;
            ui.post(() -> {
                chanData.put(id, res);
                chanLoading.remove(id);
                if (filter.equals("chan:" + id)) renderList();
            });
        }).start();
    }

    @Override
    public void onBackPressed() {
        if (filter.startsWith("chan:")) { // back from a channel to where you came from
            filter = backFilter == null || backFilter.startsWith("chan:") ? "favs" : backFilter;
            renderChips();
            renderList();
            focusFirstRow();
            return;
        }
        if (queueMode && !queuedUrls.isEmpty()) {
            setResult(RESULT_OK, new Intent().putExtra("pane", pane)
                    .putExtra("queueUrls", queuedUrls.toArray(new String[0]))
                    .putExtra("queueTitles", queuedTitles.toArray(new String[0])));
        }
        super.onBackPressed();
    }

    private static String when(long t) {
        if (t <= 0) return "soon";
        return android.text.format.DateUtils.getRelativeTimeSpanString(t, System.currentTimeMillis(),
                android.text.format.DateUtils.MINUTE_IN_MILLIS).toString();
    }

    private void toast(String s) {
        android.widget.Toast.makeText(this, s, android.widget.Toast.LENGTH_SHORT).show();
    }

    private void finishRender(boolean focusInList) {
        if (restoreFocus != null && focusKey(restoreFocus)) {
            restoreFocus = null;
            return;
        }
        if (focusInList && focusKey(keepKey)) return;
        if (focusInList || getCurrentFocus() == null) focusFirstRow();
    }

    private void focusFirstRow() {
        for (int i = 0; i < list.getChildCount(); i++) {
            View v = list.getChildAt(i);
            if (v.isFocusable()) {
                v.requestFocus();
                return;
            }
            if (v instanceof HorizontalScrollView) {
                View inner = ((HorizontalScrollView) v).getChildAt(0);
                if (inner instanceof LinearLayout && ((LinearLayout) inner).getChildCount() > 0) {
                    ((LinearLayout) inner).getChildAt(0).requestFocus();
                    return;
                }
            }
        }
    }

    // ---------- views ----------

    private void section(String title) {
        TextView t = text(title, 14, MUTED, true);
        t.setPadding(dp(4), dp(18), 0, dp(8));
        list.addView(t);
    }

    private void note(String s) {
        TextView t = text(s, 15, 0xFF5D6470, false);
        t.setPadding(dp(4), dp(6), 0, dp(6));
        list.addView(t);
    }

    private void row(final String url, String img, String title, String sub, boolean live, View.OnClickListener click) {
        row(url, img, title, sub, live, click, live ? "LIVE" : null);
    }

    private void row(final String url, String img, String title, String sub, boolean live,
                     View.OnClickListener click, String badge) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setFocusable(true);
        r.setClickable(true);
        r.setPadding(dp(10), dp(8), dp(10), dp(8));
        r.setBackground(selectable(0x00000000, dp(12), false));

        FrameLayout thumb = new FrameLayout(this);
        String key = url == null ? "?" : Store.host(url);
        int hue = 0;
        for (char ch : key.toCharArray()) hue = (hue * 31 + ch) % 360;
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{
                Color.HSVToColor(new float[]{hue, .5f, .42f}), Color.HSVToColor(new float[]{(hue + 40) % 360, .5f, .22f})});
        g.setCornerRadius(dp(8));
        thumb.setBackground(g);
        thumb.setClipToOutline(true);
        TextView letter = text(url == null ? "⌕" : (key.isEmpty() ? "?" : key.substring(0, 1).toUpperCase(Locale.US)), 26, 0x88FFFFFF, true);
        letter.setGravity(Gravity.CENTER);
        thumb.addView(letter, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        String src = img != null && img.startsWith("http") ? img : ImageLoader.youTubeThumb(url);
        if (src != null) {
            ImageView iv = new ImageView(this);
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            thumb.addView(iv, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            ImageLoader.load(src, iv);
        }
        if (badge != null && !badge.isEmpty()) {
            TextView b = text(badge, 11, Color.WHITE, true);
            b.setPadding(dp(5), dp(1), dp(5), dp(1));
            GradientDrawable bb = new GradientDrawable();
            bb.setColor(live ? 0xFFFF4D4F : 0xCC000000);
            bb.setCornerRadius(dp(4));
            b.setBackground(bb);
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, live ? Gravity.BOTTOM | Gravity.START : Gravity.BOTTOM | Gravity.END);
            lp.setMargins(dp(5), 0, dp(5), dp(5));
            thumb.addView(b, lp);
        }
        r.addView(thumb, new LinearLayout.LayoutParams(dp(144), dp(81)));

        LinearLayout meta = new LinearLayout(this);
        meta.setOrientation(LinearLayout.VERTICAL);
        meta.setPadding(dp(16), 0, 0, 0);
        TextView t = text(title, 17, TEXT, true);
        t.setMaxLines(2);
        t.setEllipsize(TextUtils.TruncateAt.END);
        TextView s = text(sub, 13, MUTED, false);
        s.setSingleLine(true);
        s.setEllipsize(TextUtils.TruncateAt.END);
        s.setPadding(0, dp(3), 0, 0);
        meta.addView(t);
        meta.addView(s);
        r.addView(meta, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        r.setTag(url != null ? url : "t:" + title);
        r.setOnClickListener(click != null ? click : v -> chooseRow(url, title));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(4);
        list.addView(r, lp);
    }

    private StateListDrawable selectable(int base, int radius, boolean outline) {
        StateListDrawable s = new StateListDrawable();
        GradientDrawable on = new GradientDrawable();
        on.setColor(outline ? base : 0x26FFFFFF);
        on.setCornerRadius(radius);
        if (outline) on.setStroke(dp(2), ACCENT);
        GradientDrawable off = new GradientDrawable();
        off.setColor(base);
        off.setCornerRadius(radius);
        s.addState(new int[]{android.R.attr.state_focused}, on);
        s.addState(new int[]{}, off);
        return s;
    }

    private StateListDrawable chipBackground() {
        StateListDrawable s = new StateListDrawable();
        GradientDrawable focused = new GradientDrawable();
        focused.setColor(0xFFEEF1F5);
        focused.setCornerRadius(dp(20));
        GradientDrawable selected = new GradientDrawable();
        selected.setColor(0x334C9DFF);
        selected.setStroke(dp(1), 0x884C9DFF);
        selected.setCornerRadius(dp(20));
        GradientDrawable normal = new GradientDrawable();
        normal.setColor(SURFACE);
        normal.setCornerRadius(dp(20));
        s.addState(new int[]{android.R.attr.state_focused}, focused);
        s.addState(new int[]{android.R.attr.state_selected}, selected);
        s.addState(new int[]{}, normal);
        return s;
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        QuadViewApp.noteKey(e);
        int code = e.getKeyCode();
        // Remote: Select on the search box opens the on-screen keyboard. Keyboard: just type.
        search.setShowSoftInputOnFocus(!QuadViewApp.lastKeyboard);
        if (getCurrentFocus() == search && !QuadViewApp.lastKeyboard && e.getAction() == KeyEvent.ACTION_UP
                && (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER)) {
            showKeyboard();
            return true;
        }
        if (e.getAction() == KeyEvent.ACTION_DOWN
                && (code == KeyEvent.KEYCODE_DPAD_DOWN || code == KeyEvent.KEYCODE_DPAD_UP)) {
            View f = getCurrentFocus();
            if (f == search) hideKeyboard();
            if (f != null) {
                View next = android.view.FocusFinder.getInstance().findNextFocus(
                        (ViewGroup) getWindow().getDecorView(), f,
                        code == KeyEvent.KEYCODE_DPAD_DOWN ? View.FOCUS_DOWN : View.FOCUS_UP);
                if (next == null) { // wrap around: bottom -> search box, top -> last row
                    if (code == KeyEvent.KEYCODE_DPAD_DOWN) {
                        search.requestFocus();
                        if (list.getParent() instanceof ScrollView) ((ScrollView) list.getParent()).smoothScrollTo(0, 0);
                    } else {
                        View last = lastFocusable();
                        if (last != null) last.requestFocus();
                    }
                    return true;
                }
            }
        }
        // Chips turn dark text when focused (white background)
        boolean r = super.dispatchKeyEvent(e);
        View f = getCurrentFocus();
        for (int i = 0; i < chips.getChildCount(); i++) {
            View c = chips.getChildAt(i);
            if (c instanceof TextView) {
                boolean sel = String.valueOf(c.getTag()).equals(filter);
                ((TextView) c).setTextColor(c == f ? 0xFF0B0D10 : sel ? ACCENT : 0xFFC9CED6);
            }
        }
        recolorRecentChips(f);
        return r;
    }

    private void recolorRecentChips(View f) {
        for (int i = 0; i < list.getChildCount(); i++) {
            View v = list.getChildAt(i);
            if (v instanceof HorizontalScrollView) {
                View inner = ((HorizontalScrollView) v).getChildAt(0);
                if (inner instanceof LinearLayout) {
                    LinearLayout l = (LinearLayout) inner;
                    for (int k = 0; k < l.getChildCount(); k++) {
                        View c = l.getChildAt(k);
                        if (c instanceof TextView) ((TextView) c).setTextColor(c == f ? 0xFF0B0D10 : 0xFFC9CED6);
                    }
                }
            }
        }
    }

    // ---------- helpers ----------

    private static boolean isInside(View v, ViewGroup parent) {
        android.view.ViewParent p = v.getParent();
        while (p != null) {
            if (p == parent) return true;
            p = p.getParent();
        }
        return false;
    }

    static boolean looksLikeUrl(String s) {
        s = s.trim();
        return s.matches("(?i)^https?://\\S+") || s.matches("(?i)^([\\w-]+\\.)+[a-z]{2,}(/\\S*)?$");
    }

    private static boolean matches(String q, String... fields) {
        if (q == null || q.isEmpty()) return true;
        String hay = TextUtils.join(" ", fields).toLowerCase(Locale.US);
        for (String w : q.toLowerCase(Locale.US).split("\\s+")) if (!hay.contains(w)) return false;
        return true;
    }

    private static String cleanTitle(String t, String url) {
        t = t == null ? "" : t.replace(" - YouTube", "").trim();
        return t.isEmpty() || t.startsWith("http") ? Store.host(url) : t;
    }

    private static String ago(long t) {
        if (t <= 0) return "";
        long s = (System.currentTimeMillis() - t) / 1000;
        if (s < 60) return "just now";
        if (s < 3600) return (s / 60) + "m ago";
        if (s < 86400) return (s / 3600) + "h ago";
        return (s / 86400) + "d ago";
    }

    private TextView text(String s, int sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return t;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
