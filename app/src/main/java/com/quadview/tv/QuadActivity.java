package com.quadview.tv;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.webkit.CookieManager;
import android.webkit.PermissionRequest;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.json.JSONObject;

/** Shows 1–4 web pages in a grid, each in its own WebView, sharing one sign-in. */
public class QuadActivity extends Activity {

    private static final int COLOR_SELECTED = 0xFF2E9BFF;
    private static final int COLOR_POINTER = 0xFFFF9F1A;
    private static final int COLOR_NONE = 0xFF000000;

    private static final String DESKTOP_UA =
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) "
                    + "Chrome/131.0.0.0 Safari/537.36";

    /**
     * Injected into every page: controls sound (using YouTube's own player when present),
     * keeps panes playing unless you paused them, and the optional video-only view.
     */
    private static String pageJs;

    /** assets/page.js: sound, keep-playing, fill-pane, zoom and typing detection. */
    private String pageScript() {
        if (pageJs == null) pageJs = Store.readAsset(this, "page.js");
        return pageJs;
    }

    // Per-pane settings, kept in the same order as webs
    private final List<Boolean> fills = new ArrayList<>();
    private final List<Float> zooms = new ArrayList<>();
    /** Panes where the site controls playback itself (QuadView only moves the sound). */
    private final List<Boolean> handsOff = new ArrayList<>();
    private final java.util.Set<WebView> typingIn =
            java.util.Collections.synchronizedSet(new java.util.HashSet<>());

    /** Called from the page when a text box gains or loses focus. */
    private class TypingBridge {
        private final WebView w;

        TypingBridge(WebView w) {
            this.w = w;
        }

        @android.webkit.JavascriptInterface
        public void typing(boolean on) {
            if (on) typingIn.add(w); else typingIn.remove(w);
        }

        /** The pane's video finished: play the next one in its queue, if any. */
        @android.webkit.JavascriptInterface
        public void ended() {
            runOnUiThread(() -> playNext(webs.indexOf(w), true));
        }
    }

    // ---------- Up next queue (per pane) ----------

    private final List<List<JSONObject>> queues = new ArrayList<>();

    private List<JSONObject> queueOf(int i) {
        return i >= 0 && i < queues.size() ? queues.get(i) : new ArrayList<>();
    }

    private void addToQueue(int i, String url, String title) {
        if (i < 0 || i >= queues.size() || url == null || url.isEmpty()) return;
        try {
            JSONObject o = new JSONObject();
            o.put("url", url);
            o.put("title", title == null || title.isEmpty() ? hostOf(url) : title);
            queues.get(i).add(o);
        } catch (Exception ignored) {
        }
    }

    /** auto: called when a video ended (quiet if the queue is empty). */
    private void playNext(int i, boolean auto) {
        if (i < 0 || i >= webs.size()) return;
        List<JSONObject> q = queues.get(i);
        if (q.isEmpty()) {
            if (!auto) toast("Nothing queued for pane " + (i + 1));
            return;
        }
        JSONObject next = q.remove(0);
        String url = next.optString("url");
        load(webs.get(i), url);
        if (i < startUrls.size()) startUrls.set(i, url);
        toast("Pane " + (i + 1) + ": " + next.optString("title") + (q.isEmpty() ? "" : "  (" + q.size() + " more queued)"));
    }

    private boolean typingActive() {
        return !webs.isEmpty() && selected < webs.size() && typingIn.contains(webs.get(selected));
    }

    /** The grid currently on screen, for the phone remote. */
    static volatile QuadActivity current;

    private static final Pattern YOUTUBE = Pattern.compile(
            "(?:youtube\\.com/(?:watch\\?(?:.*&)?v=|live/|shorts/)|youtu\\.be/)([A-Za-z0-9_-]{11})");

    private final List<FrameLayout> frames = new ArrayList<>();
    /** Each pane's current page, readable from the remote server thread. */
    private volatile String[] paneUrls = new String[0];
    private volatile String[] paneTitles = new String[0];
    private final List<android.widget.TextView> labels = new ArrayList<>();
    private final List<WebView> webs = new ArrayList<>();
    /** Panes are positioned absolutely in this container, so adding, closing or going
     *  full screen only moves them: nothing is reloaded and playback continues. */
    private FrameLayout grid;
    private final List<String> startUrls = new ArrayList<>();

    private FrameLayout root;
    private PointerView pointer;
    private int selected = 0;
    private int audio = 0;
    private boolean fullscreen = false;
    private boolean pointerMode = false;
    private boolean loginMode = false;
    private boolean videoOnly = false;
    private boolean desktop = false;
    private boolean okLongHandled = false;
    private float px, py;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        String[] urls = getIntent().getStringArrayExtra("urls");
        if (urls == null || urls.length == 0) {
            finish();
            return;
        }
        int n = Math.min(urls.length, 4);
        loginMode = getIntent().getBooleanExtra("login", false);
        videoOnly = getIntent().getBooleanExtra("videoOnly", false);
        desktop = getIntent().getBooleanExtra("desktop", false);
        audio = Math.max(0, Math.min(getIntent().getIntExtra("audio", 0), n - 1));
        selected = audio;

        CookieManager.getInstance().setAcceptCookie(true);

        root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        grid = new FrameLayout(this);
        for (int i = 0; i < n; i++) addPaneView();
        grid.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (r - l != or - ol || b - t != ob - ot) v.post(this::layoutPanes);
        });

        root.addView(grid, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        pointer = new PointerView(this);
        pointer.setVisibility(View.GONE);
        root.addView(pointer, new FrameLayout.LayoutParams(dp(26), dp(26)));

        setContentView(root);

        current = this;
        if (!loginMode) Store.recordLayout(this, java.util.Arrays.copyOf(urls, n));
        for (int i = 0; i < n; i++) {
            startUrls.add(urls[i]);
            load(webs.get(i), urls[i]);
        }
        wake();
        updateBorders();
        if (loginMode || getIntent().getBooleanExtra("nav", false)) root.post(() -> setNavMode(true));
    }

    private WebView createWebView() {
        WebView w = new WebView(this);
        WebSettings s = w.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        if (desktop) s.setUserAgentString(DESKTOP_UA);
        CookieManager.getInstance().setAcceptThirdPartyCookies(w, true);

        w.setBackgroundColor(Color.BLACK);
        w.setFocusable(false);
        w.setFocusableInTouchMode(false);
        w.addJavascriptInterface(new TypingBridge(w), "QVT");
        // Run page.js in every frame, including embedded players from other sites, so the
        // app can unmute a player that starts muted (e.g. watchbowling.tv) without a mouse.
        try {
            if (androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.DOCUMENT_START_SCRIPT)) {
                androidx.webkit.WebViewCompat.addDocumentStartJavaScript(w, pageScript(), java.util.Collections.singleton("*"));
            }
        } catch (Exception ignored) {
            // older WebView: sound control still works for players that aren't embedded
        }

        w.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return false; // keep every link inside its pane
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                inject(view, null);
                recordUrls();
                if (!loginMode) Store.recordVisit(QuadActivity.this, url, view.getTitle());
                if (navMode && webs.indexOf(view) == selected) {
                    view.postDelayed(() -> navCall("__qvNav.move('start')", null), 600);
                }
            }

            @Override
            public void doUpdateVisitedHistory(WebView view, String url, boolean isReload) {
                recordUrls(); // also catches in-page navigation
            }
        });

        w.setWebChromeClient(new WebChromeClient() {
            // A site's own full-screen button: fill the screen with its player
            @Override
            public void onShowCustomView(View view, CustomViewCallback callback) {
                showCustom(w, view, callback);
            }

            @Override
            public void onHideCustomView() {
                exitCustom(false);
            }

            @Override
            public void onPermissionRequest(PermissionRequest request) {
                List<String> ok = new ArrayList<>();
                for (String r : request.getResources()) {
                    if (PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID.equals(r)) ok.add(r); // DRM
                }
                if (ok.isEmpty()) request.deny();
                else request.grant(ok.toArray(new String[0]));
            }

            @Override
            public void onReceivedTitle(WebView view, String title) {
                recordUrls();
            }

            @Override
            public Bitmap getDefaultVideoPoster() {
                return Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888); // hide grey play icon
            }
        });
        return w;
    }

    /** Turns normal YouTube links into player links and adds https:// when missing. */
    static String normalize(String url) {
        String u = url.trim();
        Matcher m = YOUTUBE.matcher(u);
        if (!u.contains("/embed/") && m.find()) {
            return "https://www.youtube.com/embed/" + m.group(1) + "?autoplay=1&mute=1&playsinline=1";
        }
        if (!u.matches("(?i)^[a-z][a-z0-9+.-]*:.*")) u = "https://" + u;
        return u;
    }

    private void load(WebView w, String rawUrl) {
        String url = normalize(rawUrl);
        Map<String, String> headers = new HashMap<>();
        if (url.contains("youtube.com/embed") || url.contains("youtube-nocookie.com/embed")) {
            // YouTube embeds refuse to play without a referrer
            headers.put("Referer", "https://com.quadview.tv/");
        }
        w.loadUrl(url, headers);
    }

    private void inject(WebView w, String command) {
        int i = webs.indexOf(w);
        if (i < 0) return;
        boolean muted = i != audio;
        String js = pageScript()
                + ";window.__qv.muted=" + muted + ";"
                + "window.__qv.videoOnly=" + (i < fills.size() ? fills.get(i) : videoOnly) + ";"
                + "window.__qv.zoom=" + (i < zooms.size() ? zooms.get(i) : 1f) + ";"
                + "window.__qv.handsOff=" + (i < handsOff.size() && handsOff.get(i)) + ";"
                + "window.__qv.apply();"
                + (command == null ? "" : command);
        w.evaluateJavascript(js, null);
    }

    private void setAudio(int i) {
        audio = i;
        for (WebView w : webs) inject(w, null);
    }

    // ---------- keys ----------

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        QuadViewApp.noteKey(e);
        wake();
        if (e.getKeyCode() == KeyEvent.KEYCODE_ESCAPE) e = asBack(e); // keyboard Esc works as Back
        if (customView != null) return customKey(e);
        if (menuPanel != null) return menuKey(e);
        if (navMode) return navKey(e);
        return pointerMode ? pointerKey(e) : gridKey(e) || super.dispatchKeyEvent(e);
    }

    private boolean gridKey(KeyEvent e) {
        int code = e.getKeyCode();
        boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
        boolean up = e.getAction() == KeyEvent.ACTION_UP;

        switch (code) {
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (down) moveSelection(code);
                return true;

            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                if (down) {
                    if (e.getRepeatCount() == 0) {
                        okLongHandled = false;
                    } else if (!okLongHandled && e.getEventTime() - e.getDownTime() >= 600) {
                        okLongHandled = true;
                        toggleFullscreen();
                    }
                } else if (up && !okLongHandled) {
                    setAudio(selected);
                    updateBorders();
                    showLabel(selected);
                }
                return true;

            case KeyEvent.KEYCODE_MENU:
            case KeyEvent.KEYCODE_SETTINGS:
            case KeyEvent.KEYCODE_BUTTON_Y:
                if (up) openMenu();
                return true;

            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
            case KeyEvent.KEYCODE_MEDIA_PLAY:
            case KeyEvent.KEYCODE_MEDIA_PAUSE:
                if (up) inject(webs.get(selected), "window.__qv.toggle();");
                return true;

            case KeyEvent.KEYCODE_1:
            case KeyEvent.KEYCODE_2:
            case KeyEvent.KEYCODE_3:
            case KeyEvent.KEYCODE_4: {
                int idx = code - KeyEvent.KEYCODE_1;
                if (up && idx < webs.size()) {
                    selected = idx;
                    if (fullscreen) {
                        applyLayout();
                        setAudio(idx);
                    }
                    updateBorders();
                    showLabel(idx);
                }
                return true;
            }
            case KeyEvent.KEYCODE_F:
                if (up) toggleFullscreen();
                return true;
            case KeyEvent.KEYCODE_S:
                if (up) {
                    setAudio(selected);
                    updateBorders();
                    showLabel(selected);
                }
                return true;
            case KeyEvent.KEYCODE_SPACE:
                if (up) inject(webs.get(selected), "window.__qv.toggle();");
                return true;
            case KeyEvent.KEYCODE_B:
                if (up) openBrowse(selected);
                return true;
            case KeyEvent.KEYCODE_A:
                if (up && webs.size() < 4) openBrowse(webs.size());
                return true;
            case KeyEvent.KEYCODE_N:
                if (up) setNavMode(true);
                return true;
            case KeyEvent.KEYCODE_P:
                if (up) setPointerMode(true);
                return true;
            case KeyEvent.KEYCODE_M:
                if (up) openMenu();
                return true;
            case KeyEvent.KEYCODE_V:
                if (up) toggleFill(selected);
                return true;
            case KeyEvent.KEYCODE_EQUALS:
            case KeyEvent.KEYCODE_PLUS:
            case KeyEvent.KEYCODE_NUMPAD_ADD:
                if (up) zoom(selected, 1);
                return true;
            case KeyEvent.KEYCODE_MINUS:
            case KeyEvent.KEYCODE_NUMPAD_SUBTRACT:
                if (up) zoom(selected, -1);
                return true;
            case KeyEvent.KEYCODE_0:
                if (up) zoom(selected, 0);
                return true;

            case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:
                if (up) setNavMode(true);
                return true;
            case KeyEvent.KEYCODE_MEDIA_REWIND:
            case KeyEvent.KEYCODE_R:
                if (up) webs.get(selected).reload();
                return true;

            case KeyEvent.KEYCODE_BACK:
                if (up) {
                    if (fullscreen) toggleFullscreen();
                    else openMenu(); // Exit is in the menu
                }
                return true;
        }
        return false;
    }

    private void moveSelection(int code) {
        int n = webs.size();
        if (n <= 1) return;
        if (fullscreen) {
            // In full screen, arrows flip to the next/previous pane and bring its sound
            int dir = (code == KeyEvent.KEYCODE_DPAD_RIGHT || code == KeyEvent.KEYCODE_DPAD_DOWN) ? 1 : -1;
            selected = (selected + dir + n) % n;
            applyLayout();
            setAudio(selected);
        } else {
            int cols = n == 1 ? 1 : 2, rowCount = n <= 2 ? 1 : 2;
            int col = selected % cols, row = selected / cols;
            if (code == KeyEvent.KEYCODE_DPAD_LEFT) col--;
            if (code == KeyEvent.KEYCODE_DPAD_RIGHT) col++;
            if (code == KeyEvent.KEYCODE_DPAD_UP) row--;
            if (code == KeyEvent.KEYCODE_DPAD_DOWN) row++;
            col = Math.max(0, Math.min(col, cols - 1));
            row = Math.max(0, Math.min(row, rowCount - 1));
            int idx = row * cols + col;
            if (idx < n) selected = idx;
        }
        updateBorders();
        showLabel(selected);
    }

    private void toggleFullscreen() {
        if (webs.size() <= 1) return;
        fullscreen = !fullscreen;
        applyLayout();
        if (fullscreen) setAudio(selected);
        updateBorders();
    }

    private void applyLayout() {
        layoutPanes();
    }

    /**
     * Places each pane: 1 = full, 2 = side by side, 3-4 = quarters.
     * Full screen gives the selected pane the whole screen and shrinks the others to
     * 1 pixel behind it (hidden pages get paused by the browser engine; 1-pixel ones keep playing).
     */
    private void layoutPanes() {
        if (grid == null) return;
        int W = grid.getWidth(), H = grid.getHeight();
        if (W == 0 || H == 0) return;
        int n = frames.size();
        for (int i = 0; i < n; i++) {
            int x, y, w, h;
            if (fullscreen && n > 1) {
                boolean big = i == selected;
                x = 0;
                y = 0;
                w = big ? W : 1;
                h = big ? H : 1;
            } else if (n == 1) {
                x = 0; y = 0; w = W; h = H;
            } else if (n == 2) {
                x = i == 0 ? 0 : W / 2;
                y = 0;
                w = i == 0 ? W / 2 : W - W / 2;
                h = H;
            } else {
                int col = i % 2, row = i / 2;
                x = col == 0 ? 0 : W / 2;
                y = row == 0 ? 0 : H / 2;
                w = col == 0 ? W / 2 : W - W / 2;
                h = row == 0 ? H / 2 : H - H / 2;
            }
            FrameLayout f = frames.get(i);
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) f.getLayoutParams();
            lp.width = w;
            lp.height = h;
            lp.leftMargin = x;
            lp.topMargin = y;
            lp.gravity = android.view.Gravity.TOP | android.view.Gravity.START;
            f.setLayoutParams(lp);
        }
        if (fullscreen && selected < n) frames.get(selected).bringToFront();
    }

    /** Creates a pane (frame + WebView + label) in the grid and returns its WebView. */
    private WebView addPaneView() {
        FrameLayout f = new FrameLayout(this);
        f.setBackgroundColor(COLOR_NONE);
        WebView w = createWebView();
        f.addView(w, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        TextView label = makeLabel();
        FrameLayout.LayoutParams llp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                android.view.Gravity.TOP | android.view.Gravity.START);
        llp.setMargins(dp(14), dp(12), dp(14), 0);
        f.addView(label, llp);
        labels.add(label);
        fills.add(videoOnly);
        zooms.add(1f);
        handsOff.add(false);
        queues.add(new ArrayList<>());
        grid.addView(f, new FrameLayout.LayoutParams(0, 0));
        frames.add(f);
        webs.add(w);
        return w;
    }

    /** Adds a pane without touching the others (they keep playing). */
    private void addPane(String url) {
        if (webs.size() >= 4) return;
        if (fullscreen) fullscreen = false;
        WebView w = addPaneView();
        startUrls.add(url);
        selected = webs.size() - 1;
        layoutPanes();
        load(w, url);
        recordUrls();
        Store.recordLayout(this, currentList().toArray(new String[0]));
        updateBorders();
        showLabel(selected);
    }

    /** Closes one pane in place; the rest keep playing. */
    private void closePane(int idx) {
        if (webs.size() <= 1 || idx < 0 || idx >= webs.size()) return;
        if (navMode) setNavMode(false);
        if (pointerMode) setPointerMode(false);
        if (customView != null) exitCustom(true);
        FrameLayout f = frames.remove(idx);
        fills.remove(idx);
        zooms.remove(idx);
        handsOff.remove(idx);
        queues.remove(idx);
        WebView w = webs.remove(idx);
        labels.remove(idx);
        if (idx < startUrls.size()) startUrls.remove(idx);
        grid.removeView(f);
        f.removeView(w);
        typingIn.remove(w);
        w.destroy();
        if (audio == idx) audio = 0;
        else if (audio > idx) audio--;
        if (selected >= webs.size()) selected = webs.size() - 1;
        if (webs.size() <= 1) fullscreen = false;
        layoutPanes();
        setAudio(audio);
        recordUrls();
        updateBorders();
        showLabel(selected);
    }

    // Outline drawn on top of the selected pane (no padding, so video keeps its full size).
    // Thin while you're using the remote, fainter after a few idle seconds.
    private static final long DIM_AFTER_MS = 4000;
    private final android.os.Handler idle = new android.os.Handler(android.os.Looper.getMainLooper());
    private boolean dim = false;
    private final Runnable dimNow = () -> {
        dim = true;
        updateBorders();
    };

    /** Any input brightens the outline and restarts the idle timer. */
    private void wake() {
        idle.removeCallbacks(dimNow);
        idle.postDelayed(dimNow, DIM_AFTER_MS);
        if (dim) {
            dim = false;
            updateBorders();
        }
    }

    private void updateBorders() {
        for (int i = 0; i < frames.size(); i++) {
            int color = 0;
            if (i == selected) {
                if (pointerMode) color = COLOR_POINTER;
                else if (frames.size() > 1 && !fullscreen) color = COLOR_SELECTED;
            }
            if (color == 0) {
                frames.get(i).setForeground(null);
                continue;
            }
            boolean faint = dim && !pointerMode && !navMode;
            android.graphics.drawable.GradientDrawable d = new android.graphics.drawable.GradientDrawable();
            d.setColor(0x00000000);
            int alpha = faint ? 0x59 : 0xFF;
            d.setStroke(faint ? Math.max(1, dp(1)) : dp(2), (alpha << 24) | (color & 0x00FFFFFF));
            frames.get(i).setForeground(d);
        }
    }

    // ---------- pointer mode (click buttons, sign in, type) ----------

    private void setPointerMode(boolean on) {
        setPointerMode(on, false);
    }

    /** fromMouse: a real mouse is in use, so skip the on-screen dot and the tip. */
    private void setPointerMode(boolean on, boolean fromMouse) {
        if (on && navMode) setNavMode(false);
        boolean wasOn = pointerMode;
        pointerMode = on;
        for (WebView other : webs) {
            other.setFocusable(false);
            other.setFocusableInTouchMode(false);
        }
        WebView w = webs.get(selected);
        w.setFocusable(on);
        w.setFocusableInTouchMode(on);
        if (on) {
            w.requestFocus();
            if (fromMouse) {
                pointer.setVisibility(View.GONE);
            } else {
                int[] b = paneBounds();
                px = (b[0] + b[2]) / 2f;
                py = (b[1] + b[3]) / 2f;
                placePointer();
                pointer.setVisibility(View.VISIBLE);
            }
            if (!wasOn) {
                toast(fromMouse ? "Mouse and keyboard go to this pane. Remote Back to finish"
                        : loginMode ? "Pointer: arrows move, OK clicks, Back returns to menu"
                        : "Pointer: arrows move, OK clicks, Back returns to grid");
            }
        } else {
            pointer.setVisibility(View.GONE);
            w.clearFocus();
        }
        updateBorders();
    }

    /** A real typing keyboard (USB/Bluetooth), not the TV remote or a game controller. */
    private static boolean isRealKeyboard(KeyEvent e) {
        return QuadViewApp.isRealKeyboard(e); // a remote never counts, even if it claims to be a keyboard
    }

    /** A mouse click on a pane picks that pane and lets the mouse and keyboard work the page. */
    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        wake();
        if (ev.getActionMasked() == MotionEvent.ACTION_DOWN
                && (ev.isFromSource(InputDevice.SOURCE_MOUSE) || ev.isFromSource(InputDevice.SOURCE_TOUCHSCREEN))) {
            for (int i = 0; i < webs.size(); i++) {
                int[] b = boundsOf(i);
                if (ev.getX() >= b[0] && ev.getX() < b[2] && ev.getY() >= b[1] && ev.getY() < b[3]) {
                    if (!pointerMode || selected != i) {
                        selected = i;
                        setPointerMode(true, true);
                    } else {
                        pointer.setVisibility(View.GONE);
                    }
                    break;
                }
            }
        }
        return super.dispatchTouchEvent(ev);
    }

    private boolean pointerKey(KeyEvent e) {
        int code = e.getKeyCode();
        boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
        boolean up = e.getAction() == KeyEvent.ACTION_UP;

        // Keyboard keys (arrows, Enter, Tab, Esc, typing) go straight to the page,
        // so suggestion lists and forms work normally.
        if (code != KeyEvent.KEYCODE_BACK && isRealKeyboard(e) && (!isArrowOrOk(code) || typingActive())) {
            return super.dispatchKeyEvent(e);
        }

        switch (code) {
            case KeyEvent.KEYCODE_BACK:
            case KeyEvent.KEYCODE_MENU:
            case KeyEvent.KEYCODE_SETTINGS:
            case KeyEvent.KEYCODE_BUTTON_Y:
                if (up) {
                    if (loginMode && code == KeyEvent.KEYCODE_BACK) finish();
                    else setPointerMode(false);
                }
                return true;

            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (down) movePointer(code, e.getRepeatCount());
                return true;

            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                if (down && e.getRepeatCount() == 0) click();
                return true;
        }
        return super.dispatchKeyEvent(e); // typing etc. goes to the page
    }

    private void movePointer(int code, int repeat) {
        float step = dp(10) + Math.min(repeat, 20) * dp(3);
        int[] b = paneBounds();
        WebView w = webs.get(selected);
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_LEFT: px -= step; break;
            case KeyEvent.KEYCODE_DPAD_RIGHT: px += step; break;
            case KeyEvent.KEYCODE_DPAD_UP:
                if (py - step < b[1]) w.evaluateJavascript("window.scrollBy(0,-200)", null);
                py -= step;
                break;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (py + step > b[3]) w.evaluateJavascript("window.scrollBy(0,200)", null);
                py += step;
                break;
        }
        px = Math.max(b[0], Math.min(px, b[2]));
        py = Math.max(b[1], Math.min(py, b[3]));
        placePointer();
    }

    private void placePointer() {
        pointer.setX(px - pointer.getWidth() / 2f);
        pointer.setY(py - pointer.getHeight() / 2f);
    }

    /** Selected WebView's bounds in root coordinates: left, top, right, bottom. */
    private int[] paneBounds() {
        return boundsOf(selected);
    }

    private int[] boundsOf(int index) {
        WebView w = webs.get(index);
        int[] wl = new int[2], rl = new int[2];
        w.getLocationInWindow(wl);
        root.getLocationInWindow(rl);
        int l = wl[0] - rl[0], t = wl[1] - rl[1];
        return new int[]{l, t, l + w.getWidth(), t + w.getHeight()};
    }

    private void click() {
        WebView w = webs.get(selected);
        // You're working this page by hand: stop auto-resuming it until it navigates
        w.evaluateJavascript("window.__qv&&(window.__qv.hold=true)", null);
        int[] b = paneBounds();
        float x = px - b[0], y = py - b[1];
        long t = SystemClock.uptimeMillis();
        MotionEvent d = MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x, y, 0);
        d.setSource(InputDevice.SOURCE_TOUCHSCREEN);
        w.dispatchTouchEvent(d);
        MotionEvent u = MotionEvent.obtain(t, t + 60, MotionEvent.ACTION_UP, x, y, 0);
        u.setSource(InputDevice.SOURCE_TOUCHSCREEN);
        w.dispatchTouchEvent(u);
        d.recycle();
        u.recycle();
        pointer.pulse();
    }

    // ---------- phone remote ----------

    /** Called from the remote server thread. Returns false if no grid is open. */
    static boolean remote(JSONObject j) {
        final QuadActivity a = current;
        if (a == null) return false;
        final String action = j.optString("action");
        final int pane = j.optInt("pane", -1);
        final String url = j.has("text") ? j.optString("text", "") : j.optString("url", "").trim();
        final String title = j.optString("title", "");
        a.runOnUiThread(() -> {
            if (action.equals("queue")) {
                int t = pane >= 0 && pane < a.webs.size() ? pane : a.selected;
                a.addToQueue(t, url, title);
                a.toast("Up next for pane " + (t + 1) + ": " + (title.isEmpty() ? hostOf(url) : title));
                return;
            }
            a.handleRemote(action, pane, url);
        });
        return true;
    }

    /** Current page of each pane, for the remote's "Now playing" list. */
    static org.json.JSONArray currentUrls() {
        org.json.JSONArray arr = new org.json.JSONArray();
        QuadActivity a = current;
        if (a != null) for (String u : a.paneUrls) arr.put(u == null ? "" : u);
        return arr;
    }

    private void recordUrls() {
        String[] u = new String[webs.size()];
        String[] t = new String[webs.size()];
        for (int i = 0; i < webs.size(); i++) {
            u[i] = webs.get(i).getUrl();
            t[i] = webs.get(i).getTitle();
        }
        paneUrls = u;
        paneTitles = t;
    }

    /** Live picture of the grid for the remote's tile map. */
    static JSONObject stateJson() {
        JSONObject s = new JSONObject();
        QuadActivity a = current;
        try {
            org.json.JSONArray panes = new org.json.JSONArray();
            if (a != null) {
                String[] u = a.paneUrls, t = a.paneTitles;
                for (int i = 0; i < u.length; i++) {
                    JSONObject p = new JSONObject();
                    p.put("url", u[i] == null ? "" : u[i]);
                    p.put("title", i < t.length && t[i] != null ? t[i] : "");
                    List<JSONObject> qq = a.queueOf(i);
                    p.put("queue", qq.size());
                    if (!qq.isEmpty()) p.put("next", qq.get(0).optString("title"));
                    panes.put(p);
                }
                s.put("selected", a.selected);
                s.put("audio", a.audio);
                s.put("fullscreen", a.fullscreen);
                s.put("pointer", a.pointerMode);
            }
            s.put("panes", panes);
        } catch (Exception ignored) {
        }
        return s;
    }

    private static final String LINKS_JS =
            "(function(){var out=[],seen={};document.querySelectorAll('a[href]').forEach(function(a){"
            + "var h=a.href;if(!h||h.indexOf('http')!==0||seen[h])return;"
            + "var img=a.querySelector('img');"
            + "var t=(a.getAttribute('aria-label')||a.title||a.innerText||(img&&img.alt)||'').trim().replace(/\\s+/g,' ');"
            + "if(!t&&!img)return;seen[h]=1;"
            + "out.push({url:h,title:t.slice(0,140),img:img?(img.currentSrc||img.src||''):''});});"
            + "return JSON.stringify(out.slice(0,250));})()";

    /** Links on a pane's current page (e.g. BowlTV channels), for browsing from the phone. */
    static org.json.JSONArray pageLinks(int pane) throws Exception {
        final QuadActivity a = current;
        if (a == null) throw new Exception("Nothing is playing on the TV");
        final java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(1);
        final String[] result = new String[1];
        a.runOnUiThread(() -> {
            if (a.webs.isEmpty()) {
                done.countDown();
                return;
            }
            int p = pane >= 0 && pane < a.webs.size() ? pane : a.selected;
            a.webs.get(p).evaluateJavascript(LINKS_JS, v -> {
                result[0] = v;
                done.countDown();
            });
        });
        if (!done.await(5, java.util.concurrent.TimeUnit.SECONDS)) throw new Exception("The page didn't answer");
        if (result[0] == null) return new org.json.JSONArray();
        Object o = new org.json.JSONTokener(result[0]).nextValue();
        return o instanceof String ? new org.json.JSONArray((String) o) : new org.json.JSONArray();
    }

    // ---------- in-app pane menu (same controls as the phone remote) ----------

    private static final int REQ_BROWSE = 7;
    private LinearLayout menuPanel;
    private TextView menuHeader;
    private boolean browsing = false;

    private void openMenu() {
        if (webs.isEmpty()) return;
        if (menuPanel != null) closeMenu();
        if (pointerMode) setPointerMode(false);
        final int n = webs.size();

        menuPanel = new LinearLayout(this);
        menuPanel.setOrientation(LinearLayout.VERTICAL);
        menuPanel.setPadding(dp(28), dp(28), dp(28), dp(20));
        android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
        bg.setColor(0xF20E1115);
        bg.setCornerRadii(new float[]{dp(20), dp(20), 0, 0, 0, 0, dp(20), dp(20)});
        menuPanel.setBackground(bg);

        menuHeader = new TextView(this);
        menuHeader.setTextColor(0xFFEEF1F5);
        menuHeader.setTextSize(20);
        menuHeader.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL));
        menuPanel.addView(menuHeader);
        TextView sub = new TextView(this);
        sub.setTextColor(0xFF8B93A0);
        sub.setTextSize(13);
        sub.setPadding(0, dp(2), 0, dp(14));
        sub.setText((n > 1 ? "\u25C0 \u25B6 switch pane \u00B7 Back to close" : "Back to close")
                + "\nRemote: \u2630 menu \u00B7 \u23E9 navigate the page \u00B7 \u23EA reload \u00B7 \u23EF pause"
                + "\nKeys: 1\u20134 pane \u00B7 F full \u00B7 S sound \u00B7 Space pause \u00B7 N navigate"
                + " \u00B7 B change \u00B7 A add \u00B7 V fill \u00B7 +/\u2212 zoom \u00B7 M menu \u00B7 Esc back");
        menuPanel.addView(sub);
        updateMenuHeader();

        android.widget.ScrollView sc = new android.widget.ScrollView(this);
        LinearLayout items = new LinearLayout(this);
        menuItems = items;
        items.setOrientation(LinearLayout.VERTICAL);
        sc.addView(items);
        menuPanel.addView(sc, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        View first = menuItem(items, "Change what's playing\u2026", "Search history, YouTube, sources or a link", () -> openBrowse(selected));
        if (n < 4) menuItem(items, "Add a pane\u2026", "Becomes pane " + (n + 1), () -> openBrowse(n));
        if (n > 1) menuItem(items, "Sound from this pane", null, () -> { setAudio(selected); closeMenu(); showLabel(selected); });
        if (n > 1) menuItem(items, fullscreen ? "Back to grid" : "Full screen", null, () -> { closeMenu(); toggleFullscreen(); });
        menuItem(items, "Pause / play", null, () -> { inject(webs.get(selected), "window.__qv.toggle();"); closeMenu(); });
        final List<JSONObject> q = queueOf(selected);
        menuItem(items, "Add to Up next\u2026", q.isEmpty() ? "Queue videos to play when this one ends"
                : q.size() + " queued \u00B7 next: " + q.get(0).optString("title"), () -> openBrowse(selected, true));
        if (!q.isEmpty()) {
            menuItem(items, "Play next now", q.get(0).optString("title"), () -> { closeMenu(); playNext(selected, false); });
            menuItem(items, "Clear Up next (" + q.size() + ")", null, () -> { q.clear(); closeMenu(); toast("Queue cleared"); });
        }
        boolean filled = selected < fills.size() && fills.get(selected);
        menuItem(items, filled ? "Show the whole page" : "Fill pane with the video",
                filled ? null : "For players whose full-screen button doesn't work", () -> { closeMenu(); toggleFill(selected); });
        final boolean off = selected < handsOff.size() && handsOff.get(selected);
        menuItem(items, off ? "QuadView keeps it playing" : "Let the site control playback",
                off ? "Turn auto-resume back on" : "If a video keeps pausing and resuming, try this", () -> {
                    handsOff.set(selected, !off);
                    inject(webs.get(selected), null);
                    closeMenu();
                    toast(!off ? "Pane " + (selected + 1) + ": the site controls playback" : "Pane " + (selected + 1) + ": QuadView keeps it playing");
                });
        menuItem(items, "Zoom in", null, () -> zoom(selected, 1));
        menuItem(items, "Zoom out", null, () -> zoom(selected, -1));
        if (selected < zooms.size() && zooms.get(selected) != 1f) {
            menuItem(items, "Reset zoom (" + Math.round(zooms.get(selected) * 100) + "%)", null, () -> { closeMenu(); zoom(selected, 0); });
        }
        menuItem(items, "Reload", null, () -> { webs.get(selected).reload(); closeMenu(); });
        menuItem(items, "Navigate the page", "Arrows jump between links, OK opens", () -> { closeMenu(); setNavMode(true); });
        menuItem(items, "Pointer", "Click anywhere (video players, odd pages)", () -> { closeMenu(); setPointerMode(true); });
        menuItem(items, "Save this layout\u2026", null, () -> { closeMenu(); saveDialog(); });
        if (n > 1) menuItem(items, "Close this pane", null, () -> { closeMenu(); closePane(selected); });
        menuItem(items, "Exit to home", null, this::finish);

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(dp(420), ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.Gravity.END);
        root.addView(menuPanel, lp);
        menuPanel.setTranslationX(dp(40));
        menuPanel.setAlpha(0f);
        menuPanel.animate().translationX(0).alpha(1f).setDuration(160).start();
        first.requestFocus();
    }

    private void updateMenuHeader() {
        if (menuHeader == null) return;
        String t = selected < paneTitles.length && paneTitles[selected] != null && !paneTitles[selected].isEmpty()
                ? paneTitles[selected] : hostOf(selected < paneUrls.length ? paneUrls[selected] : null);
        menuHeader.setText("Pane " + (selected + 1) + (selected == audio && webs.size() > 1 ? "  \uD83D\uDD0A" : "")
                + (t == null || t.isEmpty() ? "" : "  \u00B7  " + t));
        menuHeader.setSingleLine(true);
        menuHeader.setEllipsize(android.text.TextUtils.TruncateAt.END);
    }

    private View menuItem(LinearLayout parent, String label, String hint, final Runnable action) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setFocusable(true);
        row.setClickable(true);
        row.setPadding(dp(16), dp(12), dp(16), dp(12));
        android.graphics.drawable.StateListDrawable st = new android.graphics.drawable.StateListDrawable();
        android.graphics.drawable.GradientDrawable on = new android.graphics.drawable.GradientDrawable();
        on.setColor(0xFFEEF1F5);
        on.setCornerRadius(dp(12));
        st.addState(new int[]{android.R.attr.state_focused}, on);
        st.addState(new int[]{}, new android.graphics.drawable.ColorDrawable(0x00000000));
        row.setBackground(st);
        final TextView t = new TextView(this);
        t.setText(label);
        t.setTextSize(17);
        t.setTextColor(0xFFEEF1F5);
        row.addView(t);
        final TextView h = hint == null ? null : new TextView(this);
        if (h != null) {
            h.setText(hint);
            h.setTextSize(12);
            h.setTextColor(0xFF8B93A0);
            row.addView(h);
        }
        row.setOnFocusChangeListener((v, has) -> {
            t.setTextColor(has ? 0xFF0B0D10 : 0xFFEEF1F5);
            if (h != null) h.setTextColor(has ? 0xFF3A414C : 0xFF8B93A0);
        });
        row.setOnClickListener(v -> action.run());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(2);
        parent.addView(row, lp);
        return row;
    }

    private LinearLayout menuItems;

    private void closeMenu() {
        if (menuPanel == null) return;
        root.removeView(menuPanel);
        menuPanel = null;
        menuHeader = null;
    }

    private boolean menuKey(KeyEvent e) {
        int code = e.getKeyCode();
        boolean up = e.getAction() == KeyEvent.ACTION_UP;
        boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
        switch (code) {
            case KeyEvent.KEYCODE_BACK:
            case KeyEvent.KEYCODE_MENU:
            case KeyEvent.KEYCODE_SETTINGS:
            case KeyEvent.KEYCODE_BUTTON_Y:
                if (up) closeMenu();
                return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (down && webs.size() > 1) {
                    int dir = code == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1;
                    selected = (selected + dir + webs.size()) % webs.size();
                    if (fullscreen) {
                        applyLayout();
                        setAudio(selected);
                    }
                    updateBorders();
                    updateMenuHeader();
                    // rebuild so pane-specific items (zoom, queue) match the new pane
                    final int keep = menuFocusIndex();
                    openMenu();
                    focusMenuIndex(keep);
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN:
                // wrap around: past the bottom goes to the top and vice versa
                if (down && menuItems != null && menuItems.getChildCount() > 0) {
                    int idx = menuFocusIndex(), n = menuItems.getChildCount();
                    if (code == KeyEvent.KEYCODE_DPAD_DOWN && idx == n - 1) { focusMenuIndex(0); return true; }
                    if (code == KeyEvent.KEYCODE_DPAD_UP && idx == 0) { focusMenuIndex(n - 1); return true; }
                }
                break;
        }
        return super.dispatchKeyEvent(e);
    }

    private int menuFocusIndex() {
        if (menuItems == null) return 0;
        View f = getCurrentFocus();
        for (int i = 0; i < menuItems.getChildCount(); i++) if (menuItems.getChildAt(i) == f) return i;
        return 0;
    }

    private void focusMenuIndex(int i) {
        if (menuItems == null || menuItems.getChildCount() == 0) return;
        menuItems.getChildAt(Math.max(0, Math.min(i, menuItems.getChildCount() - 1))).requestFocus();
    }

    private void openBrowse(int pane) {
        openBrowse(pane, false);
    }

    private void openBrowse(int pane, boolean queue) {
        closeMenu();
        browsing = true;
        Intent i = new Intent(this, BrowseActivity.class);
        i.putExtra("pane", pane);
        i.putExtra("paneCount", webs.size());
        i.putExtra("queue", queue);
        startActivityForResult(i, REQ_BROWSE);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_BROWSE) return;
        browsing = false;
        if (resultCode == RESULT_OK && data != null) {
            String[] qUrls = data.getStringArrayExtra("queueUrls");
            if (qUrls != null) {
                String[] qTitles = data.getStringArrayExtra("queueTitles");
                int qp = data.getIntExtra("pane", selected);
                for (int k = 0; k < qUrls.length; k++) addToQueue(qp, qUrls[k], qTitles != null && k < qTitles.length ? qTitles[k] : null);
                toast(qUrls.length + " added to Up next for pane " + (qp + 1));
                return;
            }
            String url = data.getStringExtra("url");
            int pane = data.getIntExtra("pane", selected);
            if (url != null && !url.isEmpty()) {
                handleRemote("load", pane, url);
                // Site pages (quick links, home pages) open ready to click around in
                if (data.getBooleanExtra("nav", false)) root.postDelayed(() -> setNavMode(true), 300);
            }
        }
    }

    /** Current link of every pane (falls back to the launch link while a page loads). */
    private List<String> currentList() {
        String[] cur = paneUrls;
        List<String> out = new ArrayList<>();
        for (int i = 0; i < webs.size(); i++) {
            String u = i < cur.length && cur[i] != null ? cur[i] : (i < startUrls.size() ? startUrls.get(i) : "about:blank");
            out.add(u);
        }
        return out;
    }

    private void saveDialog() {
        final android.widget.EditText name = new android.widget.EditText(this);
        name.setShowSoftInputOnFocus(!QuadViewApp.lastKeyboard);
        name.setSingleLine(true);
        name.setHint("Name, e.g. PBA Sunday");
        new android.app.AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Save this layout")
                .setView(name)
                .setPositiveButton("Save", (d, w) -> {
                    String n = name.getText().toString().trim();
                    if (n.isEmpty()) return;
                    try {
                        JSONObject p = new JSONObject();
                        p.put("name", n);
                        org.json.JSONArray panes = new org.json.JSONArray();
                        for (String u : currentList()) panes.put(u);
                        p.put("panes", panes);
                        p.put("audio", audio);
                        p.put("desktopMode", desktop);
                        p.put("videoOnly", videoOnly);
                        Store.saveLocal(this, p);
                        toast("Saved \u201C" + n + "\u201D");
                    } catch (Exception ex) {
                        toast("Couldn't save: " + ex.getMessage());
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    // ---------- keyboard helpers ----------

    private static KeyEvent asBack(KeyEvent e) {
        return new KeyEvent(e.getDownTime(), e.getEventTime(), e.getAction(), KeyEvent.KEYCODE_BACK,
                e.getRepeatCount(), e.getMetaState(), e.getDeviceId(), e.getScanCode(), e.getFlags(), e.getSource());
    }

    private static boolean isArrowOrOk(int code) {
        return code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT
                || code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN
                || code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER
                || code == KeyEvent.KEYCODE_NUMPAD_ENTER;
    }

    // ---------- a site's own full-screen player ----------

    private View customView;
    private WebChromeClient.CustomViewCallback customCb;
    private FrameLayout customFrame;
    private boolean customEnteredFull = false;

    private void showCustom(WebView w, View v, WebChromeClient.CustomViewCallback cb) {
        int idx = webs.indexOf(w);
        if (customView != null || idx < 0) {
            cb.onCustomViewHidden();
            return;
        }
        if (navMode) setNavMode(false);
        if (pointerMode) setPointerMode(false);
        closeMenu();
        selected = idx;
        customEnteredFull = !fullscreen && webs.size() > 1;
        if (customEnteredFull) {
            fullscreen = true;
            layoutPanes();
        }
        setAudio(idx);
        customView = v;
        customCb = cb;
        customFrame = frames.get(idx);
        v.setBackgroundColor(Color.BLACK);
        customFrame.addView(v, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        updateBorders();
        toast("Full screen \u00B7 Back to return");
    }

    private void exitCustom(boolean tellPage) {
        if (customView == null) return;
        if (customFrame != null) customFrame.removeView(customView);
        customView = null;
        customFrame = null;
        WebChromeClient.CustomViewCallback cb = customCb;
        customCb = null;
        if (tellPage && cb != null) cb.onCustomViewHidden();
        if (customEnteredFull) {
            fullscreen = false;
            customEnteredFull = false;
            layoutPanes();
        }
        updateBorders();
    }

    private boolean customKey(KeyEvent e) {
        boolean up = e.getAction() == KeyEvent.ACTION_UP;
        switch (e.getKeyCode()) {
            case KeyEvent.KEYCODE_BACK:
                if (up) exitCustom(true);
                return true;
            case KeyEvent.KEYCODE_SPACE:
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
            case KeyEvent.KEYCODE_MEDIA_PLAY:
            case KeyEvent.KEYCODE_MEDIA_PAUSE:
                if (up) inject(webs.get(selected), "window.__qv.toggle();");
                return true;
            case KeyEvent.KEYCODE_VOLUME_UP:
            case KeyEvent.KEYCODE_VOLUME_DOWN:
            case KeyEvent.KEYCODE_VOLUME_MUTE:
                return super.dispatchKeyEvent(e);
        }
        return true;
    }

    // ---------- fill pane and zoom (for sites whose full-screen button doesn't work) ----------

    private void toggleFill(int i) {
        if (i < 0 || i >= fills.size()) return;
        boolean on = !fills.get(i);
        fills.set(i, on);
        inject(webs.get(i), null);
        toast(on ? "Video fills the pane (V again to undo)" : "Normal page view");
    }

    /** dir: 1 = zoom in, -1 = zoom out, 0 = reset. */
    private void zoom(int i, int dir) {
        if (i < 0 || i >= zooms.size()) return;
        float z = zooms.get(i);
        z = dir > 0 ? Math.min(3f, z * 1.15f) : dir < 0 ? Math.max(0.5f, z / 1.15f) : 1f;
        z = Math.round(z * 100f) / 100f;
        zooms.set(i, z);
        inject(webs.get(i), null);
        toast("Zoom " + Math.round(z * 100) + "%");
    }

    // ---------- page navigation mode (arrows jump between links) ----------

    private boolean navMode = false;
    private boolean hudFocus = false;
    private int hudIndex = 0;
    private LinearLayout navHud;
    private final List<TextView> hudItems = new ArrayList<>();
    private static String navJs;
    private static final String[] HUD = {"\u25C0  Back", "\u25B6", "\u21BB", "\u2302  Home", "Pointer", "\u2713  Done"};

    private void navCall(String call, android.webkit.ValueCallback<String> cb) {
        if (webs.isEmpty()) return;
        if (navJs == null) navJs = Store.readAsset(this, "nav.js");
        webs.get(selected).evaluateJavascript(navJs + ";" + call, cb);
    }

    private void setNavMode(boolean on) {
        if (on) {
            if (pointerMode) setPointerMode(false);
            closeMenu();
            navMode = true;
            hudFocus = false;
            showHud();
            navCall("__qvNav.move('start')", null);
        } else {
            navMode = false;
            navCall("window.__qvNav&&__qvNav.stop()", null);
            hideHud();
            WebView w = webs.get(selected);
            w.setFocusable(false);
            w.setFocusableInTouchMode(false);
        }
        updateBorders();
    }

    private void showHud() {
        hideHud();
        navHud = new LinearLayout(this);
        navHud.setOrientation(LinearLayout.HORIZONTAL);
        navHud.setGravity(android.view.Gravity.CENTER_VERTICAL);
        navHud.setPadding(dp(14), dp(6), dp(6), dp(6));
        android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
        bg.setColor(0xD90E1115);
        bg.setCornerRadius(dp(22));
        navHud.setBackground(bg);
        TextView hint = new TextView(this);
        hint.setText("Arrows jump \u00B7 OK opens \u00B7 Menu: toolbar");
        hint.setTextColor(0xFF8B93A0);
        hint.setTextSize(12);
        hint.setPadding(0, 0, dp(10), 0);
        navHud.addView(hint);
        hudItems.clear();
        for (String label : HUD) {
            TextView t = new TextView(this);
            t.setText(label);
            t.setTextSize(13);
            t.setPadding(dp(12), dp(6), dp(12), dp(6));
            navHud.addView(t);
            hudItems.add(t);
        }
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, android.view.Gravity.BOTTOM | android.view.Gravity.CENTER_HORIZONTAL);
        lp.bottomMargin = dp(14);
        frames.get(selected).addView(navHud, lp);
        renderHud();
    }

    private void hideHud() {
        if (navHud != null && navHud.getParent() instanceof ViewGroup) ((ViewGroup) navHud.getParent()).removeView(navHud);
        navHud = null;
    }

    private void renderHud() {
        for (int i = 0; i < hudItems.size(); i++) {
            TextView t = hudItems.get(i);
            boolean on = hudFocus && i == hudIndex;
            android.graphics.drawable.GradientDrawable d = new android.graphics.drawable.GradientDrawable();
            d.setColor(on ? 0xFFEEF1F5 : 0x00000000);
            d.setCornerRadius(dp(16));
            t.setBackground(d);
            t.setTextColor(on ? 0xFF0B0D10 : 0xFFEEF1F5);
        }
        if (navHud != null) navHud.setAlpha(hudFocus ? 1f : 0.85f);
    }

    private void runHud(int i) {
        WebView w = webs.get(selected);
        switch (i) {
            case 0:
                if (w.canGoBack()) w.goBack(); else toast("No earlier page");
                break;
            case 1:
                if (w.canGoForward()) w.goForward();
                break;
            case 2:
                w.reload();
                break;
            case 3:
                if (selected < startUrls.size()) load(w, startUrls.get(selected));
                break;
            case 4:
                setNavMode(false);
                setPointerMode(true);
                return;
            case 5:
                setNavMode(false);
                return;
        }
        hudFocus = false;
        renderHud();
    }

    private boolean navKey(KeyEvent e) {
        int code = e.getKeyCode();
        boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
        boolean up = e.getAction() == KeyEvent.ACTION_UP;
        boolean arrowOrOk = code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT
                || code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN
                || code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER
                || code == KeyEvent.KEYCODE_NUMPAD_ENTER;
        // A real keyboard types into the page (e.g. after opening a search box)
        if (isRealKeyboard(e) && !arrowOrOk && code != KeyEvent.KEYCODE_BACK) return super.dispatchKeyEvent(e);
        if (typingActive() && arrowOrOk && isRealKeyboard(e)) return super.dispatchKeyEvent(e);
        if (typingActive() && code == KeyEvent.KEYCODE_BACK) {
            if (up) {
                webs.get(selected).evaluateJavascript("document.activeElement&&document.activeElement.blur()", null);
                typingIn.remove(webs.get(selected));
            }
            return true;
        }

        switch (code) {
            case KeyEvent.KEYCODE_BACK:
                if (up) {
                    if (hudFocus) {
                        hudFocus = false;
                        renderHud();
                    } else {
                        setNavMode(false);
                    }
                }
                return true;
            case KeyEvent.KEYCODE_MENU:
            case KeyEvent.KEYCODE_SETTINGS:
            case KeyEvent.KEYCODE_BUTTON_Y:
                if (up) {
                    hudFocus = !hudFocus;
                    renderHud();
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (down) {
                    if (hudFocus) {
                        if (code == KeyEvent.KEYCODE_DPAD_LEFT) hudIndex = Math.max(0, hudIndex - 1);
                        else if (code == KeyEvent.KEYCODE_DPAD_RIGHT) hudIndex = Math.min(HUD.length - 1, hudIndex + 1);
                        else hudFocus = false;
                        renderHud();
                    } else {
                        String dir = code == KeyEvent.KEYCODE_DPAD_LEFT ? "left" : code == KeyEvent.KEYCODE_DPAD_RIGHT
                                ? "right" : code == KeyEvent.KEYCODE_DPAD_UP ? "up" : "down";
                        navCall("__qvNav.move('" + dir + "')", null);
                    }
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                if (up) {
                    if (hudFocus) {
                        runHud(hudIndex);
                    } else {
                        navCall("__qvNav.click()", v -> {
                            if (v != null && v.contains("input")) typeIntoPage();
                        });
                    }
                }
                return true;
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
            case KeyEvent.KEYCODE_MEDIA_PLAY:
            case KeyEvent.KEYCODE_MEDIA_PAUSE:
                if (up) inject(webs.get(selected), "window.__qv.toggle();");
                return true;
            case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:
                if (up) setNavMode(false);
                return true;
        }
        return super.dispatchKeyEvent(e);
    }

    /** A text box on the page was opened: bring up the TV keyboard for it. */
    private void typeIntoPage() {
        final WebView w = webs.get(selected);
        w.setFocusable(true);
        w.setFocusableInTouchMode(true);
        w.requestFocus();
        w.postDelayed(() -> {
            android.view.inputmethod.InputMethodManager imm =
                    (android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            if (imm != null && !QuadViewApp.lastKeyboard && !imm.showSoftInput(w, 0)) {
                imm.toggleSoftInput(android.view.inputmethod.InputMethodManager.SHOW_FORCED, 0); // remote: on-screen keyboard
            }
        }, 150);
    }

    // ---------- pane labels ----------

    private final Runnable hideLabels = () -> {
        for (android.widget.TextView l : labels) l.animate().alpha(0f).setDuration(250).start();
    };

    private android.widget.TextView makeLabel() {
        android.widget.TextView l = new android.widget.TextView(this);
        l.setTextColor(0xFFFFFFFF);
        l.setTextSize(13);
        l.setSingleLine(true);
        l.setEllipsize(android.text.TextUtils.TruncateAt.END);
        l.setMaxWidth(dp(360));
        l.setPadding(dp(10), dp(5), dp(12), dp(5));
        android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
        bg.setColor(0xCC111418);
        bg.setCornerRadius(dp(14));
        l.setBackground(bg);
        l.setAlpha(0f);
        return l;
    }

    /** Briefly shows "2 · title" (and a speaker if it has the sound) on a pane. */
    private void showLabel(int i) {
        if (i < 0 || i >= labels.size() || webs.size() <= 1) return;
        String t = i < paneTitles.length && paneTitles[i] != null && !paneTitles[i].isEmpty()
                ? paneTitles[i] : hostOf(i < paneUrls.length ? paneUrls[i] : null);
        android.widget.TextView l = labels.get(i);
        l.setText((i + 1) + "  \u00B7  " + (i == audio ? "\uD83D\uDD0A  " : "") + t);
        for (int k = 0; k < labels.size(); k++) if (k != i) labels.get(k).setAlpha(0f);
        l.animate().cancel();
        l.setAlpha(1f);
        idle.removeCallbacks(hideLabels);
        idle.postDelayed(hideLabels, 2500);
    }

    private static String hostOf(String url) {
        if (url == null) return "";
        try {
            String h = android.net.Uri.parse(url).getHost();
            return h == null ? url : h.replaceFirst("^www\\.", "");
        } catch (Exception e) {
            return url;
        }
    }

    private void handleRemote(String action, int pane, String url) {
        wake();
        if (action.equals("load")) {
            if (pane < 0) pane = selected; // no pane given: the selected one
            if (url.isEmpty() || pane > 3) return;
            if (pane < webs.size()) {
                load(webs.get(pane), url);
                if (pane < startUrls.size()) startUrls.set(pane, url);
                selected = pane;
                updateBorders();
            } else {
                addPane(url); // others keep playing
            }
            return;
        }
        if (webs.isEmpty() || isFinishing()) return;
        boolean valid = pane >= 0 && pane < webs.size();
        int target = valid ? pane : selected;
        switch (action) {
            case "select":
                selected = target;
                if (fullscreen) {
                    applyLayout();
                    setAudio(target);
                }
                break;
            case "sound":
                selected = target;
                if (fullscreen) applyLayout();
                setAudio(target);
                break;
            case "full":
                selected = target;
                if (!fullscreen && webs.size() > 1) {
                    toggleFullscreen();
                } else {
                    applyLayout();
                    setAudio(target);
                }
                break;
            case "grid":
                if (fullscreen) toggleFullscreen();
                break;
            case "pause":
                inject(webs.get(target), "window.__qv.toggle();");
                break;
            case "reload":
                webs.get(target).reload();
                break;
            case "type":
            case "clear":
            case "key": {
                // Typing from the phone into the page's current field (e.g. sign-in)
                WebView w = webs.get(target);
                w.setFocusable(true);
                w.setFocusableInTouchMode(true);
                w.requestFocus();
                if (action.equals("type")) {
                    w.evaluateJavascript("(function(t){var e=document.activeElement;if(!e)return;"
                            + "if(document.execCommand&&document.execCommand('insertText',false,t))return;"
                            + "if('value' in e){e.value+=t;e.dispatchEvent(new Event('input',{bubbles:true}));}})("
                            + JSONObject.quote(url) + ")", null);
                } else if (action.equals("clear")) {
                    w.evaluateJavascript("(function(){var e=document.activeElement;if(!e||!('value' in e))return;"
                            + "e.select&&e.select();if(!(document.execCommand&&document.execCommand('delete'))){"
                            + "e.value='';}e.dispatchEvent(new Event('input',{bubbles:true}));})()", null);
                } else {
                    int k = keyCodeFor(url);
                    if (k != 0) {
                        w.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, k));
                        w.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, k));
                    }
                }
                break;
            }
            case "next":
                playNext(target, false);
                break;
            case "clearqueue":
                queueOf(target).clear();
                break;
            case "fill":
                toggleFill(target);
                break;
            case "zoomin":
                zoom(target, 1);
                break;
            case "zoomout":
                zoom(target, -1);
                break;
            case "zoomreset":
                zoom(target, 0);
                break;
            case "close":
                finish();
                return;
        }
        updateBorders();
        showLabel(selected);
    }

    private static int keyCodeFor(String name) {
        switch (name) {
            case "enter": return KeyEvent.KEYCODE_ENTER;
            case "tab": return KeyEvent.KEYCODE_TAB;
            case "up": return KeyEvent.KEYCODE_DPAD_UP;
            case "down": return KeyEvent.KEYCODE_DPAD_DOWN;
            case "left": return KeyEvent.KEYCODE_DPAD_LEFT;
            case "right": return KeyEvent.KEYCODE_DPAD_RIGHT;
            case "backspace": return KeyEvent.KEYCODE_DEL;
            case "escape": return KeyEvent.KEYCODE_ESCAPE;
            default: return 0;
        }
    }

    // ---------- lifecycle ----------

    @Override
    protected void onPause() {
        super.onPause();
        QuadViewApp.visible--;
        CookieManager.getInstance().flush(); // keep the sign-in
        // While the Browse panel is open on top, keep every pane playing
        if (!browsing) for (WebView w : webs) w.onPause();
    }

    @Override
    protected void onResume() {
        super.onResume();
        browsing = false;
        QuadViewApp.visible++;
        for (WebView w : webs) w.onResume();
    }

    @Override
    protected void onDestroy() {
        if (current == this) current = null;
        idle.removeCallbacks(dimNow);
        for (WebView w : webs) {
            ViewGroup parent = (ViewGroup) w.getParent();
            if (parent != null) parent.removeView(w);
            w.destroy();
        }
        webs.clear();
        super.onDestroy();
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    /** The on-screen pointer dot. */
    private static class PointerView extends View {
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
        private boolean flash = false;

        PointerView(Context c) {
            super(c);
            fill.setColor(0xE6FFFFFF);
            ring.setColor(0xFF000000);
            ring.setStyle(Paint.Style.STROKE);
            ring.setStrokeWidth(4f);
        }

        void pulse() {
            flash = true;
            invalidate();
            postDelayed(() -> { flash = false; invalidate(); }, 150);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float r = Math.min(getWidth(), getHeight()) / 2f - 3f;
            fill.setColor(flash ? 0xFFFF9F1A : 0xE6FFFFFF);
            canvas.drawCircle(getWidth() / 2f, getHeight() / 2f, r, fill);
            canvas.drawCircle(getWidth() / 2f, getHeight() / 2f, r, ring);
        }
    }
}
