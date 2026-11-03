package castech.emvtxn.pos;

import android.content.Context;
import android.util.Log;

import org.json.JSONObject;

import castech.emvtxn.atm.host.AtmHostService;

/**
 * Owns the lifecycle of POS mode: registration → connection → dispatcher →
 * executor → gateway. Single entry point for MainActivity to start/stop the
 * entire POS stack.
 *
 * <p>Construction is cheap (no I/O); {@link #start()} kicks off the
 * background connection. {@link #stop()} cleanly tears everything down.
 *
 * <p>Usage from MainActivity.onCreate (after AtmHostService is initialized):
 * <pre>
 *   PosConfig posConfig = new PosConfig(this);
 *   if (posConfig.isEnabled()) {
 *       posOrchestrator = new PosOrchestrator(this, posConfig,
 *           atmHostService, terminalSerial, appVersion);
 *       posOrchestrator.start();
 *   }
 * </pre>
 */
public final class PosOrchestrator {

    private static final String TAG = "PosOrchestrator";

    private final Context context;
    private final PosConfig posConfig;
    private final AtmHostService hostService;
    private final AtmHostServiceGateway.UiBridge uiBridge;
    private final String terminalSerial;
    private final String appVersion;
    private final String deviceModel;

    private PosConnectionClient connectionClient;
    private PosCommandDispatcher dispatcher;
    private PosTransactionExecutor executor;
    private PosTerminalGateway gateway;
    private PosResultOutbox outbox;

    private volatile String currentState = "stopped";

    public PosOrchestrator(Context context, PosConfig posConfig, AtmHostService hostService,
                           AtmHostServiceGateway.UiBridge uiBridge,
                           String terminalSerial, String appVersion, String deviceModel) {
        this.context = context.getApplicationContext();
        this.posConfig = posConfig;
        this.hostService = hostService;
        this.uiBridge = uiBridge;
        this.terminalSerial = terminalSerial == null ? "" : terminalSerial;
        this.appVersion = appVersion == null ? "" : appVersion;
        this.deviceModel = deviceModel == null ? "S1F4 PRO" : deviceModel;
    }

    /**
     * Boot the POS stack. Returns immediately — connection happens in background.
     * Safe to call before the host service is fully connected; the connection
     * client will retry as needed.
     */
    public void start() {
        if (connectionClient != null) {
            Log.w(TAG, "start() called but already running");
            return;
        }
        if (!posConfig.hasCredentials()) {
            Log.w(TAG, "POS mode is enabled but credentials (proxy URL / access key) are not configured");
            currentState = "no_credentials";
            return;
        }

        Log.d(TAG, "Starting POS stack: proxy=" + posConfig.getProxyBaseUrl()
                + " tsn=" + terminalSerial);

        gateway = new AtmHostServiceGateway(hostService, uiBridge);
        outbox = new PosResultOutbox(new FileStore(new java.io.File(context.getFilesDir(), OUTBOX_FILE)));

        // ConnectionListener forwards inbound envelopes to the dispatcher
        // and tracks state for UI display.
        PosConnectionClient.ConnectionListener connListener = new PosConnectionClient.ConnectionListener() {
            @Override public void onConnected() {
                Log.d(TAG, "POS connected");
                currentState = "connected";
                // POS-19: a final result the register did not get goes out again on the new connection
                // (the proxy does not ack responses; duplicates are a no-op there, so once per reconnect)
                PosConnectionClient c = connectionClient;
                PosResultOutbox box = outbox;
                if (c == null || box == null) return;
                String flow = box.heldFlowId();
                boolean first = box.heldSends() == 0;
                if (box.redeliver(c::sendText, System.currentTimeMillis()) && first) {
                    // inside the proxy's grace the register's call was still waiting: it has the result now;
                    // past it, a result counted as delivered may not have arrived (POS-20): warn the clerk.
                    // Only the first re-send decides; later ones land after later drops and say nothing.
                    PosRegisterDelivery.afterRedelivery(flow, c.millisSinceLastDrop());
                }
            }
            @Override public void onDisconnected(String reason) {
                Log.d(TAG, "POS disconnected: " + reason);
                currentState = "reconnecting";
                // POS-20: a result that went out just before this drop may have gone into a dead socket
                PosResultOutbox box = outbox;
                if (box != null) box.onDropped(System.currentTimeMillis());
            }
            @Override public void onEnvelope(PosEnvelope env) {
                if (env != null && env.isEventAck()) {
                    // POS-19: the proxy has the redelivered result; the clerk's notice can go
                    PosResultOutbox box = outbox;
                    if (box != null && box.onAck(env.getFlowId())) {
                        PosRegisterDelivery.update(env.getFlowId(), PosRegisterDelivery.Status.ACKNOWLEDGED);
                    }
                    return;
                }
                if (dispatcher != null) dispatcher.dispatch(env);
            }
            @Override public void onTerminalError(String message) {
                Log.e(TAG, "POS terminal error: " + message);
                currentState = "out_of_service:" + message;
            }
        };

        connectionClient = new PosConnectionClient(posConfig,
                PosConnectionClient.defaultRegistrar(posConfig, terminalSerial, appVersion, deviceModel),
                connListener);

        // ResponseSender wraps the connection client so the executor can push responses.
        PosCommandDispatcher.ResponseSender sender = env -> {
            if (connectionClient == null) return false;
            return connectionClient.sendEnvelope(env);
        };

        final PosResultOutbox box = outbox;
        PosTransactionExecutor.Delivery delivery = new PosTransactionExecutor.Delivery() {
            @Override public int connectionEpoch() {
                PosConnectionClient c = connectionClient;
                return c == null ? 0 : c.connectionEpoch();
            }
            @Override public long millisSinceLastDrop() {
                PosConnectionClient c = connectionClient;
                return c == null ? Long.MAX_VALUE : c.millisSinceLastDrop();
            }
            @Override public void hold(PosEnvelope env) {
                box.hold(env, System.currentTimeMillis());
            }
            @Override public void watch(PosEnvelope env) {
                box.watch(env, System.currentTimeMillis());
            }
        };
        executor = new PosTransactionExecutor(gateway, sender, delivery);

        PosCommandDispatcher.InfoProvider infoProvider = new PosCommandDispatcher.InfoProvider() {
            @Override public JSONObject buildInfoResponse() {
                JSONObject info = new JSONObject();
                try {
                    info.put("app_version", appVersion);
                    info.put("device_model", deviceModel);
                    info.put("tsn", terminalSerial);
                    info.put("state", currentState);
                    info.put("ready", gateway != null && gateway.isReady());
                    info.put("not_ready_reason", gateway == null ? "" : gateway.getNotReadyReason());
                    info.put("pending_reversals", gateway == null ? 0 : gateway.getPendingReversalCount());
                } catch (Exception ignored) {}
                return info;
            }
            @Override public int getPendingReversalCount() {
                return gateway == null ? 0 : gateway.getPendingReversalCount();
            }
        };

        dispatcher = new PosCommandDispatcher(sender, executor, infoProvider);

        currentState = "connecting";
        connectionClient.start();
        Log.d(TAG, "POS stack started");
    }

    public void stop() {
        stop("client stopped");
    }

    /** Stop, telling the proxy why in the close frame (e.g. "app closing", "POS settings changed"). */
    public void stop(String reason) {
        Log.d(TAG, "Stopping POS stack: " + reason);
        if (connectionClient != null) {
            connectionClient.stop(reason);
            connectionClient = null;
        }
        dispatcher = null;
        executor = null;
        gateway = null;
        outbox = null;   // the file stays; the next start restores it
        currentState = "stopped";
    }

    /** POS-19: the held undelivered result, kept in the app's files directory. */
    static final String OUTBOX_FILE = "pos-undelivered-result.json";

    /** {@link PosResultOutbox.Store} on one small file, written through a temp file and a rename. */
    static final class FileStore implements PosResultOutbox.Store {
        private final java.io.File file;

        FileStore(java.io.File file) { this.file = file; }

        @Override public String load() {
            if (!file.exists()) return null;
            try {
                byte[] b = new byte[(int) file.length()];
                try (java.io.FileInputStream in = new java.io.FileInputStream(file)) {
                    int off = 0;
                    while (off < b.length) {
                        int n = in.read(b, off, b.length - off);
                        if (n < 0) break;
                        off += n;
                    }
                }
                return new String(b, java.nio.charset.StandardCharsets.UTF_8);
            } catch (java.io.IOException e) {
                Log.w(TAG, "outbox read failed: " + e.getMessage());
                return null;
            }
        }

        @Override public void save(String json) {
            if (json == null) {
                if (file.exists() && !file.delete()) Log.w(TAG, "outbox delete failed");
                return;
            }
            java.io.File tmp = new java.io.File(file.getPath() + ".tmp");
            try {
                try (java.io.FileOutputStream out = new java.io.FileOutputStream(tmp)) {
                    out.write(json.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    out.getFD().sync();
                }
                if (!tmp.renameTo(file)) Log.w(TAG, "outbox rename failed");
            } catch (java.io.IOException e) {
                Log.w(TAG, "outbox write failed: " + e.getMessage());
            }
        }
    }

    /** Current high-level state for UI display. */
    public String getState() { return currentState; }

    public boolean isRunning() { return connectionClient != null; }
}
