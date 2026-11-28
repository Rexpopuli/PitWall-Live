package app.pitwall.led;

import android.util.Base64;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.zip.Inflater;

import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;

/**
 * Connects to F1's live timing feed (ASP.NET Core SignalR, JSON protocol) and passes every
 * topic update to a Listener. ".z" topics arrive as base64 raw-deflate and are inflated here.
 *
 * Flow: POST /signalrcore/negotiate?negotiateVersion=1 -> connectionToken + AWSALBCORS cookie,
 * open wss://livetiming.formula1.com/signalrcore?id=token, send the handshake, invoke
 * Subscribe([topics]). The completion carries the current state of every topic; after that
 * the server pushes "feed" invocations: [topic, data, timestamp].
 *
 * With an F1 TV token (Bearer) the extra topics Position.z, PitLaneTimeCollection and
 * ChampionshipPrediction are included. If F1 rejects them, the client falls back to the
 * free topics and reports "auth-failed".
 */
public class LiveClient {

    public interface Listener {
        void onFeed(String topic, String json, String timestamp, boolean initial);
        void onStatus(String status, String detail);
    }

    private static final String TAG = "PitWallLive";
    private static final String BASE = "https://livetiming.formula1.com/signalrcore";
    private static final String WS_BASE = "wss://livetiming.formula1.com/signalrcore";
    private static final char RS = '\u001e';
    private static final String UA = "PitWall/2.0 (Android)";

    private static final String[] FREE_TOPICS = {
            "Heartbeat", "DriverList", "ExtrapolatedClock", "RaceControlMessages", "SessionInfo",
            "SessionStatus", "TimingAppData", "TimingData", "TrackStatus", "WeatherData", "LapCount"
    };
    private static final String[] AUTH_TOPICS = {"Position.z", "PitLaneTimeCollection", "ChampionshipPrediction"};

    private final Listener listener;
    private final OkHttpClient http = new OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .build();
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();

    private volatile boolean wanted = false;
    private volatile String token = null;
    private WebSocket socket;
    private ScheduledFuture<?> pinger;
    private int attempt = 0;
    private boolean handshakeDone = false;
    private boolean usingAuth = false;
    private final StringBuilder buffer = new StringBuilder();
    private int generation = 0;

    public LiveClient(Listener listener) {
        this.listener = listener;
    }

    /** Start (or restart) the connection. token may be null for free topics only. */
    public synchronized void connect(String f1tvToken) {
        token = f1tvToken;
        wanted = true;
        attempt = 0;
        closeSocket();
        final int gen = ++generation;
        timer.execute(() -> open(gen));
    }

    public synchronized void disconnect() {
        wanted = false;
        generation++;
        closeSocket();
        listener.onStatus("off", null);
    }

    public boolean isWanted() {
        return wanted;
    }

    private synchronized void closeSocket() {
        if (pinger != null) { pinger.cancel(false); pinger = null; }
        if (socket != null) { try { socket.close(1000, "bye"); } catch (Exception ignored) { } socket = null; }
        handshakeDone = false;
        buffer.setLength(0);
    }

    private void open(int gen) {
        if (!wanted || gen != generation) return;
        listener.onStatus(attempt == 0 ? "connecting" : "reconnecting", null);
        try {
            usingAuth = token != null && !token.isEmpty();
            Request.Builder nb = new Request.Builder()
                    .url(BASE + "/negotiate?negotiateVersion=1")
                    .header("User-Agent", UA)
                    .post(RequestBody.create(new byte[0], MediaType.get("text/plain")));
            if (usingAuth) nb.header("Authorization", "Bearer " + token);
            String connectionToken;
            StringBuilder cookies = new StringBuilder();
            try (Response r = http.newCall(nb.build()).execute()) {
                if (r.code() == 401 && usingAuth) {
                    // token refused at negotiate: carry on without it
                    usingAuth = false;
                    token = null;
                    listener.onStatus("auth-failed", "negotiate 401");
                    scheduleReconnect(gen, 0);
                    return;
                }
                if (!r.isSuccessful() || r.body() == null) throw new Exception("negotiate HTTP " + r.code());
                JSONObject neg = new JSONObject(r.body().string());
                connectionToken = neg.optString("connectionToken", neg.optString("connectionId", ""));
                List<String> setCookies = r.headers("Set-Cookie");
                for (String c : setCookies) {
                    String pair = c.split(";", 2)[0];
                    if (pair.startsWith("AWSALB")) { if (cookies.length() > 0) cookies.append("; "); cookies.append(pair); }
                }
            }
            if (connectionToken.isEmpty()) throw new Exception("no connection token");

            Request.Builder wb = new Request.Builder()
                    .url(WS_BASE + "?id=" + URLEncoder.encode(connectionToken, "UTF-8"))
                    .header("User-Agent", UA);
            if (cookies.length() > 0) wb.header("Cookie", cookies.toString());
            if (usingAuth) wb.header("Authorization", "Bearer " + token);

            synchronized (this) {
                if (!wanted || gen != generation) return;
                handshakeDone = false;
                buffer.setLength(0);
                socket = http.newWebSocket(wb.build(), new Socket(gen));
            }
        } catch (Exception e) {
            Log.w(TAG, "connect failed", e);
            listener.onStatus("error", e.getMessage());
            scheduleReconnect(gen, -1);
        }
    }

    private void scheduleReconnect(int gen, int delayOverrideMs) {
        if (!wanted || gen != generation) return;
        int delay = delayOverrideMs >= 0 ? delayOverrideMs : (int) Math.min(30000, 1000 * Math.pow(2, Math.min(attempt, 5)));
        attempt++;
        timer.schedule(() -> open(gen), delay, TimeUnit.MILLISECONDS);
    }

    private void subscribe(WebSocket ws, boolean withAuth, String invocationId) {
        JSONArray topics = new JSONArray();
        for (String t : FREE_TOPICS) topics.put(t);
        if (withAuth) for (String t : AUTH_TOPICS) topics.put(t);
        try {
            JSONObject msg = new JSONObject();
            msg.put("type", 1);
            msg.put("invocationId", invocationId);
            msg.put("target", "Subscribe");
            msg.put("arguments", new JSONArray().put(topics));
            ws.send(msg.toString() + RS);
        } catch (Exception e) {
            Log.w(TAG, "subscribe", e);
        }
    }

    private class Socket extends WebSocketListener {
        private final int gen;

        Socket(int gen) { this.gen = gen; }

        @Override
        public void onOpen(WebSocket ws, Response response) {
            ws.send("{\"protocol\":\"json\",\"version\":1}" + RS);
            synchronized (LiveClient.this) {
                if (pinger != null) pinger.cancel(false);
                pinger = timer.scheduleAtFixedRate(() -> {
                    try { ws.send("{\"type\":6}" + RS); } catch (Exception ignored) { }
                }, 15, 15, TimeUnit.SECONDS);
            }
        }

        @Override
        public void onMessage(WebSocket ws, String text) {
            if (gen != generation) return;
            buffer.append(text);
            int idx;
            while ((idx = buffer.indexOf(String.valueOf(RS))) >= 0) {
                String frame = buffer.substring(0, idx);
                buffer.delete(0, idx + 1);
                handleFrame(ws, frame);
            }
        }

        @Override
        public void onClosed(WebSocket ws, int code, String reason) {
            if (gen != generation) return;
            listener.onStatus("reconnecting", reason);
            scheduleReconnect(gen, -1);
        }

        @Override
        public void onFailure(WebSocket ws, Throwable t, Response response) {
            if (gen != generation) return;
            Log.w(TAG, "socket failure", t);
            if (response != null && response.code() == 401 && usingAuth) {
                token = null;
                listener.onStatus("auth-failed", "socket 401");
                scheduleReconnect(gen, 0);
                return;
            }
            listener.onStatus("reconnecting", t.getMessage());
            scheduleReconnect(gen, -1);
        }
    }

    private void handleFrame(WebSocket ws, String frame) {
        if (frame.isEmpty()) return;
        try {
            JSONObject m = new JSONObject(frame);
            if (!handshakeDone) {
                handshakeDone = true;
                if (m.has("error")) {
                    listener.onStatus("error", m.optString("error"));
                    return;
                }
                attempt = 0;
                subscribe(ws, usingAuth, "1");
                return;
            }
            int type = m.optInt("type", 0);
            if (type == 1 && "feed".equalsIgnoreCase(m.optString("target"))) {
                JSONArray args = m.optJSONArray("arguments");
                if (args != null && args.length() >= 2) emit(args.optString(0), args.opt(1), args.optString(2, null), false);
            } else if (type == 3) {
                String id = m.optString("invocationId");
                if (m.has("error")) {
                    if ("1".equals(id) && usingAuth) {
                        // F1 refused the subscriber-only topics: subscribe to the free ones instead
                        usingAuth = false;
                        listener.onStatus("auth-failed", m.optString("error"));
                        subscribe(ws, false, "2");
                    } else {
                        listener.onStatus("error", m.optString("error"));
                    }
                    return;
                }
                JSONObject result = m.optJSONObject("result");
                if (result != null) {
                    Iterator<String> keys = result.keys();
                    while (keys.hasNext()) {
                        String k = keys.next();
                        emit(k, result.opt(k), null, true);
                    }
                }
                listener.onStatus("connected", usingAuth ? "f1tv" : "free");
            } else if (type == 7) {
                listener.onStatus("reconnecting", m.optString("error", "closed by server"));
                closeSocket();
                scheduleReconnect(generation, -1);
            }
            // type 6 = ping: nothing to do
        } catch (Exception e) {
            Log.w(TAG, "bad frame", e);
        }
    }

    private void emit(String topic, Object value, String timestamp, boolean initial) {
        if (topic == null || value == null || value == JSONObject.NULL) return;
        try {
            String json;
            if (topic.endsWith(".z") && value instanceof String) json = inflate((String) value);
            else if (value instanceof JSONObject || value instanceof JSONArray) json = value.toString();
            else if (value instanceof String) json = JSONObject.quote((String) value);
            else json = String.valueOf(value);
            listener.onFeed(topic, json, timestamp, initial);
        } catch (Exception e) {
            Log.w(TAG, "emit " + topic, e);
        }
    }

    private static String inflate(String b64) throws Exception {
        byte[] raw = Base64.decode(b64, Base64.DEFAULT);
        Inflater inf = new Inflater(true);
        inf.setInput(raw);
        ByteArrayOutputStream out = new ByteArrayOutputStream(raw.length * 4);
        byte[] buf = new byte[8192];
        while (!inf.finished()) {
            int n = inf.inflate(buf);
            if (n == 0 && (inf.needsInput() || inf.needsDictionary())) break;
            out.write(buf, 0, n);
        }
        inf.end();
        return out.toString(StandardCharsets.UTF_8.name());
    }

    public void shutdown() {
        disconnect();
        timer.shutdownNow();
    }
}
