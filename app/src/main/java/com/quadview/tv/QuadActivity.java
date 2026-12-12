package com.quadview.tv;

import android.app.Activity;
import android.content.Context;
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

    /** Injected into every page: mutes/unmutes, nudges autoplay, optional video-only view. */
    private static final String SCRIPT =
            "(function(){if(window.__qv)return;"
            + "var q=window.__qv={muted:true,videoOnly:false,autoUntil:Date.now()+30000};"
            + "function big(){var b=null,a=0;document.querySelectorAll('video').forEach(function(v){"
            + "var r=v.getBoundingClientRect(),s=r.width*r.height;if(s>a){a=s;b=v;}});return b;}"
            + "q.big=big;"
            + "q.apply=function(){document.querySelectorAll('video,audio').forEach(function(v){"
            + "v.muted=q.muted;if(!q.muted)v.volume=1;"
            + "if(v.paused&&Date.now()<q.autoUntil&&v.readyState>=2){var p=v.play();if(p&&p.catch)p.catch(function(){});}});"
            + "if(q.videoOnly){var v=big();if(v&&!v.__qvFull){v.__qvFull=true;var s=v.style;"
            + "s.setProperty('position','fixed','important');s.setProperty('top','0','important');"
            + "s.setProperty('left','0','important');s.setProperty('width','100vw','important');"
            + "s.setProperty('height','100vh','important');s.setProperty('z-index','2147483647','important');"
            + "s.setProperty('background','#000','important');s.setProperty('object-fit','contain','important');"
            + "document.documentElement.style.overflow='hidden';}}};"
            + "q.toggle=function(){q.autoUntil=0;var v=big();if(v){if(v.paused){v.play();}else{v.pause();}}};"
            + "setInterval(function(){q.apply();},1500);})();";

    /** The grid currently on screen, for the phone remote. */
    static volatile QuadActivity current;

    private static final Pattern YOUTUBE = Pattern.compile(
            "(?:youtube\\.com/(?:watch\\?(?:.*&)?v=|live/|shorts/)|youtu\\.be/)([A-Za-z0-9_-]{11})");

    private final List<FrameLayout> frames = new ArrayList<>();
    private final List<WebView> webs = new ArrayList<>();
    private final List<LinearLayout> rows = new ArrayList<>();
    private final List<View> fillers = new ArrayList<>();

    private FrameLayout root;
    private PointerView pointer;
    private int cols = 1;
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

        LinearLayout grid = new LinearLayout(this);
        grid.setOrientation(LinearLayout.VERTICAL);

        cols = n == 1 ? 1 : 2;
        int rowCount = n <= 2 ? 1 : 2;
        int idx = 0;
        for (int r = 0; r < rowCount; r++) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            for (int c = 0; c < cols; c++) {
                LinearLayout.LayoutParams cell =
                        new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
                if (idx < n) {
                    FrameLayout f = new FrameLayout(this);
                    int pad = dp(3);
                    f.setPadding(pad, pad, pad, pad);
                    f.setBackgroundColor(COLOR_NONE);
                    WebView w = createWebView();
                    f.addView(w, new FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                    row.addView(f, cell);
                    frames.add(f);
                    webs.add(w);
                } else {
                    View filler = new View(this);
                    row.addView(filler, cell);
                    fillers.add(filler);
                }
                idx++;
            }
            grid.addView(row, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
            rows.add(row);
        }

        root.addView(grid, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        pointer = new PointerView(this);
        pointer.setVisibility(View.GONE);
        root.addView(pointer, new FrameLayout.LayoutParams(dp(26), dp(26)));

        setContentView(root);

        current = this;
        for (int i = 0; i < n; i++) load(webs.get(i), urls[i]);
        updateBorders();
        if (loginMode) root.post(() -> setPointerMode(true));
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

        w.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return false; // keep every link inside its pane
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                inject(view, null);
            }
        });

        w.setWebChromeClient(new WebChromeClient() {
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
        String js = SCRIPT
                + "window.__qv.muted=" + muted + ";"
                + "window.__qv.videoOnly=" + videoOnly + ";"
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
                    toast("Sound: pane " + (selected + 1));
                }
                return true;

            case KeyEvent.KEYCODE_MENU:
            case KeyEvent.KEYCODE_SETTINGS:
            case KeyEvent.KEYCODE_BUTTON_Y:
                if (up) setPointerMode(true);
                return true;

            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
            case KeyEvent.KEYCODE_MEDIA_PLAY:
            case KeyEvent.KEYCODE_MEDIA_PAUSE:
                if (up) inject(webs.get(selected), "window.__qv.toggle();");
                return true;

            case KeyEvent.KEYCODE_MEDIA_REWIND:
            case KeyEvent.KEYCODE_R:
                if (up) webs.get(selected).reload();
                return true;

            case KeyEvent.KEYCODE_BACK:
                if (up) {
                    if (fullscreen) toggleFullscreen();
                    else finish();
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
            int col = selected % cols, row = selected / cols;
            if (code == KeyEvent.KEYCODE_DPAD_LEFT) col--;
            if (code == KeyEvent.KEYCODE_DPAD_RIGHT) col++;
            if (code == KeyEvent.KEYCODE_DPAD_UP) row--;
            if (code == KeyEvent.KEYCODE_DPAD_DOWN) row++;
            col = Math.max(0, Math.min(col, cols - 1));
            row = Math.max(0, Math.min(row, rows.size() - 1));
            int idx = row * cols + col;
            if (idx < n) selected = idx;
        }
        updateBorders();
    }

    private void toggleFullscreen() {
        if (webs.size() <= 1) return;
        fullscreen = !fullscreen;
        applyLayout();
        if (fullscreen) setAudio(selected);
        updateBorders();
    }

    private void applyLayout() {
        for (int i = 0; i < frames.size(); i++) {
            frames.get(i).setVisibility(!fullscreen || i == selected ? View.VISIBLE : View.GONE);
        }
        for (View f : fillers) f.setVisibility(fullscreen ? View.GONE : View.VISIBLE);
        for (LinearLayout row : rows) {
            boolean any = false;
            for (int c = 0; c < row.getChildCount(); c++) {
                if (row.getChildAt(c).getVisibility() == View.VISIBLE) any = true;
            }
            row.setVisibility(any ? View.VISIBLE : View.GONE);
        }
    }

    private void updateBorders() {
        for (int i = 0; i < frames.size(); i++) {
            int color = COLOR_NONE;
            if (i == selected) {
                if (pointerMode) color = COLOR_POINTER;
                else if (frames.size() > 1 && !fullscreen) color = COLOR_SELECTED;
            }
            frames.get(i).setBackgroundColor(color);
        }
    }

    // ---------- pointer mode (click buttons, sign in, type) ----------

    private void setPointerMode(boolean on) {
        pointerMode = on;
        WebView w = webs.get(selected);
        w.setFocusable(on);
        w.setFocusableInTouchMode(on);
        if (on) {
            w.requestFocus();
            int[] b = paneBounds();
            px = (b[0] + b[2]) / 2f;
            py = (b[1] + b[3]) / 2f;
            placePointer();
            pointer.setVisibility(View.VISIBLE);
            toast(loginMode ? "Pointer: arrows move, OK clicks, Back returns to menu"
                    : "Pointer: arrows move, OK clicks, Back returns to grid");
        } else {
            pointer.setVisibility(View.GONE);
            w.clearFocus();
        }
        updateBorders();
    }

    private boolean pointerKey(KeyEvent e) {
        int code = e.getKeyCode();
        boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
        boolean up = e.getAction() == KeyEvent.ACTION_UP;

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
        WebView w = webs.get(selected);
        int[] wl = new int[2], rl = new int[2];
        w.getLocationInWindow(wl);
        root.getLocationInWindow(rl);
        int l = wl[0] - rl[0], t = wl[1] - rl[1];
        return new int[]{l, t, l + w.getWidth(), t + w.getHeight()};
    }

    private void click() {
        WebView w = webs.get(selected);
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
        a.runOnUiThread(() -> a.handleRemote(action, pane));
        return true;
    }

    private void handleRemote(String action, int pane) {
        if (webs.isEmpty() || isFinishing()) return;
        boolean valid = pane >= 0 && pane < webs.size();
        int target = valid ? pane : selected;
        switch (action) {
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
            case "close":
                finish();
                return;
        }
        updateBorders();
    }

    // ---------- lifecycle ----------

    @Override
    protected void onPause() {
        super.onPause();
        QuadViewApp.visible--;
        CookieManager.getInstance().flush(); // keep the sign-in
        for (WebView w : webs) w.onPause();
    }

    @Override
    protected void onResume() {
        super.onResume();
        QuadViewApp.visible++;
        for (WebView w : webs) w.onResume();
    }

    @Override
    protected void onDestroy() {
        if (current == this) current = null;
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
