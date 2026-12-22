package com.quadview.tv;

import android.content.Context;
import android.content.Intent;

import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

/**
 * Tiny web server for the phone/computer remote, home network only.
 * Open http://TV-ADDRESS:8765 in any browser.
 */
final class RemoteServer {

    static final int PORT = 8765;
    private static boolean started = false;

    private RemoteServer() {}

    static synchronized void start(Context ctx) {
        if (started) return;
        started = true;
        final Context app = ctx.getApplicationContext();
        Thread t = new Thread(() -> serve(app), "qv-remote");
        t.setDaemon(true);
        t.start();
    }

    private static void serve(Context app) {
        try (ServerSocket ss = new ServerSocket(PORT)) {
            while (true) {
                final Socket s = ss.accept();
                new Thread(() -> handle(app, s)).start();
            }
        } catch (IOException e) {
            synchronized (RemoteServer.class) {
                started = false;
            }
        }
    }

    private static void handle(Context app, Socket sock) {
        try (Socket s = sock) {
            s.setSoTimeout(10000);
            InputStream in = new BufferedInputStream(s.getInputStream());
            OutputStream out = s.getOutputStream();

            String requestLine = readLine(in);
            if (requestLine == null) return;
            String[] parts = requestLine.split(" ");
            if (parts.length < 2) return;
            String method = parts[0];
            String path = parts[1];
            String query = "";
            int q = path.indexOf('?');
            if (q >= 0) {
                query = path.substring(q + 1);
                path = path.substring(0, q);
            }

            int len = 0;
            String line;
            while ((line = readLine(in)) != null && !line.isEmpty()) {
                int c = line.indexOf(':');
                if (c > 0 && line.substring(0, c).trim().equalsIgnoreCase("Content-Length")) {
                    len = Integer.parseInt(line.substring(c + 1).trim());
                }
            }
            len = Math.min(len, 1_000_000);
            byte[] body = new byte[len];
            int off = 0;
            while (off < len) {
                int r = in.read(body, off, len - off);
                if (r < 0) break;
                off += r;
            }
            String bodyText = new String(body, 0, off, StandardCharsets.UTF_8);

            try {
                route(app, out, method, path, query, bodyText);
            } catch (Exception e) {
                JSONObject err = new JSONObject();
                err.put("ok", false);
                err.put("error", String.valueOf(e.getMessage()));
                send(out, 400, "application/json", err.toString());
            }
        } catch (Exception ignored) {
        }
    }

    private static String param(String query, String name) {
        for (String pair : query.split("&")) {
            int e = pair.indexOf('=');
            String k = e < 0 ? pair : pair.substring(0, e);
            if (k.equals(name)) {
                try {
                    return java.net.URLDecoder.decode(e < 0 ? "" : pair.substring(e + 1), "UTF-8");
                } catch (Exception ex) {
                    return "";
                }
            }
        }
        return "";
    }

    private static void route(Context app, OutputStream out, String method, String path, String query,
                              String body) throws Exception {
        if (method.equals("GET") && (path.equals("/") || path.equals("/index.html"))) {
            send(out, 200, "text/html; charset=utf-8", Store.readAsset(app, "remote.html"));
            return;
        }
        if (method.equals("GET") && path.equals("/api/state")) {
            JSONObject state = new JSONObject();
            state.put("online", Store.onlineConfig(app).optJSONArray("presets"));
            state.put("local", Store.localPresets(app));
            state.put("tvOpen", QuadViewApp.visible > 0);
            state.put("canOpen", QuadViewApp.canOpenFromBackground(app));
            state.put("name", Store.tvName(app) + ".local");
            state.put("ip", Store.localIp());
            state.put("port", PORT);
            state.put("playing", QuadActivity.current != null);
            JSONObject grid = QuadActivity.stateJson();
            state.put("panes", grid.optJSONArray("panes"));
            state.put("grid", grid);
            state.put("build", Updater.currentBuild(app));
            state.put("updateStatus", Updater.status);
            send(out, 200, "application/json", state.toString());
            return;
        }
        if (method.equals("GET") && path.equals("/api/library")) {
            JSONObject lib = new JSONObject();
            lib.put("online", Store.onlineConfig(app).optJSONArray("presets"));
            lib.put("local", Store.localPresets(app));
            lib.put("history", Store.history(app));
            lib.put("layouts", Store.layouts(app));
            lib.put("searches", Store.searches(app));
            lib.put("sources", Store.sources(app));
            lib.put("quickLinks", Store.quickLinks(app));
            send(out, 200, "application/json", lib.toString());
            return;
        }
        if (method.equals("GET") && path.equals("/api/yt")) {
            String qtext = param(query, "q").trim();
            Store.recordSearch(app, qtext);
            JSONObject r = new JSONObject();
            r.put("results", qtext.isEmpty() ? new org.json.JSONArray()
                    : YouTubeSearch.search(qtext, "1".equals(param(query, "live"))));
            send(out, 200, "application/json", r.toString());
            return;
        }
        if (method.equals("GET") && path.equals("/api/favorites")) {
            JSONObject r = new JSONObject();
            r.put("favorites", YouTubeChannels.favoritesWithStatus(app, "1".equals(param(query, "refresh"))));
            send(out, 200, "application/json", r.toString());
            return;
        }
        if (method.equals("GET") && path.equals("/api/channel")) {
            send(out, 200, "application/json",
                    YouTubeChannels.channel(app, param(query, "id"), "1".equals(param(query, "refresh"))).toString());
            return;
        }
        if (method.equals("GET") && path.equals("/api/links")) {
            int pane = -1;
            try {
                pane = Integer.parseInt(param(query, "pane"));
            } catch (Exception ignored) {
            }
            JSONObject r = new JSONObject();
            r.put("links", QuadActivity.pageLinks(pane));
            send(out, 200, "application/json", r.toString());
            return;
        }
        if (method.equals("POST")) {
            JSONObject j = body.isEmpty() ? new JSONObject() : new JSONObject(body);
            JSONObject res = new JSONObject();
            res.put("ok", true);
            switch (path) {
                case "/api/launch": {
                    Intent i = Store.intentFor(app, Store.onlineConfig(app), j);
                    if (i == null) throw new Exception("Add at least one link");
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                    boolean open = QuadViewApp.visible > 0;
                    app.startActivity(i);
                    if (!open && !QuadViewApp.canOpenFromBackground(app)) {
                        res.put("warning", "QuadView isn't on screen, and the TV doesn't allow it to open itself. "
                                + "Open it on the TV, or allow \"Display over other apps\" for QuadView (see Tools on the TV).");
                    }
                    break;
                }
                case "/api/save":
                    Store.saveLocal(app, j);
                    QuadViewApp.presetsChanged();
                    break;
                case "/api/favorites/add": {
                    JSONObject ch = YouTubeChannels.resolve(j.optString("channel"));
                    Store.addFavorite(app, ch);
                    res.put("channel", ch);
                    QuadViewApp.presetsChanged();
                    break;
                }
                case "/api/favorites/remove":
                    Store.removeFavorite(app, j.optString("id"));
                    QuadViewApp.presetsChanged();
                    break;
                case "/api/searches/clear":
                    Store.clearSearches(app);
                    break;
                case "/api/history/clear":
                    Store.clearHistory(app);
                    QuadViewApp.presetsChanged();
                    break;
                case "/api/delete":
                    Store.deleteLocal(app, j.optString("name"));
                    QuadViewApp.presetsChanged();
                    break;
                case "/api/update":
                    Updater.updateInBackground(app);
                    if (QuadViewApp.visible == 0) res.put("warning", "Open QuadView on the TV so the install screen can appear.");
                    break;
                case "/api/send": {
                    // For phone share shortcuts: {"url": "...", "pane": 1-4 optional}
                    String url = j.optString("url", "").trim();
                    if (url.isEmpty()) throw new Exception("No link received");
                    int pane = j.optInt("pane", 0) - 1; // 1-based for humans; 0/missing = selected pane
                    if (QuadActivity.current != null) {
                        JSONObject c = new JSONObject();
                        c.put("action", "load");
                        c.put("pane", pane);
                        c.put("url", url);
                        QuadActivity.remote(c);
                    } else {
                        JSONObject p = new JSONObject();
                        p.put("panes", new org.json.JSONArray().put(url));
                        Intent i = Store.intentFor(app, Store.onlineConfig(app), p);
                        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                        if (QuadViewApp.visible == 0 && !QuadViewApp.canOpenFromBackground(app)) res.put("warning", "Open QuadView on the TV first.");
                        app.startActivity(i);
                    }
                    break;
                }
                case "/api/name": {
                    String n = Store.setTvName(app, j.optString("name"));
                    MdnsResponder.announce(app);
                    res.put("name", n + ".local");
                    QuadViewApp.presetsChanged();
                    break;
                }
                case "/api/open":
                    QuadViewApp.openHome(app);
                    if (QuadViewApp.visible == 0 && !QuadViewApp.canOpenFromBackground(app)) {
                        res.put("warning", "The TV may block this. Allow \"Display over other apps\" for QuadView (TV home \u2192 Tools).");
                    }
                    break;
                case "/api/control":
                    if (!QuadActivity.remote(j)) res.put("warning", "Nothing is playing on the TV.");
                    break;
                default:
                    send(out, 404, "text/plain", "Not found");
                    return;
            }
            send(out, 200, "application/json", res.toString());
            return;
        }
        send(out, 404, "text/plain", "Not found");
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        int c;
        while ((c = in.read()) != -1) {
            if (c == '\n') break;
            if (c != '\r') b.write(c);
            if (b.size() > 16384) break;
        }
        if (c == -1 && b.size() == 0) return null;
        return new String(b.toByteArray(), StandardCharsets.ISO_8859_1);
    }

    private static void send(OutputStream out, int code, String type, String body) throws IOException {
        byte[] data = body.getBytes(StandardCharsets.UTF_8);
        String status = code == 200 ? "OK" : code == 404 ? "Not Found" : "Bad Request";
        String head = "HTTP/1.1 " + code + " " + status + "\r\n"
                + "Content-Type: " + type + "\r\n"
                + "Content-Length: " + data.length + "\r\n"
                + "Cache-Control: no-store\r\n"
                + "Connection: close\r\n\r\n";
        out.write(head.getBytes(StandardCharsets.ISO_8859_1));
        out.write(data);
        out.flush();
    }
}
