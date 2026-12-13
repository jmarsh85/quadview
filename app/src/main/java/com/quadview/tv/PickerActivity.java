package com.quadview.tv;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URL;

/** Home screen: presets from GitHub, presets saved from the phone, and the remote address. */
public class PickerActivity extends Activity {

    static volatile PickerActivity current;

    private LinearLayout list;
    private TextView status;
    private TextView remote;
    private String source = "built-in";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        current = this;

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(0xFF101418);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(48), dp(32), dp(48), dp(32));

        TextView title = new TextView(this);
        title.setText("QuadView");
        title.setTextSize(32);
        title.setTextColor(0xFFFFFFFF);

        remote = new TextView(this);
        remote.setTextSize(18);
        remote.setTextColor(0xFF2E9BFF);
        remote.setPadding(0, dp(6), 0, 0);

        status = new TextView(this);
        status.setTextSize(14);
        status.setTextColor(0xFF9AA4AE);
        status.setPadding(0, dp(4), 0, dp(8));

        TextView help = new TextView(this);
        help.setText("In the grid: arrows pick a pane · OK = sound to that pane · hold OK = full screen · "
                + "Menu = pointer mode (click, sign in) · Play/Pause = pause pane · Back = exit");
        help.setTextSize(13);
        help.setTextColor(0xFF6E7781);
        help.setPadding(0, 0, 0, dp(8));

        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);

        root.addView(title);
        root.addView(remote);
        root.addView(status);
        root.addView(help);
        root.addView(list);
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
        remote.setText(ip == null
                ? "Phone remote: connect the TV to your network"
                : "Phone remote: http://" + ip + ":" + RemoteServer.PORT);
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

    private void fetchRemote() {
        final String base = getString(R.string.presets_url);
        if (base == null || base.trim().isEmpty()) return;
        status.setText("Presets: " + source + " · updating…");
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
                runOnUiThread(() -> {
                    rebuild();
                    status.setText(status.getText() + " · online update failed (" + msg + ")");
                });
            }
        }).start();
    }

    /** Redraws the button list from stored presets. */
    void rebuild() {
        View focused = getCurrentFocus();
        CharSequence focusedText = focused instanceof Button ? ((Button) focused).getText() : null;

        final JSONObject cfg = Store.onlineConfig(this);
        list.removeAllViews();
        Button first = null, refocus = null;

        JSONArray online = cfg.optJSONArray("presets");
        int onlineCount = online == null ? 0 : online.length();
        for (int i = 0; i < onlineCount; i++) {
            JSONObject p = online.optJSONObject(i);
            if (p == null) continue;
            Button b = presetButton(cfg, p, "Preset " + (i + 1));
            list.addView(b);
            if (first == null) first = b;
            if (focusedText != null && focusedText.equals(b.getText())) refocus = b;
        }

        JSONArray local = Store.localPresets(this);
        if (local.length() > 0) {
            list.addView(sectionLabel("Saved from phone"));
            for (int i = 0; i < local.length(); i++) {
                JSONObject p = local.optJSONObject(i);
                if (p == null) continue;
                Button b = presetButton(cfg, p, "Saved " + (i + 1));
                list.addView(b);
                if (first == null) first = b;
                if (focusedText != null && focusedText.equals(b.getText())) refocus = b;
            }
        }

        list.addView(sectionLabel("More"));
        final String loginUrl = cfg.optString("loginUrl", "");
        if (!loginUrl.isEmpty()) {
            Button login = makeButton("Sign in / browse  (" + loginUrl + ")");
            login.setOnClickListener(v -> {
                Intent i = new Intent(this, QuadActivity.class);
                i.putExtra("urls", new String[]{loginUrl});
                i.putExtra("login", true);
                i.putExtra("desktop", cfg.optBoolean("desktopMode", false));
                startActivity(i);
            });
            list.addView(login);
            if (first == null) first = login;
        }

        Button update = makeButton(updateLabel());
        update.setOnClickListener(v -> {
            Updater.updateInBackground(this);
            pollUpdateStatus(0);
        });
        list.addView(update);

        Button reload = makeButton("Reload presets");
        reload.setOnClickListener(v -> fetchRemote());
        list.addView(reload);
        if (first == null) first = reload;

        status.setText("Presets: " + source + " · " + onlineCount + " online, "
                + local.length() + " saved from phone");
        if (latestBuild > Updater.currentBuild(this)) {
            // Put the update button first so it's easy to find
            list.removeView(update);
            list.addView(update, 0);
            if (refocus == null) refocus = update;
        }
        if (refocus != null) refocus.requestFocus();
        else if (focusedText == null) first.requestFocus();
    }

    private int latestBuild = 0;

    private String updateLabel() {
        int cur = Updater.currentBuild(this);
        return latestBuild > cur
                ? "Update available: build " + latestBuild + " (you have " + cur + "). Install"
                : "Check for app update (build " + cur + ")";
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

    private Button presetButton(JSONObject cfg, JSONObject p, String fallbackName) {
        JSONArray panes = p.optJSONArray("panes");
        int n = panes == null ? 0 : Math.min(panes.length(), 4);
        Button b = makeButton(p.optString("name", fallbackName)
                + "   (" + n + (n == 1 ? " pane)" : " panes)"));
        b.setOnClickListener(v -> {
            Intent i = Store.intentFor(this, cfg, p);
            if (i != null) startActivity(i);
        });
        return b;
    }

    private TextView sectionLabel(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(14);
        t.setTextColor(0xFF9AA4AE);
        t.setPadding(0, dp(20), 0, 0);
        return t;
    }

    private Button makeButton(String text) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(20);
        b.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(10);
        b.setLayoutParams(lp);
        return b;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
