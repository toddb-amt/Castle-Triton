package castech.emvtxn.pos;

import android.util.Log;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;
import okio.ByteString;

/**
 * Persistent WebSocket client to the proxy's connection endpoint. Lives as
 * long as POS mode is enabled. Responsibilities:
 *
 * <ol>
 *   <li>Ensure a valid JWT before connecting (re-register via the supplied
 *       {@link Registrar} if {@link PosConfig#isJwtExpired()}).</li>
 *   <li>Open WebSocket to the connection URL with
 *       {@code Authorization: Bearer &lt;jwt&gt;} header.</li>
 *   <li>Send periodic heartbeat events on the configured interval.</li>
 *   <li>Auto-reconnect with exponential backoff on any failure.</li>
 *   <li>Forward inbound envelopes to {@link ConnectionListener}.</li>
 *   <li>Provide a thread-safe {@link #sendEnvelope} for callers to push
 *       responses + events to the proxy.</li>
 * </ol>
 *
 * <p>Threading: all listener callbacks fire on the OkHttp dispatcher thread or
 * the internal scheduler thread. Callers that need to touch UI must marshal
 * back to the main thread themselves.
 */
public final class PosConnectionClient {

    private static final String TAG = "PosConnectionClient";

    /** Default backoff schedule (seconds): 1, 2, 4, 8, 16, 30, 30, 30, ... */
    public static final long[] DEFAULT_BACKOFF_SECONDS = {1, 2, 4, 8, 16, 30};

    private enum State { STOPPED, CONNECTING, CONNECTED, RECONNECTING }

    // ---- Configuration --------------------------------------------------------

    private final PosConfig config;
    private final Registrar registrar;
    private final ConnectionListener listener;
    private final OkHttpClient httpClient;
    private final long[] backoffMillis;
    /** Active heartbeat interval — populated from PosWire default or registration response. */
    private volatile long heartbeatIntervalMillis = PosWire.DEFAULT_HEARTBEAT_INTERVAL_SEC * 1000L;
    /** Active connection URL — populated from registration response (or PosConfig.proxyBaseUrl + PATH_CONNECT fallback). */
    private volatile String connectionUrl = null;

    // ---- Runtime state --------------------------------------------------------

    private final AtomicReference<State> state = new AtomicReference<>(State.STOPPED);
    private final AtomicReference<WebSocket> socket = new AtomicReference<>();
    private final Object scheduleLock = new Object();
    private ScheduledExecutorService scheduler;
    private ScheduledFuture<?> heartbeatTask;
    private ScheduledFuture<?> reconnectTask;
    private ScheduledFuture<?> supervisorTask;
    private int reconnectAttempt = 0;
    /** POS-18 (6.2.24): opens and drops as this terminal saw them (package-private for tests). */
    PosLinkStats linkStats = PosLinkStats.get();

    // ---- Stall supervisor -------------------------------------------------------
    // Defect 5 (2026-09-01): after a proxy restart the client went COMPLETELY
    // silent — no reconnect, no registration — until the app was restarted.
    // Whatever the wedge (an upgrade response that never arrives under
    // readTimeout(0), a callback lost mid-transition, a bailed schedule), the
    // cure is structural: every non-CONNECTED state carries a DEADLINE by which
    // some progress event must have occurred; a periodic supervisor on the same
    // scheduler thread force-recovers (cancel socket, clear JWT, re-register)
    // when the deadline passes. Being deadline-driven, it never fires during a
    // legitimately long wait (the 5-min credential retry sets a 5-min deadline).

    /** When the current non-CONNECTED state must have made progress by. */
    private volatile long staleDeadlineMs = Long.MAX_VALUE;
    /** Supervisor check period (package-private for tests). */
    long supervisorPeriodMillis = 30_000L;
    /** Grace added to every expected-progress deadline (package-private for tests). */
    long staleGraceMillis = 60_000L;

    private void armDeadline(long expectedActionDelayMillis) {
        staleDeadlineMs = System.currentTimeMillis() + expectedActionDelayMillis + staleGraceMillis;
    }

    private void superviseConnection() {
        try {
            State s = state.get();
            if (s == State.STOPPED || s == State.CONNECTED) return;
            if (System.currentTimeMillis() <= staleDeadlineMs) return;
            Log.w(TAG, "supervisor: connection stalled in state " + s
                    + " past its deadline — forcing recovery (cancel socket, clear JWT, re-register)");
            // The supervisor is about to connect itself; a queued retry would open a
            // second socket beside it.
            cancelReconnect();
            WebSocket ws = socket.getAndSet(null);
            if (ws != null) {
                // Its onFailure(Canceled) arrives later; the CAS in the listener sees
                // it is no longer the current socket and ignores it.
                try { ws.cancel(); } catch (Exception ignored) {}
            }
            // The stalled attempt may have been token-poisoned; re-register from scratch.
            config.clearJwt();
            armDeadline(PosWire.REGISTRATION_TIMEOUT_MILLIS);
            state.set(State.CONNECTING);
            connectNow();
        } catch (Throwable t) {
            // scheduleAtFixedRate cancels the periodic task for good on any thrown
            // exception — which would silently remove this safety net. Never let
            // one escape; the next period retries.
            Log.e(TAG, "supervisor: unexpected error — will retry next period: " + t, t);
        }
    }

    private void cancelReconnect() {
        synchronized (scheduleLock) {
            if (reconnectTask != null) { reconnectTask.cancel(false); reconnectTask = null; }
        }
    }

    // ---- Construction ---------------------------------------------------------

    public PosConnectionClient(PosConfig config, Registrar registrar, ConnectionListener listener) {
        this(config, registrar, listener, defaultHttpClient(), backoffToMillis(DEFAULT_BACKOFF_SECONDS));
    }

    /** Test seam — inject HTTP client + custom backoff (e.g. 10/20/40 ms for fast tests). */
    PosConnectionClient(PosConfig config, Registrar registrar, ConnectionListener listener,
                        OkHttpClient httpClient, long[] backoffMillis) {
        this.config = config;
        this.registrar = registrar;
        this.listener = listener;
        this.httpClient = httpClient;
        this.backoffMillis = backoffMillis.clone();
    }

    private static OkHttpClient defaultHttpClient() {
        return new OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(0, TimeUnit.SECONDS)
                .writeTimeout(10, TimeUnit.SECONDS)
                .pingInterval(0, TimeUnit.SECONDS)  // we manage heartbeats at the application layer
                .build();
    }

    private static long[] backoffToMillis(long[] seconds) {
        long[] out = new long[seconds.length];
        for (int i = 0; i < seconds.length; i++) out[i] = seconds[i] * 1000L;
        return out;
    }

    // ---- Public lifecycle -----------------------------------------------------

    /**
     * Begin connecting. Idempotent — calling start() while already started is a no-op.
     */
    public void start() {
        if (!state.compareAndSet(State.STOPPED, State.CONNECTING)) {
            Log.d(TAG, "start() ignored — state=" + state.get());
            return;
        }
        synchronized (scheduleLock) {
            if (scheduler == null || scheduler.isShutdown()) {
                scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
                    Thread t = new Thread(r, "PosConnection-scheduler");
                    t.setDaemon(true);
                    return t;
                });
            }
            supervisorTask = scheduler.scheduleAtFixedRate(this::superviseConnection,
                    supervisorPeriodMillis, supervisorPeriodMillis, TimeUnit.MILLISECONDS);
        }
        armDeadline(PosWire.REGISTRATION_TIMEOUT_MILLIS);
        connectNow();
    }

    /**
     * Stop the client. Cancels reconnect, stops heartbeat, closes the socket.
     * Safe to call multiple times.
     */
    public void stop() {
        stop("client stopped");
    }

    /**
     * Stop with a reason the proxy logs with the close (code 1000; the proxy keeps the first 120
     * characters). The proxy asked for it in 2026-11 so a deliberate close by the terminal is told
     * apart from a drop on the path without pulling unit logs.
     */
    public void stop(String reason) {
        state.set(State.STOPPED);
        cancelScheduledTasks();
        WebSocket s = socket.getAndSet(null);
        if (s != null) {
            // RFC 6455 caps a close reason at 123 bytes; OkHttp throws past that
            String r = reason == null || reason.isEmpty() ? "client stopped" : reason;
            if (r.length() > 120) r = r.substring(0, 120);
            try { s.close(1000, r); } catch (Exception ignored) {}
        }
        synchronized (scheduleLock) {
            if (scheduler != null) {
                scheduler.shutdownNow();
                scheduler = null;
            }
        }
    }

    public boolean isConnected() {
        return state.get() == State.CONNECTED;
    }

    /**
     * Send an envelope to the proxy. Returns true if the send was queued
     * by OkHttp; false if not currently connected.
     */
    public boolean sendEnvelope(PosEnvelope env) {
        try {
            return sendText(PosEnvelopeCodec.encode(env));
        } catch (Exception e) {
            Log.w(TAG, "sendEnvelope failed: " + e.getMessage());
            return false;
        }
    }

    /** An already-encoded envelope (the redelivery outbox, POS-19). False if not connected. */
    public boolean sendText(String encoded) {
        WebSocket s = socket.get();
        if (s == null || state.get() != State.CONNECTED) return false;
        try {
            return s.send(encoded);
        } catch (Exception e) {
            Log.w(TAG, "sendText failed: " + e.getMessage());
            return false;
        }
    }

    /** POS-17: the current connection epoch (changes on every reconnect). */
    public int connectionEpoch() {
        return linkStats.epoch();
    }

    /** POS-17: how long ago this terminal saw its last drop ({@link Long#MAX_VALUE} when none). */
    public long millisSinceLastDrop() {
        return linkStats.millisSinceLastDrop(System.currentTimeMillis());
    }

    // ---- Internal connect/reconnect -------------------------------------------

    private void connectNow() {
        if (state.get() == State.STOPPED) return;

        // Re-register if JWT is missing or expired
        if (config.isJwtExpired()) {
            Log.d(TAG, "JWT expired or missing — initiating registration");
            registrar.register(new Registrar.Callback() {
                @Override
                public void onRegistered(String jwt, long expiresAtMillis, String connUrl, int heartbeatSec) {
                    // PosConfig.setJwt is called by the registrar implementation
                    connectionUrl = connUrl;
                    heartbeatIntervalMillis = Math.max(5_000L, heartbeatSec * 1000L);
                    openSocket();
                }

                @Override
                public void onFailed(String code, String message) {
                    Log.e(TAG, "registration failed: " + code + " " + message);
                    if (isTerminalFailure(code)) {
                        // Surface to the operator, but do NOT park forever: these
                        // rejections are often fixed server-side moments later (key
                        // re-issued, TSN binding cleared) — proven live 2026-08-30
                        // when a bind_conflict was cleared seconds after the client
                        // had stopped itself. Retry on a slow cadence so an
                        // unattended terminal recovers without hammering the proxy
                        // with a credential it may never accept.
                        listener.onTerminalError("registration failed: " + code + " " + message);
                        scheduleReconnect(CREDENTIAL_RETRY_MILLIS);
                    } else {
                        scheduleReconnect();
                    }
                }
            });
        } else {
            // JWT still valid — use cached connection URL if we have one, else default
            if (connectionUrl == null) {
                connectionUrl = config.getProxyBaseUrl().replaceAll("/+$", "") + PosWire.PATH_CONNECT;
            }
            openSocket();
        }
    }

    private void openSocket() {
        State s = state.get();
        if (s == State.STOPPED) return;
        if (s != State.CONNECTING && s != State.RECONNECTING) {
            // We may have raced with another transition; treat as a no-op.
            Log.d(TAG, "openSocket() skipped — state=" + s);
            return;
        }

        String url = connectionUrl;
        String jwt = config.getJwt();
        if (url == null || url.isEmpty() || jwt.isEmpty()) {
            scheduleReconnect();
            return;
        }

        Request request;
        try {
            request = new Request.Builder()
                    .url(url)
                    .header("Authorization", "Bearer " + jwt)
                    .build();
        } catch (IllegalArgumentException e) {
            // A malformed connection_url from the proxy. This must never propagate:
            // from the registrar callback it runs on the OkHttp thread, where an
            // unchecked exception is rethrown and kills the process — taking the
            // walk-up fallback down with the POS stack; from the reconnect task it
            // would leave us in CONNECTING with no task queued. Use the default URL
            // on the next attempt.
            Log.e(TAG, "Invalid connection URL '" + url + "' — falling back to default: " + e.getMessage());
            connectionUrl = null;
            scheduleReconnect();
            return;
        }

        Log.d(TAG, "Opening connection socket to " + url);
        // The upgrade must resolve (onOpen/onFailure) within the grace window —
        // with readTimeout(0) a server that accepts TCP but never answers the
        // upgrade would otherwise hang this attempt forever.
        armDeadline(0);
        WebSocket ws = httpClient.newWebSocket(request, new ConnectionWebSocketListener());
        WebSocket prev = socket.getAndSet(ws);
        if (prev != null && prev != ws) {
            // An earlier attempt is still open — e.g. a stale close event scheduled a
            // retry while another attempt was completing. Two live sockets for one TSN
            // means heartbeats reach only one, and a proxy that enforces one binding
            // per TSN answers the other with bind_conflict. Cancel the old one; its
            // callbacks are ignored because it is no longer the current socket.
            Log.w(TAG, "openSocket: replacing a still-open socket");
            try { prev.cancel(); } catch (Exception ignored) {}
        }
    }

    /**
     * Slow retry cadence for credential-class registration rejections
     * (unknown_terminal / invalid_credentials, incl. bind_conflict). Slow
     * enough not to hammer the proxy with a credential it may never accept,
     * frequent enough that a server-side fix is picked up unattended.
     */
    static final long CREDENTIAL_RETRY_MILLIS = 5 * 60_000L;

    private void scheduleReconnect() {
        scheduleReconnect(backoffMillis[Math.min(reconnectAttempt, backoffMillis.length - 1)]);
    }

    private void scheduleReconnect(long delayMillis) {
        if (state.get() == State.STOPPED) return;
        state.set(State.RECONNECTING);
        reconnectAttempt++;
        // The scheduled attempt itself, plus a registration round if the JWT is
        // gone, must complete inside this window or the supervisor recovers.
        armDeadline(delayMillis + PosWire.REGISTRATION_TIMEOUT_MILLIS);
        Log.d(TAG, "Scheduling reconnect #" + reconnectAttempt + " in " + delayMillis + "ms");
        synchronized (scheduleLock) {
            if (scheduler == null || scheduler.isShutdown()) return;
            if (reconnectTask != null) reconnectTask.cancel(false);
            reconnectTask = scheduler.schedule(() -> {
                try {
                    State cur = state.get();
                    if (cur == State.STOPPED) return;
                    // A socket came up while this retry was queued — opening another
                    // would only replace a healthy connection.
                    if (cur == State.CONNECTED) return;
                    state.set(State.CONNECTING);
                    connectNow();
                } catch (Throwable t) {
                    // Swallowed into the Future otherwise: we would sit in CONNECTING
                    // with nothing queued until the supervisor noticed.
                    Log.e(TAG, "reconnect attempt threw — scheduling another: " + t, t);
                    scheduleReconnect();
                }
            }, delayMillis, TimeUnit.MILLISECONDS);
        }
    }

    private void scheduleHeartbeat() {
        synchronized (scheduleLock) {
            if (scheduler == null || scheduler.isShutdown()) return;
            if (heartbeatTask != null) heartbeatTask.cancel(false);
            heartbeatTask = scheduler.scheduleAtFixedRate(this::sendHeartbeat,
                    heartbeatIntervalMillis, heartbeatIntervalMillis, TimeUnit.MILLISECONDS);
        }
    }

    private void cancelScheduledTasks() {
        synchronized (scheduleLock) {
            if (heartbeatTask != null) { heartbeatTask.cancel(false); heartbeatTask = null; }
            if (reconnectTask != null) { reconnectTask.cancel(false); reconnectTask = null; }
            if (supervisorTask != null) { supervisorTask.cancel(false); supervisorTask = null; }
        }
    }

    private void sendHeartbeat() {
        if (!isConnected()) return;
        JSONObject hb = new JSONObject();
        try {
            hb.put("type", PosWire.EVT_HEARTBEAT);
            hb.put("uptime_millis", System.currentTimeMillis());
        } catch (JSONException ignored) {}
        sendEnvelope(PosEnvelope.event(hb));
    }

    private static boolean isTerminalFailure(String code) {
        // Codes where retrying is pointless — surface to operator instead of looping.
        return PosWire.ERR_UNKNOWN_TERMINAL.equals(code)
            || PosWire.ERR_INVALID_CREDENTIALS.equals(code);
    }

    // ---- WebSocket listener ---------------------------------------------------

    private final class ConnectionWebSocketListener extends WebSocketListener {
        @Override
        public void onOpen(WebSocket webSocket, Response response) {
            if (socket.get() != webSocket) {
                // Not the current attempt (replaced by openSocket() or cancelled) —
                // close it quietly; its onClosed is ignored for the same reason.
                try { webSocket.close(1000, "superseded"); } catch (Exception ignored) {}
                return;
            }
            // openSocket() legitimately runs in RECONNECTING too (a registrar callback
            // that lands after a retry was queued), so accept both — closing a healthy
            // socket here only to reconnect a moment later was pure churn.
            State prev = state.get();
            boolean opened = (prev == State.CONNECTING || prev == State.RECONNECTING)
                    && state.compareAndSet(prev, State.CONNECTED);
            if (!opened) {
                // Stop was called between newWebSocket() and onOpen() — close.
                try { webSocket.close(1000, "stopped before open"); } catch (Exception ignored) {}
                return;
            }
            // A retry still queued from before this attempt succeeded would open a
            // second socket beside this one.
            cancelReconnect();
            linkStats.onOpened(System.currentTimeMillis());
            Log.d(TAG, "Connection socket open (connection " + linkStats.epoch() + ")");
            reconnectAttempt = 0;
            staleDeadlineMs = Long.MAX_VALUE;  // CONNECTED has no progress deadline
            scheduleHeartbeat();
            listener.onConnected();
        }

        @Override
        public void onMessage(WebSocket webSocket, String text) {
            try {
                PosEnvelope env = PosEnvelopeCodec.decode(text);
                listener.onEnvelope(env);
            } catch (PosEnvelopeCodec.PosEnvelopeException e) {
                Log.w(TAG, "Dropping malformed inbound envelope: " + e.getMessage());
            }
        }

        @Override
        public void onMessage(WebSocket webSocket, ByteString bytes) {
            // text-frame protocol; binary is ignored
        }

        @Override
        public void onClosing(WebSocket webSocket, int code, String reason) {
            // POS-18: the proxy (or something on the path) started the close; say which code it sent
            Log.w(TAG, "Connection socket closing by the far end: code=" + code + " reason=" + reason);
            try { webSocket.close(1000, "ack closing"); } catch (Exception ignored) {}
        }

        @Override
        public void onClosed(WebSocket webSocket, int code, String reason) {
            Log.d(TAG, "Connection socket closed: code=" + code + " reason=" + reason);
            if (!socket.compareAndSet(webSocket, null)) {
                // A socket we already replaced or cancelled. It must not drive state:
                // this stale event used to schedule a reconnect beside a healthy
                // connection — and, with one binding per TSN, a bind_conflict park.
                Log.d(TAG, "onClosed for a superseded socket — ignored");
                return;
            }
            cancelHeartbeat();
            if (state.get() == State.STOPPED) return;
            linkStats.onDropped(System.currentTimeMillis(), PosLinkStats.closedReason(code, reason));
            listener.onDisconnected("closed code=" + code + " reason=" + reason);
            scheduleReconnect();
        }

        @Override
        public void onFailure(WebSocket webSocket, Throwable t, Response response) {
            Log.w(TAG, "Connection socket failure: " + t);
            if (!socket.compareAndSet(webSocket, null)) {
                // Superseded/cancelled socket (e.g. the supervisor's or openSocket()'s
                // cancel() delivering Canceled) — see onClosed.
                Log.d(TAG, "onFailure for a superseded socket — ignored");
                return;
            }
            cancelHeartbeat();
            if (state.get() == State.STOPPED) return;
            // The server ANSWERED with an HTTP status instead of upgrading —
            // whatever the code, this token did not get us in. Clear it so the
            // next attempt re-registers (defect 5: token-expiry rejections are
            // the NORMAL reconnect case with 15-minute proxy tokens, and are
            // not guaranteed to arrive as 401/403). The terminal holds its
            // access key, so it can always re-register unattended.
            if (response != null) {
                Log.w(TAG, "Upgrade rejected (HTTP " + response.code() + ") — clearing JWT to force re-registration");
                config.clearJwt();
            }
            String why = "failure: " + (t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage());
            linkStats.onDropped(System.currentTimeMillis(),
                    PosLinkStats.failureReason(t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage()));
            listener.onDisconnected(why);
            scheduleReconnect();
        }

        private void cancelHeartbeat() {
            synchronized (scheduleLock) {
                if (heartbeatTask != null) { heartbeatTask.cancel(false); heartbeatTask = null; }
            }
        }
    }

    // ---- Injected dependencies ------------------------------------------------

    /**
     * Lazy provider of a fresh JWT. Default production impl wraps
     * {@link PosRegistrationClient}; tests may supply an in-memory fake.
     */
    public interface Registrar {
        void register(Callback callback);

        interface Callback {
            void onRegistered(String jwt, long expiresAtMillis, String connectionUrl, int heartbeatIntervalSec);
            void onFailed(String code, String message);
        }
    }

    /**
     * Default {@link Registrar} that constructs a fresh {@link PosRegistrationClient}
     * on each call. Production code uses this; tests typically inject their own.
     */
    public static Registrar defaultRegistrar(PosConfig config, String tsn,
                                              String appVersion, String deviceModel) {
        return callback -> new PosRegistrationClient(config, tsn, appVersion, deviceModel)
                .register(new PosRegistrationClient.RegistrationCallback() {
                    @Override
                    public void onRegistered(String jwt, long expiresAtMillis, String connectionUrl, int heartbeatIntervalSec) {
                        callback.onRegistered(jwt, expiresAtMillis, connectionUrl, heartbeatIntervalSec);
                    }
                    @Override
                    public void onFailed(String code, String message) {
                        callback.onFailed(code, message);
                    }
                });
    }

    // ---- Listener -------------------------------------------------------------

    public interface ConnectionListener {
        /** Socket is open and authenticated. May fire multiple times across reconnects. */
        void onConnected();

        /** Socket dropped. Reconnect is automatic — this is informational. */
        void onDisconnected(String reason);

        /** Inbound envelope received from proxy. */
        void onEnvelope(PosEnvelope env);

        /**
         * Credential-class registration failure (e.g. {@code unknown_terminal},
         * {@code invalid_credentials}). Surfaced for the operator, but the client
         * keeps retrying on a slow cadence ({@link #CREDENTIAL_RETRY_MILLIS}) so a
         * server-side fix (re-issued key, cleared TSN binding) is picked up
         * without an app restart.
         */
        void onTerminalError(String message);
    }
}
