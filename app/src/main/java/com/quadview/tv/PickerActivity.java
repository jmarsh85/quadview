package com.quadview.tv;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/** Home screen: lists presets (downloaded from presets_url, cached, or built in). */
public class PickerActivity extends Activity {

    private LinearLayout list;
    private TextView status;
    private SharedPreferences prefs;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = getSharedPreferences("qv", MODE_PRIVATE);

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(0xFF101418);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(48), dp(32), dp(48), dp(32));

        TextView title = new TextView(this);
        title.setText("QuadView");
        title.setTextSize(32);
        title.setTextColor(0xFFFFFFFF);

        status = new TextView(this);
        status.setTextSize(14);
        status.setTextColor(0xFF9AA4AE);
        status.setPadding(0, dp(4), 0, dp(12));

        TextView help = new TextView(this);
        help.setText("In the grid: arrows pick a pane · OK = sound to that pane · hold OK = full screen · "
                + "Menu = pointer mode (click, sign in) · Play/Pause = pause pane · Back = exit");
        help.setTextSize(13);
        help.setTextColor(0xFF6E7781);
        help.setPadding(0, 0, 0, dp(12));

        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);

        root.addView(title);
        root.addView(status);
        root.addView(help);
        root.addView(list);
        scroll.addView(root);
        setContentView(scroll);

        String cached = prefs.getString("presets", null);
        if (cached != null) {
            applyConfig(cached, "saved copy");
        } else {
            applyConfig(readAsset(), "built-in");
        }
        fetchRemote();
    }

    private void fetchRemote() {
        final String base = getString(R.string.presets_url);
        if (base == null || base.trim().isEmpty()) return;
        status.setText(status.getText() + " · updating…");
        new Thread(() -> {
            try {
                String url = base + (base.contains("?") ? "&" : "?") + "t=" + System.currentTimeMillis();
                HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
                c.setConnectTimeout(8000);
                c.setReadTimeout(8000);
                c.setUseCaches(false);
                int code = c.getResponseCode();
                if (code != 200) throw new IOException("HTTP " + code);
                final String body = readStream(c.getInputStream());
                new JSONObject(body); // validate before saving
                prefs.edit().putString("presets", body).apply();
                runOnUiThread(() -> applyConfig(body, "online"));
            } catch (Exception e) {
                final String msg = e.getMessage();
                runOnUiThread(() -> status.setText(
                        status.getText().toString().replace(" · updating…", "")
                                + " · online update failed (" + msg + ")"));
            }
        }).start();
    }

    private void applyConfig(String json, String source) {
        try {
            final JSONObject cfg = new JSONObject(json);
            list.removeAllViews();
            JSONArray presets = cfg.optJSONArray("presets");
            int count = presets == null ? 0 : presets.length();
            Button first = null;

            for (int i = 0; i < count; i++) {
                final JSONObject p = presets.getJSONObject(i);
                JSONArray panes = p.optJSONArray("panes");
                int n = panes == null ? 0 : Math.min(panes.length(), 4);
                Button b = makeButton(p.optString("name", "Preset " + (i + 1))
                        + "   (" + n + (n == 1 ? " pane)" : " panes)"));
                b.setOnClickListener(v -> launchPreset(cfg, p));
                list.addView(b);
                if (first == null) first = b;
            }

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

            Button reload = makeButton("Reload presets");
            reload.setOnClickListener(v -> fetchRemote());
            list.addView(reload);

            status.setText("Presets: " + source + " · " + count + " loaded");
            if (first != null) first.requestFocus();
        } catch (Exception e) {
            status.setText("Preset file error (" + source + "): " + e.getMessage());
        }
    }

    private void launchPreset(JSONObject cfg, JSONObject p) {
        JSONArray panes = p.optJSONArray("panes");
        if (panes == null || panes.length() == 0) return;
        int n = Math.min(panes.length(), 4);
        String[] urls = new String[n];
        for (int i = 0; i < n; i++) urls[i] = panes.optString(i, "about:blank");

        Intent i = new Intent(this, QuadActivity.class);
        i.putExtra("urls", urls);
        i.putExtra("audio", p.optInt("audio", 0));
        i.putExtra("videoOnly", p.optBoolean("videoOnly", cfg.optBoolean("videoOnly", false)));
        i.putExtra("desktop", p.optBoolean("desktopMode", cfg.optBoolean("desktopMode", false)));
        startActivity(i);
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

    private String readAsset() {
        try {
            return readStream(getAssets().open("presets.json"));
        } catch (IOException e) {
            return "{\"presets\":[]}";
        }
    }

    private static String readStream(InputStream in) throws IOException {
        StringBuilder sb = new StringBuilder();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) sb.append(line).append('\n');
        }
        return sb.toString();
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
