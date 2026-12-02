package com.iptv.player.zero;

import android.content.Context;
import android.content.Intent;
import android.os.Build;

import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Serves the app's own web build (assets/public) to a smart TV's browser over the LAN,
 * so a Samsung/LG TV gets the full ZIPTV UI with nothing installed on it.
 *
 *   GET /?k=<token>     sets the access cookie (link shown in the phone's share panel)
 *   GET /api/proxy?url= provider API/catalog calls (the TV browser can't, no CORS)
 *   GET /<file>         web build; "/" is app.html, which gets the phone's playlists injected
 *
 * Videos are NOT proxied: the TV page plays provider URLs directly, so the phone only
 * handles the UI files and small API calls.
 */
@CapacitorPlugin(name = "TvServer")
public class TvServerPlugin extends Plugin {
    static final int PORT = 8765;

    private static TvServerPlugin instance;
    private ServerSocket server;

    @Override
    public void load() {
        instance = this;
    }

    // Notification's Stop button.
    static void stopFromNotification() {
        if (instance == null) return;
        instance.shutdown();
        instance.notifyListeners("state", instance.state());
    }

    private void shutdown() {
        if (server != null) {
            try { server.close(); } catch (IOException e) {}
            server = null;
        }
        getContext().stopService(new Intent(getContext(), TvServerService.class));
    }
    private volatile String token = "";
    private volatile String playlists = "[]";
    private volatile String activeId = "";

    @PluginMethod
    public void start(PluginCall call) {
        String t = call.getString("token");
        if (t == null || t.length() < 6) { call.reject("Missing access token"); return; }
        token = t;
        playlists = call.getString("playlists", "[]");
        activeId = call.getString("activeId", "");
        if (server == null) {
            try {
                server = new ServerSocket(PORT);
            } catch (IOException e) {
                call.reject("Port " + PORT + " is busy: " + e.getMessage());
                return;
            }
            final ServerSocket s = server;
            new Thread(() -> {
                while (!s.isClosed()) {
                    try {
                        Socket c = s.accept();
                        new Thread(() -> handle(c)).start();
                    } catch (IOException e) {
                        // closed by stop()
                    }
                }
            }).start();
        }
        // Ongoing notification + foreground service: keeps the process and Wi-Fi alive
        // while the phone is locked. Re-sent on every start so the address stays current.
        Context ctx = getContext();
        Intent i = new Intent(ctx, TvServerService.class).putExtra("url", state().getString("url"));
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) ctx.startForegroundService(i);
        else ctx.startService(i);
        call.resolve(state());
    }

    @PluginMethod
    public void stop(PluginCall call) {
        shutdown();
        call.resolve(state());
    }

    @PluginMethod
    public void get(PluginCall call) {
        call.resolve(state());
    }

    private JSObject state() {
        JSObject s = new JSObject();
        boolean running = server != null;
        String ip = running ? CastPlugin.getLocalIpAddress() : null;
        s.put("running", running);
        s.put("connecting", false);
        s.put("url", ip != null ? "http://" + ip + ":" + PORT + "/" : "");
        s.put("shareUrl", ip != null ? "http://" + ip + ":" + PORT + "/?k=" + token : "");
        return s;
    }

    // --- HTTP ---------------------------------------------------------------

    private void handle(Socket c) {
        try (Socket client = c) {
            client.setSoTimeout(30000);
            BufferedReader in = new BufferedReader(new InputStreamReader(client.getInputStream(), StandardCharsets.UTF_8));
            String line = in.readLine();
            if (line == null) return;
            String[] parts = line.split(" ");
            if (parts.length < 2) return;
            String method = parts[0];
            String target = parts[1];
            Map<String, String> headers = new HashMap<>();
            String hl;
            while ((hl = in.readLine()) != null && !hl.isEmpty()) {
                int i = hl.indexOf(':');
                if (i > 0) headers.put(hl.substring(0, i).trim().toLowerCase(Locale.ROOT), hl.substring(i + 1).trim());
            }
            OutputStream out = client.getOutputStream();

            int q = target.indexOf('?');
            String path = q >= 0 ? target.substring(0, q) : target;
            Map<String, String> params = parseQuery(q >= 0 ? target.substring(q + 1) : "");

            if (!hasCookie(headers.get("cookie"))) {
                if (token.equals(params.get("k"))) {
                    send(out, 302, "text/plain", new byte[0],
                        "Location: /\r\nSet-Cookie: zk=" + token + "; Path=/; Max-Age=31536000\r\n", false);
                } else {
                    send(out, 403, "text/html; charset=utf-8",
                        "<h1>ZIPTV</h1><p>Open the full link shown in the ZIPTV app on your phone.</p>".getBytes(StandardCharsets.UTF_8), "", false);
                }
                return;
            }

            boolean head = method.equalsIgnoreCase("HEAD");
            if (path.equals("/api/proxy")) {
                proxy(out, params.get("url"), headers.get("range"), head);
            } else {
                asset(out, path, head);
            }
        } catch (Exception e) {
            // client went away
        }
    }

    private boolean hasCookie(String cookie) {
        if (cookie == null) return false;
        for (String part : cookie.split(";")) {
            if (part.trim().equals("zk=" + token)) return true;
        }
        return false;
    }

    private void asset(OutputStream out, String path, boolean head) throws IOException {
        if (path.equals("/")) path = "/app.html"; // index.html is the website's download page
        path = URLDecoder.decode(path, "UTF-8");
        if (path.contains("..")) { send(out, 404, "text/plain", new byte[0], "", head); return; }
        byte[] data;
        try (InputStream is = getContext().getAssets().open("public" + path)) {
            data = readAll(is);
        } catch (IOException e) {
            send(out, 404, "text/plain", new byte[0], "", head);
            return;
        }
        boolean app = path.equals("/app.html");
        if (app) data = injectPlaylists(data);
        send(out, 200, mime(path), data, app ? "Cache-Control: no-cache\r\n" : "", head);
    }

    // Hand the phone's logins to the TV page before any app script runs, so the TV
    // needs no typing with the remote. The TV keeps its own favourites/history.
    private byte[] injectPlaylists(byte[] data) {
        String html = new String(data, StandardCharsets.UTF_8);
        // JSONObject.quote escapes "/" too, so "</script>" can't break out.
        String js = "<script>window.ZIPTV_HOSTED=1;try{localStorage.setItem('xtream_playlists',"
            + JSONObject.quote(playlists) + ");localStorage.setItem('xtream_active_id',"
            + JSONObject.quote(activeId) + ")}catch(e){}</script>";
        int i = html.indexOf("<head>");
        html = i >= 0 ? html.substring(0, i + 6) + js + html.substring(i + 6) : js + html;
        return html.getBytes(StandardCharsets.UTF_8);
    }

    private void proxy(OutputStream out, String url, String range, boolean head) throws IOException {
        if (url == null || !(url.startsWith("http://") || url.startsWith("https://"))) {
            send(out, 400, "text/plain", new byte[0], "", head);
            return;
        }
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        try {
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(60000);
            conn.setRequestProperty("User-Agent", "VLC/3.0.20");
            if (range != null) conn.setRequestProperty("Range", range);
            int code = conn.getResponseCode();
            StringBuilder h = new StringBuilder("HTTP/1.1 " + code + " X\r\nAccess-Control-Allow-Origin: *\r\nConnection: close\r\n");
            for (String name : new String[]{"Content-Type", "Content-Length", "Content-Range", "Accept-Ranges"}) {
                String v = conn.getHeaderField(name);
                if (v != null) h.append(name).append(": ").append(v).append("\r\n");
            }
            h.append("\r\n");
            out.write(h.toString().getBytes(StandardCharsets.UTF_8));
            if (!head) {
                InputStream body = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
                if (body != null) {
                    byte[] buf = new byte[16384];
                    int n;
                    while ((n = body.read(buf)) != -1) out.write(buf, 0, n);
                }
            }
            out.flush();
        } finally {
            conn.disconnect();
        }
    }

    // --- helpers ------------------------------------------------------------

    private static void send(OutputStream out, int code, String type, byte[] body, String extra, boolean head) throws IOException {
        String h = "HTTP/1.1 " + code + " X\r\nContent-Type: " + type + "\r\nContent-Length: " + body.length
            + "\r\nConnection: close\r\n" + extra + "\r\n";
        out.write(h.getBytes(StandardCharsets.UTF_8));
        if (!head) out.write(body);
        out.flush();
    }

    private static Map<String, String> parseQuery(String q) {
        Map<String, String> m = new HashMap<>();
        for (String kv : q.split("&")) {
            int i = kv.indexOf('=');
            if (i <= 0) continue;
            try {
                m.put(kv.substring(0, i), URLDecoder.decode(kv.substring(i + 1), "UTF-8"));
            } catch (Exception e) {}
        }
        return m;
    }

    private static byte[] readAll(InputStream is) throws IOException {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = is.read(buf)) != -1) bo.write(buf, 0, n);
        return bo.toByteArray();
    }

    private static String mime(String path) {
        String p = path.toLowerCase(Locale.ROOT);
        if (p.endsWith(".html")) return "text/html; charset=utf-8";
        if (p.endsWith(".js") || p.endsWith(".mjs")) return "text/javascript; charset=utf-8";
        if (p.endsWith(".css")) return "text/css; charset=utf-8";
        if (p.endsWith(".json")) return "application/json";
        if (p.endsWith(".svg")) return "image/svg+xml";
        if (p.endsWith(".png")) return "image/png";
        if (p.endsWith(".jpg") || p.endsWith(".jpeg")) return "image/jpeg";
        if (p.endsWith(".webp")) return "image/webp";
        if (p.endsWith(".ico")) return "image/x-icon";
        if (p.endsWith(".woff2")) return "font/woff2";
        if (p.endsWith(".woff")) return "font/woff";
        if (p.endsWith(".ttf")) return "font/ttf";
        if (p.endsWith(".wasm")) return "application/wasm";
        if (p.endsWith(".mp4")) return "video/mp4";
        return "application/octet-stream";
    }
}
