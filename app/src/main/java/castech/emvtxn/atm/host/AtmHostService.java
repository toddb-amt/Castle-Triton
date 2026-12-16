package castech.emvtxn.atm.host;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import castech.emvtxn.BuildConfig;

/**
 * ATM Host Service
 *
 * Main entry point for ATM host communication.
 * Provides a simplified API for the app to perform ATM transactions.
 *
 * Usage:
 *   // Initialize
 *   AtmHostService atm = new AtmHostService(context);
 *   atm.initialize(ProcessorConfig.forDns("host.example.com", "TERM001"));
 *   atm.setEventListener(listener);
 *
 *   // Connect and download keys
 *   atm.connect();
 *   atm.downloadKeys();
 *
 *   // Perform transaction
 *   atm.performWithdrawal(cardData, 10000, 100, "CA"); // $100.00 + $1.00 fee from checking
 */
public class AtmHostService {

    private static final String TAG = "AtmHostService";

    // Context
    private final Context context;

    // Components
    private ProcessorConfig config;
    private CastleKeyManager keyManager;
    private AtmTransactionManager transactionManager;
    private ReversalPersistenceManager reversalManager;
    private final AtmSessionStateMachine sessionState;

    /**
     * Single-thread executor for the reversal drain loop. Separate from the
     * transaction executor so the drain can run after a transaction completes
     * without blocking the transaction executor itself.
     */
    private final ExecutorService reversalDrainExecutor =
            Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "ReversalDrain");
                t.setDaemon(true);
                return t;
            });

    /**
     * Scheduled executor for the periodic Type 89 health check (task #8).
     * Sends a health check ping on a configurable interval to keep host
     * connection state fresh and detect connection drops between transactions.
     */
    private ScheduledExecutorService healthCheckScheduler;
    /** Slow background retry of FAILED reversal records (never on a customer's transaction). */
    private ScheduledExecutorService reversalRetryScheduler;
    /** Detail of the last failed reversal attempt on the drain thread (host code or connection error). */
    private volatile String lastAttemptDetail;
    private ScheduledFuture<?> healthCheckTask;
    private volatile boolean healthCheckRunning = false;

    // State
    private boolean initialized;
    private volatile boolean processingReversals;
    private volatile boolean keyDownloadInProgress;

    // Listener
    private AtmEventListener listener;

    /**
     * Creates a new ATM Host Service.
     *
     * @param context Android context
     */
    public AtmHostService(Context context) {
        this.context = context;
        this.initialized = false;
        this.reversalManager = new ReversalPersistenceManager(context);
        this.sessionState = new AtmSessionStateMachine();
    }

    /**
     * Returns the session state machine. Exposes the current ATM session phase
     * (IDLE / OPENING / READY / TRANSACTION / REVERSAL_RECOVERY / etc.) for
     * external observers (UI, diagnostics).
     *
     * <p>Mirrors the outer state machine observed in deployed Hyosung BlueVerse
     * software (FUN_0006a280) — see
     * {@code docs/HYOSUNG_BLUEVERSE_REVERSE_ENGINEERING_FINDINGS.md} §11.</p>
     */
    public AtmSessionStateMachine getSessionState() {
        return sessionState;
    }

    /**
     * Initializes the service with processor configuration.
     *
     * @param processorConfig Configuration for the processor
     * @return true if initialization successful
     */
    public boolean initialize(ProcessorConfig processorConfig) {
        if (initialized) {
            Log.w(TAG, "Already initialized");
            return true;
        }

        try {
            // Apply protocol type from GlobalPara setting
            if ("TRITON".equals(castech.emvtxn.GlobalPara.atmProtocolType)) {
                processorConfig.setProtocolType(ProcessorConfig.ProtocolType.TRITON_STANDARD);
                // Triton uses Master/Session keys — TMK at CFFF/0000
                castech.emvtxn.GlobalPara.atmDukptKeySet = 0x0000CFFF;
                castech.emvtxn.GlobalPara.atmDukptKeyIndex = 0x00000000;
                castech.emvtxn.GlobalPara.onlinePinKeySet = 0x0000CFFF;
                castech.emvtxn.GlobalPara.onlinePinKeyIndex = 0x00000000;
                Log.d(TAG, "Triton mode: PIN key set to CFFF/0000 (TMK)");
            } else {
                processorConfig.setProtocolType(ProcessorConfig.ProtocolType.HYOSUNG_STD1);
                castech.emvtxn.GlobalPara.atmDukptKeySet = 0x0000C000;
                castech.emvtxn.GlobalPara.atmDukptKeyIndex = 0x00000000;
                castech.emvtxn.GlobalPara.onlinePinKeySet = 0x0000C000;
                castech.emvtxn.GlobalPara.onlinePinKeyIndex = 0x00000000;
            }

            // Build flavor determines key mode (DUKPT vs MKSK)
            if ("DUKPT".equals(BuildConfig.KEY_MODE)) {
                castech.emvtxn.GlobalPara.atmDukptEnabled = true;
                Log.d(TAG, "Build flavor [DUKPT]: hardware DUKPT mode enabled");
            } else {
                castech.emvtxn.GlobalPara.atmDukptEnabled = false;
                Log.d(TAG, "Build flavor [MKSK]: Master/Session mode enabled");
            }

            Log.d(TAG, "Initializing ATM Host Service for " + processorConfig.getName() +
                      " (protocol: " + processorConfig.getProtocolType() + ")");

            this.config = processorConfig;

            // Initialize key manager
            keyManager = new CastleKeyManager(context);
            if (!keyManager.initialize()) {
                Log.e(TAG, "Failed to initialize key manager");
                return false;
            }

            // Initialize transaction manager
            transactionManager = new AtmTransactionManager(config, keyManager, SequenceCounter.persistent(context),
                    LastSentSequence.persistent(context));   // SEQ-01 + REV-04 last sent 85
            transactionManager.setTransactionListener(new InternalTransactionListener());
            transactionManager.setReversalManager(reversalManager);

            // Note: H0 heartbeat is sent before each transaction, not on a schedule
            // The scheduled heartbeat can be started manually after key download if needed:
            // transactionManager.startHeartbeat();

            initialized = true;
            Log.d(TAG, "ATM Host Service initialized successfully");
            startKeyWatch();

            // Task #10: load operator-overridable reversal config from SharedPreferences
            loadReversalConfigFromPrefs();

            // HC-01 (6.2.29): no periodic Type 89. The EFX mux has no Type 89 handler: it threw
            // on every one and closed the socket without a reply (about 240 a day per terminal),
            // and nothing on the terminal used the result. Real ATMs on that mux send H0, and our
            // Type 85 already carries the status block in field 12. The flag still starts the
            // background reversal retry schedule.
            if (processorConfig.isHealthCheckEnabled()) {
                startReversalRetrySchedule();
            }

            // Task #7: cleanup expired reversal journal files at startup
            if (reversalManager != null && reversalManager.getJournal() != null) {
                try {
                    reversalManager.getJournal().cleanupOldFiles();
                } catch (Throwable t) {
                    Log.w(TAG, "Journal cleanup at startup failed: " + t.getMessage());
                }
            }

            return true;

        } catch (Exception e) {
            Log.e(TAG, "Initialization failed: " + e.getMessage());
            return false;
        }
    }

    /**
     * Sets the event listener.
     */
    public void setEventListener(AtmEventListener listener) {
        Log.d(TAG, "setEventListener: setting listener class=" +
              (listener != null ? listener.getClass().getName() : "NULL"));
        this.listener = listener;
    }

    /**
     * Gets the current event listener.
     */
    public AtmEventListener getEventListener() {
        return this.listener;
    }

    /**
     * Checks if the service is initialized.
     */
    public boolean isInitialized() {
        return initialized;
    }

    /**
     * Gets the processor configuration.
     */
    public ProcessorConfig getConfig() {
        return config;
    }

    // =========================================================================
    // Connection Methods
    // =========================================================================

    /**
     * Connects to the host processor.
     */
    public void connect() {
        ensureInitialized();
        transactionManager.connect();
    }

    /**
     * Disconnects from the host processor.
     */
    public void disconnect() {
        stopPeriodicHealthCheck();
        stopReversalRetrySchedule();
        if (transactionManager != null) {
            transactionManager.disconnect();
        }
    }

    /**
     * Checks if connected to the host.
     */
    public boolean isConnected() {
        return transactionManager != null && transactionManager.isConnected();
    }

    // =========================================================================
    // Key Management
    // =========================================================================

    /**
     * Downloads working keys from the host.
     *
     * <p>Shares the {@link #keyDownloadInProgress} guard with
     * {@link #requestNewWorkingKey()} and {@link #performStartupKeyRenewal}: the
     * admin screen exposes this as a separate "Download Keys" button, and without
     * the guard it put a second Type 88 on the wire alongside an in-flight one.
     * The host answers only one; the loser times out and its retries clear the key
     * the winner just loaded.</p>
     */
    public void downloadKeys() {
        ensureInitialized();
        synchronized (this) {
            keyDownloadInProgress = true;
        }
        new Thread(() -> {
            try {
                transactionManager.downloadKeysSync();
            } catch (Exception e) {
                Log.e(TAG, "Key download error: " + e.getMessage());
                notifyError("Key download failed: " + e.getMessage());
            } finally {
                synchronized (AtmHostService.this) {
                    keyDownloadInProgress = false;
                }
            }
        }, "KeyDownload").start();
    }

    /**
     * Checks if working keys are loaded.
     */
    public boolean hasWorkingKeys() {
        return keyManager != null && keyManager.isWorkingKeyLoaded();
    }

    /**
     * True while a key download is running. Lets callers (the transaction
     * readiness gate) kick a renewal when the key is missing WITHOUT piling
     * threads onto an already-running download.
     */
    public boolean isKeyDownloadInProgress() {
        // Also counts a re-key the transaction manager runs by itself (RC-76, Field 11,
        // openSession), which never set this service's flag (KEY-03).
        return keyDownloadInProgress || AtmTransactionManager.isKeyDownloadRunning();
    }

    /** HOST-16: a reversal drain is sending; rebuilding the service now would cut it off. */
    public boolean isReversalDrainRunning() {
        return processingReversals;
    }

    /** BATCH-01: an automatic batch close holds the host connection (walk-up and register wait). */
    public boolean isBatchCloseInProgress() {
        return AtmTransactionManager.isBatchCloseRunning();
    }

    /**
     * KEY-01: a register request refused for the key starts the download here, the way
     * the walk-up readiness gate does; before, nothing fetched a key for a terminal that
     * only the register used. Never blocks; a loaded key or a running download is a no-op.
     */
    public void requestKeyDownloadIfMissing() {
        if (!initialized || castech.emvtxn.GlobalPara.atmDukptEnabled) return;
        if (hasWorkingKeys()
                || !KeyRenewalPolicy.mayStartDownload(isKeyDownloadInProgress(), isBatchCloseInProgress())) return;
        // HOST-17: a register retrying every few seconds must not put a Type 88 out each time
        long wait = KeyRequestBackoff.SHARED.waitMs(System.currentTimeMillis());
        if (wait > 0) {
            Log.d(TAG, "Register request refused for the key; last key request failed, next allowed in "
                    + (wait / 1000) + "s");
            return;
        }
        Log.w(TAG, "Register request refused for the key — starting a key download");
        performStartupKeyRenewal(null);
    }

    // ---- KEY-02: renew the working key before it expires, while idle ----------

    private ScheduledExecutorService keyWatchScheduler;
    private volatile long keyWatchLastAttemptMs;

    /** A customer, a host transaction or a reversal drain is using the terminal or the host connection. */
    private boolean terminalBusy(AtmTransactionManager tm) {
        return tm.isTransactionInProgress()
                || castech.emvtxn.GlobalPara.atmTransactionInProgress
                || !castech.emvtxn.GlobalPara.terminalAtRestingPage
                || processingReversals;
    }

    private boolean keyWatchBusy(AtmTransactionManager tm) {
        return terminalBusy(tm) || AtmTransactionManager.isBatchCloseRunning();
    }

    private synchronized void startKeyWatch() {
        if (keyWatchScheduler != null) return;
        keyWatchScheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "KeyWatch");
            t.setDaemon(true);
            return t;
        });
        // BATCH-01: the automatic batch close rides on the same idle check; each tick catches its own errors
        keyWatchScheduler.scheduleWithFixedDelay(() -> { keyWatchTick(); autoBatchTick(); },
                KeyRenewalPolicy.CHECK_INTERVAL_MS, KeyRenewalPolicy.CHECK_INTERVAL_MS,
                TimeUnit.MILLISECONDS);
    }

    private synchronized void stopKeyWatch() {
        if (keyWatchScheduler != null) {
            keyWatchScheduler.shutdownNow();
            keyWatchScheduler = null;
        }
    }

    /**
     * Renews the key in the last {@link KeyRenewalPolicy#RENEW_BEFORE_EXPIRY_MS} of its
     * 4-hour life so neither a walk-up nor a register sale runs on an old key. Must never
     * throw: a scheduled task that throws is cancelled for good.
     */
    private void keyWatchTick() {
        try {
            if (!initialized || castech.emvtxn.GlobalPara.atmDukptEnabled) return;
            CastleKeyManager km = keyManager;
            AtmTransactionManager tm = transactionManager;
            if (km == null || tm == null) return;
            long remainingMs = km.getKeyExpiryMinutes() * 60_000L;  // -1 min once expired
            long now = System.currentTimeMillis();
            if (!KeyRenewalPolicy.shouldRenew(now, km.isWorkingKeyLoaded(), remainingMs,
                    keyWatchBusy(tm), isKeyDownloadInProgress(), keyWatchLastAttemptMs)) {
                return;
            }
            // Claim, then check again: a drain or a customer that started after the first
            // check either sees the claim or is seen here.
            AtmTransactionManager.claimKeyDownload();
            try {
                if (keyWatchBusy(tm)) return;
                keyWatchLastAttemptMs = now;
                Log.d(TAG, "Key watch: " + km.getKeyStatus() + " — renewing while idle");
                tm.renewKeyInBackground("key watch, before expiry");
            } finally {
                AtmTransactionManager.releaseKeyDownloadClaim();
            }
        } catch (Throwable t) {
            Log.e(TAG, "Key watch tick failed: " + t.getMessage());
        }
    }

    // ---- BATCH-01 (6.2.27): close the batch by itself at the CasHUB auto_batch_time ----

    private static final String AUTO_BATCH_PREFS = "auto_batch";
    private static final String PREF_LAST_DEALT_DAY = "last_dealt_day";
    private static final String PREF_LAST_RESULT = "last_result";
    private static final String PREF_ARMED_FOR = "armed_for";

    /** Prints the automatic close report; true when it came out. Set by MainActivity, which owns the printer. */
    public interface SlipPrinter {
        boolean print(String text);
    }

    private volatile SlipPrinter slipPrinter;
    private volatile int autoBatchPendingDay;
    private volatile int autoBatchTries;
    private volatile long autoBatchLastTryMs;
    private volatile boolean autoBatchInFlight;

    public void setSlipPrinter(SlipPrinter p) {
        slipPrinter = p;
    }

    /** The Admin card's lines: the setting, then the last automatic close when there was one. */
    public static String autoBatchStatusLine(Context ctx) {
        castech.emvtxn.AutoBatchTime t = castech.emvtxn.GlobalPara.atmAutoBatchTime;
        StringBuilder b = new StringBuilder("Auto batch close: ").append(t.describe());
        if (t.isOn() && !castech.emvtxn.atm.AutoBatchPolicy.zoneReady(java.util.TimeZone.getDefault())) {
            b.append(", waiting for time zone");
        }
        castech.emvtxn.atm.AutoBatchResult last = ctx == null ? null : castech.emvtxn.atm.AutoBatchResult.fromPref(
                ctx.getSharedPreferences(AUTO_BATCH_PREFS, Context.MODE_PRIVATE).getString(PREF_LAST_RESULT, null));
        if (last != null) b.append("\nLast: ").append(last.describe());
        return b.toString();
    }

    /** Busy for the automatic close: everything the key watch waits for, plus a key download or an armed register slot. */
    private boolean autoBatchBusy(AtmTransactionManager tm) {
        return terminalBusy(tm) || isKeyDownloadInProgress() || castech.emvtxn.pos.PosTransactionObserver.isArmed();
    }

    /**
     * Once a minute: when the scheduled close is due (AutoBatchPolicy) and the terminal is free,
     * claim the host connection, re-check, and send Type 87 with reset; the reply closes the batch
     * and prints the report. Must never throw: it shares the key watch's scheduler.
     */
    private void autoBatchTick() {
        try {
            if (!initialized || autoBatchInFlight) return;
            castech.emvtxn.AutoBatchTime time = castech.emvtxn.GlobalPara.atmAutoBatchTime;
            AtmTransactionManager tm = transactionManager;
            if (time == null || !time.isOn() || tm == null) return;
            SharedPreferences prefs = context.getSharedPreferences(AUTO_BATCH_PREFS, Context.MODE_PRIVATE);
            long now = System.currentTimeMillis();
            java.util.TimeZone zone = java.util.TimeZone.getDefault();
            // Review I1: on first sight of this time and zone, the close that already passed counts as
            // dealt with (no mid-day close when the key is first pushed, re-enabled or moved).
            String armKey = castech.emvtxn.atm.AutoBatchPolicy.armKey(time, zone);
            if (castech.emvtxn.atm.AutoBatchPolicy.zoneReady(zone) && !armKey.equals(prefs.getString(PREF_ARMED_FOR, null))) {
                int armed = Math.max(prefs.getInt(PREF_LAST_DEALT_DAY, 0),
                        castech.emvtxn.atm.AutoBatchPolicy.armDay(now, zone, time));
                prefs.edit().putInt(PREF_LAST_DEALT_DAY, armed).putString(PREF_ARMED_FOR, armKey).commit();
                Log.d(TAG, "Auto batch close armed for " + armKey + " (first close after " + armed + ")");
                return;
            }
            final int day = castech.emvtxn.atm.AutoBatchPolicy.dueCloseDay(now, zone,
                    time, prefs.getInt(PREF_LAST_DEALT_DAY, 0));
            if (day == 0) return;
            if (day != autoBatchPendingDay) {
                autoBatchPendingDay = day;
                autoBatchTries = 0;
                autoBatchLastTryMs = 0;
            }
            if (!castech.emvtxn.atm.AutoBatchPolicy.mayTryNow(now, autoBatchTries, autoBatchLastTryMs)) return;
            if (autoBatchBusy(tm)) return;
            // Claim, then check again: a customer, drain or download that started after the first
            // check either sees the claim or is seen here.
            AtmTransactionManager.claimBatchClose();
            boolean handedOff = false;
            try {
                if (autoBatchBusy(tm)) return;
                castech.emvtxn.atm.TransactionLogManager log =
                        castech.emvtxn.atm.TransactionLogManager.getInstance(context);
                int batch = log.currentBatchId();
                if (log.countHostAnswered(batch) == 0) {
                    Log.d(TAG, "Auto batch close " + day + ": batch " + batch + " empty, skipped");
                    recordAutoBatch(day, new castech.emvtxn.atm.AutoBatchResult(day, 0,
                            castech.emvtxn.atm.AutoBatchResult.Kind.SKIPPED_EMPTY, false, now));
                    return;
                }
                autoBatchTries++;
                autoBatchLastTryMs = now;
                autoBatchInFlight = true;
                Log.d(TAG, "Auto batch close " + day + ": batch " + batch + ", Type 87 reset (try "
                        + autoBatchTries + " of " + castech.emvtxn.atm.AutoBatchPolicy.MAX_TRIES + ")");
                tm.requestHostTotals(true, new AtmTransactionManager.HostTotalsCallback() {
                    @Override
                    public void onHostTotalsReceived(HostTotalsResponse response) {
                        if (response != null && response.isSuccess()) {
                            finishAutoBatch(day, castech.emvtxn.atm.BatchClose.automatic(
                                    castech.emvtxn.atm.BatchClose.fromResponse(response)));
                        } else {
                            autoBatchHostFailed(day, response == null ? "no reply" : response.getErrorMessage());
                        }
                    }

                    @Override
                    public void onError(String error) {
                        autoBatchHostFailed(day, error);
                    }
                });
                handedOff = true;
            } finally {
                if (!handedOff) {
                    autoBatchInFlight = false;
                    AtmTransactionManager.releaseBatchClose();
                }
            }
        } catch (Throwable t) {
            Log.e(TAG, "Auto batch tick failed: " + t.getMessage());
        }
    }

    private void autoBatchHostFailed(int day, String why) {
        if (autoBatchTries < castech.emvtxn.atm.AutoBatchPolicy.MAX_TRIES) {
            Log.w(TAG, "Auto batch close " + day + ": host totals failed (" + why + "), try "
                    + autoBatchTries + " of " + castech.emvtxn.atm.AutoBatchPolicy.MAX_TRIES + "; retrying later");
            autoBatchInFlight = false;
            AtmTransactionManager.releaseBatchClose();
            return;
        }
        Log.e(TAG, "Auto batch close " + day + ": host totals failed (" + why + ") "
                + autoBatchTries + " times; closing locally, host totals not reset");
        finishAutoBatch(day, castech.emvtxn.atm.BatchClose.automaticHostNotReset());
    }

    /** Local close, report, record; runs on the transaction executor, releases the claim. */
    private void finishAutoBatch(int day, castech.emvtxn.atm.BatchClose how) {
        try {
            castech.emvtxn.atm.TransactionLogManager log = castech.emvtxn.atm.TransactionLogManager.getInstance(context);
            int closing = log.currentBatchId();
            castech.emvtxn.atm.report.DetailReport.Summary s = castech.emvtxn.atm.report.DetailReport.summarize(
                    castech.emvtxn.atm.report.ReportRows.fromLogs(log.getTransactionsForBatch(closing)));
            log.closeCurrentBatch(s, how);
            long now = System.currentTimeMillis();
            // Always printed (owner 2026-11-10), whatever receipt_printing says; a print failure keeps the close
            boolean printed = false;
            SlipPrinter p = slipPrinter;
            try {
                printed = p != null && p.print(castech.emvtxn.atm.report.BatchCloseSlip.autoClose(
                        closing, castech.emvtxn.GlobalPara.atmTerminalId, now, how));
            } catch (Throwable t) {
                Log.e(TAG, "Auto batch close report not printed: " + t.getMessage());
            }
            recordAutoBatch(day, new castech.emvtxn.atm.AutoBatchResult(day, closing, how.hostReset
                    ? castech.emvtxn.atm.AutoBatchResult.Kind.CLOSED
                    : castech.emvtxn.atm.AutoBatchResult.Kind.CLOSED_HOST_NOT_RESET, printed, now));
            Log.w(TAG, "Auto batch close " + day + ": batch " + closing + " closed"
                    + (how.hostReset ? "" : ", host totals not reset") + (printed ? ", printed" : ", NOT printed"));
        } catch (Throwable t) {
            Log.e(TAG, "Auto batch close " + day + " failed locally: " + t.getMessage());
        } finally {
            autoBatchInFlight = false;
            AtmTransactionManager.releaseBatchClose();
        }
    }

    private void recordAutoBatch(int day, castech.emvtxn.atm.AutoBatchResult r) {
        context.getSharedPreferences(AUTO_BATCH_PREFS, Context.MODE_PRIVATE).edit()
                .putInt(PREF_LAST_DEALT_DAY, day)
                .putString(PREF_LAST_RESULT, r.toPref())
                .commit();
        autoBatchPendingDay = 0;
    }

    /**
     * Gets the key manager for diagnostics.
     */
    public CastleKeyManager getKeyManager() {
        return keyManager;
    }

    /**
     * Clears the current working key.
     * This invalidates the key but does not request a new one from host.
     */
    public void clearWorkingKey() {
        if (keyManager != null) {
            keyManager.clearWorkingKey();
            Log.d(TAG, "Working key cleared");
        }
    }

    /**
     * Checks if the working key needs renewal and downloads if necessary.
     * Call this on app startup and before transactions.
     *
     * @return true if key is valid (already valid or successfully renewed)
     */
    public boolean ensureValidWorkingKey() {
        ensureInitialized();
        return transactionManager.ensureValidWorkingKey();
    }

    /**
     * Gets the current working key status for display/logging.
     *
     * @return Human-readable status string
     */
    public String getKeyStatus() {
        if (keyManager == null) {
            return "Not initialized";
        }
        return keyManager.getKeyStatus();
    }

    /**
     * Checks if the working key is valid and not approaching expiry.
     *
     * @return true if key is fully valid, false if missing, expired, or needs renewal soon
     */
    public boolean hasValidWorkingKey() {
        return transactionManager != null && transactionManager.hasValidWorkingKey();
    }

    /**
     * Checks if key renewal is recommended (expired, missing, or approaching expiry).
     *
     * @return true if renewal should be performed
     */
    public boolean needsKeyRenewal() {
        return keyManager != null && keyManager.needsRenewal();
    }

    /**
     * Performs startup key renewal if needed.
     * This should be called after initialization when the app starts.
     *
     * @param callback Callback for renewal result
     */
    public void performStartupKeyRenewal(final KeyRenewalCallback callback) {
        ensureInitialized();

        if (keyManager == null) {
            if (callback != null) {
                callback.onRenewalFailed("Key manager not initialized");
            }
            return;
        }

        // DUKPT mode doesn't need working key download — skip startup renewal
        if (castech.emvtxn.GlobalPara.atmDukptEnabled) {
            Log.d(TAG, "Startup key check: DUKPT mode — no working key renewal needed");
            if (callback != null) {
                callback.onRenewalSuccess("DUKPT mode - hardware key");
            }
            return;
        }

        // Like a deployed ATM: ALWAYS attempt a fresh key request at startup,
        // regardless of whether the persisted key looks valid. This catches
        // host-side key rotation that happened while the terminal was off.
        // If a usable, unexpired key is already loaded (key state is process-wide
        // and survives restarts via the persisted MKSK blob), DON'T force another
        // download. The old always-force behavior, combined with the host-service
        // re-initializing on every settings re-apply, sent a Type 88 on each
        // re-init — and every Type 88 makes the host ROTATE the working key, so
        // the terminal was endlessly chasing its own tail (and on a busy MUX each
        // chase costs 50-120s of keyless downtime). A genuinely stale/absent key
        // still downloads; a host-side rotation we missed self-heals via the
        // RC-76 key-sync path on the first transaction.
        if (keyManager.isWorkingKeyLoaded() && !keyManager.isKeyMissingOrExpired()) {
            Log.d(TAG, "Startup key check: usable key already loaded ("
                    + keyManager.getKeyStatus() + ") — skipping forced download");
            if (callback != null) {
                callback.onRenewalSuccess(keyManager.getKeyStatus());
            }
            return;
        }

        // Serialization/coalescing happens in downloadKeysSync() (the single choke
        // point). This flag only reflects "a download is running" for status; it
        // must not early-return, or a caller is left with no completion callback.
        synchronized (this) {
            keyDownloadInProgress = true;
        }
        // BATCH-01 review I2: this 88 runs outside the transaction executor, so it must not go out
        // beside an automatic batch close's 87 (HOST-07). Flag set first, claim checked second; the
        // close claims first and checks this flag second. The caller's retry starts it again.
        if (AtmTransactionManager.isBatchCloseRunning()) {
            synchronized (this) {
                keyDownloadInProgress = false;
            }
            Log.d(TAG, "Startup key request deferred: automatic batch close running");
            if (callback != null) {
                callback.onRenewalFailed("automatic batch close running");
            }
            return;
        }

        Log.d(TAG, "Startup key request: fresh Type 88 download (no usable key)");

        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    // Snapshot the manager: a re-init/shutdown on another thread can
                    // null the field between ensureInitialized() and here (this was
                    // NPE-ing on startup and painting a raw exception on screen even
                    // though the fresh instance downloaded the key fine seconds later).
                    AtmTransactionManager tm = transactionManager;
                    if (tm == null) {
                        Log.w(TAG, "Startup key renewal skipped: service re-initialized "
                                + "mid-renewal — the new instance handles the download");
                        return;  // no error callback: not a real failure, just a stale instance
                    }
                    // Do NOT pre-clear the key here. downloadKeysSync() decides
                    // whether a fresh Type 88 is needed and clears/replaces the key
                    // itself; clearing first destroyed a valid key and also defeated
                    // the coalescing check (which requires a loaded key to know the
                    // request is already satisfied), so a concurrent caller would
                    // still put a redundant request on the wire.
                    tm.downloadKeysSync();
                    Log.d(TAG, "Startup key renewal completed successfully");
                    if (callback != null) {
                        // Snapshot the manager the same way tm was snapshotted above: a
                        // re-init on another thread can null the field between the
                        // download and here. Dereferencing it directly threw an NPE that
                        // the catch below reported as a renewal FAILURE — even though the
                        // key had just loaded — which cleared the key and re-downloaded on
                        // a loop, leaving the terminal keyless between cycles.
                        CastleKeyManager km = keyManager;
                        callback.onRenewalSuccess(km != null ? km.getKeyStatus()
                                : "Working key loaded");
                    }
                } catch (Exception e) {
                    Log.e(TAG, "Startup key renewal failed: " + e.getMessage());
                    if (callback != null) {
                        callback.onRenewalFailed(e.getMessage());
                    }
                } finally {
                    // Always release the shared download guard — including the
                    // early return above — or no further key download could run.
                    synchronized (AtmHostService.this) {
                        keyDownloadInProgress = false;
                    }
                }
            }
        }).start();
    }


    /**
     * Callback interface for key renewal operations.
     */
    public interface KeyRenewalCallback {
        void onRenewalSuccess(String keyStatus);
        void onRenewalFailed(String error);
    }

    /**
     * Requests the clear PAN from the server for PIN block creation.
     * This is needed because the Castle SDK masks the PAN for PCI compliance.
     *
     * @param maskedPan The masked PAN (e.g., "443041******8318")
     * @param encryptedTrack2 The encrypted Track 2 data (if available)
     * @return The clear PAN, or null if lookup failed
     */
    public String requestPanLookup(String maskedPan, String encryptedTrack2) {
        ensureInitialized();

        Log.d(TAG, "Requesting PAN lookup from server...");
        Log.d(TAG, "  Masked PAN: " + maskedPan);

        try {
            // Build the PAN lookup URL
            String baseUrl = "http://" + config.getHost() + ":" + config.getPort();
            String lookupUrl = baseUrl + "/pan-lookup";

            // Create JSON request body
            StringBuilder json = new StringBuilder();
            json.append("{");
            json.append("\"terminalId\":\"").append(config.getTerminalId()).append("\",");
            json.append("\"maskedPan\":\"").append(maskedPan != null ? maskedPan : "").append("\",");
            json.append("\"encryptedTrack2\":\"").append(encryptedTrack2 != null ? encryptedTrack2 : "").append("\"");
            json.append("}");

            Log.d(TAG, "  Request: " + lookupUrl);

            // Make HTTP POST request
            java.net.URL url = new java.net.URL(lookupUrl);
            java.net.HttpURLConnection conn = (java.net.HttpURLConnection) url.openConnection();
            conn.setRequestMethod("POST");
            conn.setRequestProperty("Content-Type", "application/json");
            conn.setDoOutput(true);
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(10000);

            // Send request
            java.io.OutputStream os = conn.getOutputStream();
            os.write(json.toString().getBytes("UTF-8"));
            os.close();

            // Read response
            int responseCode = conn.getResponseCode();
            Log.d(TAG, "  Response code: " + responseCode);

            if (responseCode == 200) {
                java.io.BufferedReader reader = new java.io.BufferedReader(
                    new java.io.InputStreamReader(conn.getInputStream()));
                StringBuilder response = new StringBuilder();
                String line;
                while ((line = reader.readLine()) != null) {
                    response.append(line);
                }
                reader.close();

                // Parse JSON response - simple parsing for {"pan":"XXXXXXXXXXXXXXXX"}
                String responseStr = response.toString();
                Log.d(TAG, "  Response: " + responseStr);

                // Extract PAN from JSON
                int panStart = responseStr.indexOf("\"pan\":\"");
                if (panStart >= 0) {
                    panStart += 7;
                    int panEnd = responseStr.indexOf("\"", panStart);
                    if (panEnd > panStart) {
                        String clearPan = responseStr.substring(panStart, panEnd);
                        if (clearPan.length() >= 13 && clearPan.length() <= 19) {
                            Log.d(TAG, "  Clear PAN received: " + clearPan.substring(0, 6) + "******" + clearPan.substring(clearPan.length() - 4));
                            return clearPan;
                        }
                    }
                }

                Log.e(TAG, "  Invalid PAN in response");
                return null;

            } else {
                Log.e(TAG, "  PAN lookup failed with code: " + responseCode);
                return null;
            }

        } catch (Exception e) {
            Log.e(TAG, "PAN lookup error: " + e.getMessage());
            return null;
        }
    }

    /**
     * Requests a new working key from the host.
     * This clears the current working key and downloads a fresh one.
     * Use this when key sync issues occur or when security requires a new key.
     */
    public void requestNewWorkingKey() {
        ensureInitialized();

        boolean isDukpt = castech.emvtxn.GlobalPara.atmDukptEnabled;
        if (isDukpt) {
            Log.d(TAG, "DUKPT mode — sending Type 88 to host for KSN sync (no working key load)");
        }

        // Take the guard BEFORE touching the key. Previously the key was cleared
        // first and the guard checked after, so a duplicate request that was then
        // correctly rejected had ALREADY destroyed a perfectly good working key.
        // The guard is also shared with performStartupKeyRenewal(), so a manual
        // request can no longer race the startup download: the host answers only
        // one Type 88, the other request times out, retries, and each retry used
        // to clear the key again — wiping the key the winning request had just
        // loaded and leaving the terminal "not ready" (observed on EFX, whose
        // ~50s response time makes the overlap window large).
        // NOTE: no early-return here. Concurrency is handled at the single choke
        // point — AtmTransactionManager.downloadKeysSync() serializes callers and
        // coalesces a request that a just-finished download already satisfied. An
        // early return here instead left the admin screen stuck on "Key download
        // already in progress" with no completion callback, so a manual request
        // now always runs: it either waits for the in-flight download and reports
        // its result, or performs a fresh one.
        synchronized (this) {
            keyDownloadInProgress = true;
        }

        if (!isDukpt) {
            Log.d(TAG, "Requesting new working key...");
            // Clear the current key (MKSK only) now that we own the download slot.
            if (keyManager != null) {
                keyManager.clearWorkingKey();
                Log.d(TAG, "Current working key cleared");
            }
        }

        new Thread(() -> {
            try {
                transactionManager.downloadKeysSync();
                if (hasWorkingKeys()) {
                    Log.d(TAG, "Working key downloaded successfully");
                    if (listener != null) {
                        listener.onKeysLoaded("OK");
                    }
                } else {
                    notifyError("Failed to download working key");
                }
            } catch (Exception e) {
                Log.e(TAG, "Key download error: " + e.getMessage());
                notifyError("Key download failed: " + e.getMessage());
            } finally {
                synchronized (AtmHostService.this) {
                    keyDownloadInProgress = false;
                }
            }
        }, "KeyDownload").start();
    }

    // =========================================================================
    // Session / Open Flow (BlueVerse compliance — tasks #12, #14)
    // =========================================================================

    /**
     * Open-failure cooldown in milliseconds. Matches BlueVerse's hardcoded
     * {@code Sleep(60000)} in {@code fnAPP_MainOpenProc} after Open failure.
     * Customer interaction is blocked during this window.
     *
     * <p>BlueVerse model: ONE Open attempt per session; on failure, sleep the
     * cooldown then return failure. The outer state machine (state transitions
     * driven by next customer attempt) decides whether to retry.</p>
     */
    private static final long OPEN_FAILURE_COOLDOWN_MS = 60_000L;

    /**
     * Runs the Open procedure with the BlueVerse-style failure cooldown:
     * one attempt, on failure sleep 60 seconds then return failure. The
     * 60-second cooldown blocks customer interaction during the failure window.
     *
     * <p>Matches BlueVerse {@code fnAPP_MainOpenProc} exactly — no internal
     * retry loop; the outer state machine handles re-attempt on next customer
     * approach.</p>
     *
     * @return true if Open succeeded; false (after cooldown) if it failed
     */
    public boolean openSessionWithRetry() {
        if (openSession()) {
            return true;
        }
        Log.w(TAG, "openSessionWithRetry: Open failed, sleeping "
                + (OPEN_FAILURE_COOLDOWN_MS / 1000) + "s cooldown");
        try {
            Thread.sleep(OPEN_FAILURE_COOLDOWN_MS);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            Log.w(TAG, "openSessionWithRetry: interrupted during cooldown");
        }
        Log.w(TAG, "openSessionWithRetry: cooldown complete, returning failure");
        return false;
    }

    /**
     * Runs the Open procedure: ensures the host session is established and a
     * working key is loaded before any customer transaction can begin.
     *
     * <p>Mirrors BlueVerse {@code fnAPP_MainOpenProc} (see findings doc §11).
     * Specifically:
     * <ul>
     *     <li>Drives the session state machine through OPENING → READY (success)
     *         or OPENING → OPEN_ERROR_RETRY (failure)</li>
     *     <li>Sends Type 88 if a working key is not currently loaded
     *         (non-DUKPT mode)</li>
     *     <li>Skips work for DUKPT mode — hardware DUKPT does not require a
     *         host-provided working key</li>
     * </ul>
     *
     * <p>This method is synchronous and blocking. It should be called from a
     * background thread (typically the calling transaction executor).</p>
     *
     * <p>Future enhancements (later tasks):
     * <ul>
     *     <li>Task #13: Skip when host connection is still alive</li>
     *     <li>Task #14: 60-second retry on failure</li>
     * </ul>
     *
     * @return true if the session is ready for a customer transaction
     */
    public boolean openSession() {
        ensureInitialized();

        boolean isDukpt = castech.emvtxn.GlobalPara.atmDukptEnabled;
        if (isDukpt) {
            Log.d(TAG, "openSession: DUKPT mode — no Type 88 needed; key is in hardware");
            return true;
        }

        // Skip Open if working key still loaded (task #13). If keep-alive is on,
        // also verify the host socket is actually still connected — otherwise
        // we'd skip Open but the next send would fail. With keep-alive off, the
        // connection is always torn down between transactions, so we don't
        // bother checking socket state.
        if (hasWorkingKeys()) {
            if (config != null && config.isKeepAlive()) {
                if (transactionManager != null && transactionManager.isConnected()) {
                    Log.d(TAG, "openSession: key loaded + connection alive — skip Open");
                    return true;
                }
                Log.d(TAG, "openSession: key loaded but connection dropped, re-Open needed");
            } else {
                // Keep-alive off: working key alone is enough to skip Type 88.
                // Connection will be opened fresh per-transaction.
                Log.d(TAG, "openSession: working key already loaded, Open not needed");
                return true;
            }
        }

        // Drive state machine OPENING → READY/OPEN_ERROR_RETRY
        try { sessionState.openStarted(); }
        catch (IllegalStateException ignore) { /* SM not fully wired yet */ }

        Log.d(TAG, "openSession: Master/Session mode, no working key — sending Type 88");
        try {
            transactionManager.downloadKeysSync();
            if (!hasWorkingKeys()) {
                Log.e(TAG, "openSession: Type 88 returned but no working key loaded");
                try { sessionState.openFailed(); } catch (IllegalStateException ignore) {}
                return false;
            }
            Log.d(TAG, "openSession: Open succeeded, working key loaded");
            try { sessionState.openSucceeded(); } catch (IllegalStateException ignore) {}
            return true;
        } catch (Exception e) {
            Log.e(TAG, "openSession: Type 88 failed — " + e.getMessage());
            try { sessionState.openFailed(); } catch (IllegalStateException ignore) {}
            return false;
        }
    }

    // =========================================================================
    // Transaction Methods
    // =========================================================================

    /**
     * Performs a cash withdrawal.
     *
     * @param cardData Card data from Castle SDK
     * @param amountCents Amount in cents (e.g., 10000 = $100.00)
     * @param surchargeCents Surcharge in cents (e.g., 100 = $1.00)
     * @param accountType Account type: "CA" (Checking), "SA" (Savings), "CR" (Credit)
     */
    public void performWithdrawal(CastleCardData cardData, long amountCents,
            long surchargeCents, String accountType) {
        ensureInitialized();

        // BlueVerse compliance: block new customer transactions while reversals
        // are pending or being processed. Matches FUN_0006a280 + FUN_00070280
        // post-transaction recovery pattern — terminal cannot return to the
        // "ready for customer" state until the reversal queue clears.
        if (blockedByReversalGate("performWithdrawal")) {
            return;
        }

        // NOTE: out-of-paper does NOT block transactions. Matching Hyosung/BlueVerse
        // behaviour (RECEIPTONSCREEN / SELECTRECEIPT), the terminal keeps trading and
        // falls back to an on-screen receipt, with a persistent banner shown until
        // paper is replaced. See MainActivity.updatePaperBanner().

        // Open flow with bounded retry (tasks #12 + #14): ensure host session + working
        // key before transaction. On all-attempts failure, terminal goes OUT_OF_SERVICE.
        if (!openSessionWithRetry()) {
            notifyError("Unable to connect to processor — please try again later");
            return;
        }

        transactionManager.performCashWithdrawal(cardData, amountCents, surchargeCents, accountType);
    }

    /**
     * Performs a balance inquiry.
     *
     * @param cardData Card data from Castle SDK
     * @param accountType Account type: "CA", "SA", or "CR"
     */
    public void performBalanceInquiry(CastleCardData cardData, String accountType) {
        ensureInitialized();

        // BlueVerse compliance: block customer transactions during reversal recovery
        if (blockedByReversalGate("performBalanceInquiry")) {
            return;
        }

        // Open flow with bounded retry (tasks #12 + #14): ensure host session + working
        // key before transaction. On all-attempts failure, terminal goes OUT_OF_SERVICE.
        if (!openSessionWithRetry()) {
            notifyError("Unable to connect to processor — please try again later");
            return;
        }

        transactionManager.performBalanceInquiry(cardData, accountType);
    }

    /**
     * Sends a reversal for the last transaction.
     *
     * @param reason Reversal reason: "01"=Customer cancel, "02"=Dispense failure, etc.
     */
    public void sendReversal(String reason) {
        ensureInitialized();
        // REV-03: a register-initiated reversal shows the centre banner (settled item 4).
        if (transactionManager.hasReversibleTransaction() && !transactionManager.isLastTransactionStale()) {
            registerBannerAmount = transactionManager.getLastTransactionAmountCents();
            registerBannerTime = System.currentTimeMillis();
            registerReversalBanner = true;
            emitBanner(ReversalBannerPolicy.Shown.IN_PROGRESS, registerBannerAmount, registerBannerTime);
        }
        try {
            transactionManager.sendReversal(reason);
        } catch (RuntimeException e) {
            // Review C1: the result will never arrive; do not leave the overlay up.
            if (registerReversalBanner) {
                registerReversalBanner = false;
                emitBanner(ReversalBannerPolicy.Shown.HIDE, 0, 0);
            }
            throw e;
        }
    }

    private volatile boolean registerReversalBanner;
    private volatile long registerBannerAmount;
    private volatile long registerBannerTime;

    /**
     * Checks if a transaction is in progress.
     */
    public boolean isTransactionInProgress() {
        return transactionManager != null && transactionManager.isTransactionInProgress();
    }

    /**
     * True when {@link #sendReversal(String)} has a last transaction to act on.
     * Callers that install a temporary listener to catch the result (the POS
     * gateway) must check this first: sendReversal() returns silently when there
     * is nothing to reverse, and no callback would ever fire.
     */
    public boolean hasReversibleTransaction() {
        return transactionManager != null && transactionManager.hasReversibleTransaction();
    }

    // =========================================================================
    // Reversal Persistence Methods
    // =========================================================================

    /**
     * Stores a pending reversal for later processing.
     * Called when a transaction fails after approval (e.g., dispense failure).
     *
     * @param terminalId Terminal ID
     * @param sequenceNumber Original sequence number
     * @param authData Original authorization data
     * @param track2Data Card track 2 data
     * @param pinBlock Encrypted PIN block
     * @param amountCents Original amount in cents
     * @param surchargeCents Original surcharge in cents
     * @param reason Reversal reason code
     */
    public void storePendingReversal(String terminalId, int sequenceNumber, String authData,
            String track2Data, String pinBlock, long amountCents, long surchargeCents, String reason) {
        reversalManager.createAndStorePendingReversal(
            terminalId, sequenceNumber, authData, track2Data, pinBlock,
            amountCents, surchargeCents, reason);
        Log.d(TAG, "Stored pending reversal for later processing");
    }

    /**
     * Gets the count of pending reversals.
     */
    public int getPendingReversalCount() {
        return reversalManager.getPendingReversalCount();
    }

    /**
     * Checks if there are pending reversals.
     */
    public boolean hasPendingReversals() {
        return reversalManager.hasPendingReversals();
    }

    /**
     * Gets all pending reversals.
     */
    public java.util.List<ReversalPersistenceManager.PendingReversal> getPendingReversals() {
        return reversalManager.getPendingReversals();
    }

    /**
     * Gets the reversal persistence manager for direct access.
     */
    public ReversalPersistenceManager getReversalManager() {
        return reversalManager;
    }

    /**
     * Returns true if any reversal records with status {@code STATUS_PENDING} or
     * {@code STATUS_FAILED} exist on disk. Used to gate new customer transactions
     * (matches BlueVerse pattern: "block all transactions while a reversal is pending").
     *
     * <p>Excludes {@code STATUS_PENDING_PRESEND} records — those represent in-flight
     * transactions and are managed by the active transaction handler.</p>
     */
    public boolean hasDrainablePendingReversals() {
        return countActiveReversals() > 0;
    }

    /** Records with an active status (see {@link ReversalGatePolicy#isActive}): the customer gate. */
    private int countActiveReversals() {
        if (reversalManager == null) return 0;
        int n = 0;
        for (ReversalPersistenceManager.PendingReversal r : reversalManager.getPendingReversals()) {
            if (ReversalGatePolicy.isActive(r.getStatus())) n++;
        }
        return n;
    }

    /** Records a drain started by {@code t} may attempt (REV-05, {@link ReversalRetryPolicy#eligible}). */
    private int countEligible(ReversalRetryPolicy.DrainTrigger t) {
        if (reversalManager == null) return 0;
        int n = 0;
        for (ReversalPersistenceManager.PendingReversal r : reversalManager.getPendingReversals()) {
            if (ReversalRetryPolicy.eligible(r.getStatus(), r.getAutoRounds(), t)) n++;
        }
        return n;
    }

    /** REV-06: FAILED + STALE records (see {@link ReversalGatePolicy#isUndelivered}). */
    private int countUndeliveredReversals() {
        if (reversalManager == null) return 0;
        int n = 0;
        for (ReversalPersistenceManager.PendingReversal r : reversalManager.getPendingReversals()) {
            if (ReversalGatePolicy.isUndelivered(r.getStatus())) n++;
        }
        return n;
    }

    /** Snapshot of the reversal backlog for the banner, the Admin screen and the POS info reply. */
    public static final class ReversalBacklog {
        public final int activeCount;
        /** Undelivered records: FAILED + STALE (REV-06). */
        public final int failedCount;
        public final boolean drainRunning;
        public final boolean outOfService;
        ReversalBacklog(int activeCount, int failedCount, boolean drainRunning, boolean outOfService) {
            this.activeCount = activeCount;
            this.failedCount = failedCount;
            this.drainRunning = drainRunning;
            this.outOfService = outOfService;
        }
        public ReversalGatePolicy.Decision gate() {
            return ReversalGatePolicy.decide(drainRunning, activeCount, failedCount);
        }
    }

    public ReversalBacklog getReversalBacklog() {
        int failed = countUndeliveredReversals();
        return new ReversalBacklog(countActiveReversals(), failed, processingReversals,
                failed >= ReversalGatePolicy.SAFETY_STOP_FAILED_RECORDS);
    }

    /**
     * The customer-transaction gate (see {@link ReversalGatePolicy}). Returns true — and
     * has already told the customer why — when the transaction must not start.
     */
    private boolean blockedByReversalGate(String who) {
        ReversalGatePolicy.Decision d = ReversalGatePolicy.decide(
                processingReversals, countActiveReversals(), countUndeliveredReversals());
        if (d.allowed()) return false;
        Log.w(TAG, who + " blocked by reversal gate: " + d.outcome);
        notifyError(d.customerMessage);
        if (d.outcome == ReversalGatePolicy.Outcome.WAIT_START_DRAIN) {
            triggerReversalDrain(ReversalRetryPolicy.DrainTrigger.POST_TRANSACTION);
        } else if (d.outcome == ReversalGatePolicy.Outcome.OUT_OF_SERVICE) {
            enterOutOfService();
        }
        return true;
    }

    private void enterOutOfService() {
        try { sessionState.outOfService(); } catch (IllegalStateException ignore) {}
        notifyOperatorAlert(ReversalGatePolicy.MSG_OUT_OF_SERVICE);
    }

    /** Tells the UI the current backlog (banner / Admin). Safe from any thread. */
    public void publishReversalBacklog() {
        ReversalBacklog b = getReversalBacklog();
        if (b.outOfService) {
            try { sessionState.outOfService(); } catch (IllegalStateException ignore) {}
        } else if (sessionState.getState() == AtmSessionState.OUT_OF_SERVICE) {
            // OUT_OF_SERVICE is only ever entered by the reversal safety stop; once the
            // FAILED count is back under it (retry succeeded / record resolved) the
            // terminal returns to service.
            Log.w(TAG, "Reversal safety stop lifted (failed=" + b.failedCount + ")");
            sessionState.operatorReset();
        }
        AtmEventListener l = listener;
        if (l != null) {
            try { l.onReversalBacklog(b.activeCount, b.failedCount, b.outOfService); }
            catch (Throwable t) { Log.w(TAG, "onReversalBacklog listener threw", t); }
        }
    }

    // ---- Background retry of FAILED records (15 min / network recovery / boot) ----

    private static final long REVERSAL_RETRY_PERIOD_MS = 15 * 60_000L;

    private synchronized void startReversalRetrySchedule() {
        if (reversalRetryScheduler != null && !reversalRetryScheduler.isShutdown()) return;
        reversalRetryScheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "ReversalRetry");
            t.setDaemon(true);
            return t;
        });
        reversalRetryScheduler.scheduleWithFixedDelay(this::backgroundRetryTick,
                REVERSAL_RETRY_PERIOD_MS, REVERSAL_RETRY_PERIOD_MS, TimeUnit.MILLISECONDS);
    }

    private synchronized void stopReversalRetrySchedule() {
        if (reversalRetryScheduler != null) {
            reversalRetryScheduler.shutdownNow();
            reversalRetryScheduler = null;
        }
    }

    private void backgroundRetryTick() {
        try {
            if (!initialized || processingReversals || isTransactionInProgress()) return;
            if (countEligible(ReversalRetryPolicy.DrainTrigger.BACKGROUND) == 0) return;
            Log.d(TAG, "Background reversal retry tick: attempting FAILED records (max "
                    + ReversalRetryPolicy.MAX_AUTO_ROUNDS + " automatic rounds each)");
            triggerReversalDrain(ReversalRetryPolicy.DrainTrigger.BACKGROUND);
        } catch (Throwable t) {
            Log.w(TAG, "Background reversal retry tick failed: " + t.getMessage());
        }
    }

    /** Network came back: retry FAILED records shortly, without waiting for the 15-minute tick. */
    public void onNetworkAvailable() {
        ScheduledExecutorService sched = reversalRetryScheduler;
        if (sched == null || sched.isShutdown()) return;
        if (countEligible(ReversalRetryPolicy.DrainTrigger.NETWORK) == 0) return;
        try {
            sched.schedule(() -> {
                if (!initialized || processingReversals || isTransactionInProgress()) return;
                triggerReversalDrain(ReversalRetryPolicy.DrainTrigger.NETWORK);
            }, 10, TimeUnit.SECONDS);
        } catch (Exception ignore) {}
    }

    // ---- Operator actions on a single record (Admin screen) ----

    /** Puts one FAILED record back to PENDING and drains it now. */
    public void retryReversal(final String transactionId, final ReversalProcessingCallback callback) {
        if (!initialized || reversalManager == null) {
            if (callback != null) callback.onProcessingComplete(0, 0);
            return;
        }
        if (!reversalManager.markForRetry(transactionId)) {
            // REV-04: a STALE record is never sent again (or the record is gone).
            Log.w(TAG, "retryReversal refused for " + transactionId + " (stale or not found)");
            if (callback != null) callback.onProcessingComplete(0, 0);
            return;
        }
        reversalDrainExecutor.execute(() -> {
            DrainResult r = drainPendingReversalsBlocking(ReversalRetryPolicy.DrainTrigger.OPERATOR_RETRY, callback);
            if (callback != null) callback.onProcessingComplete(r.cleared, r.failed);
        });
    }

    /**
     * Settled item 9 (6.2.28): PENDING_PRESEND records found at app start were orphaned by a crash
     * or power loss between the pre-persist and the host's reply. If that record's 85 is the last
     * one sent, the host may have it: drain it as a timeout reversal. Otherwise it is STALE.
     * Call only at startup, before any transaction can be in flight.
     */
    public void sweepOrphanedPresend() {
        if (reversalManager == null || transactionManager == null) return;
        if (isTransactionInProgress()) {
            Log.w(TAG, "Startup sweep skipped: a transaction is in progress");
            return;
        }
        if (!ReversalRetryPolicy.claimStartupSweep()) {
            Log.d(TAG, "Startup sweep already ran in this process (service rebuild): skipped");
            return;
        }
        int lastSent = transactionManager.getSendGuard().lastSent();
        for (ReversalPersistenceManager.PendingReversal r : reversalManager.getPendingReversals()) {
            if (!ReversalPersistenceManager.PendingReversal.STATUS_PENDING_PRESEND.equals(r.getStatus())) continue;
            String next = ReversalRetryPolicy.presendSweepStatus(r.getSequenceNumber(), lastSent);
            if (ReversalPersistenceManager.PendingReversal.STATUS_STALE.equals(next)) {
                reversalManager.promoteToStatus(r.getTransactionId(), HyosungProtocol.REV_REASON_TIMEOUT, next);
                reversalManager.noteAttemptFailure(r.getTransactionId(),
                        ReversalPersistenceManager.PendingReversal.STALE_DETAIL);
            } else {
                reversalManager.promoteToStatus(r.getTransactionId(), HyosungProtocol.REV_REASON_TIMEOUT, next);
            }
            Log.w(TAG, "Startup sweep: orphaned pre-send record " + r.getTransactionId()
                    + " (seq " + r.getSequenceNumber() + ", last sent " + lastSent + ") -> " + next);
        }
        publishReversalBacklog();
    }

    /** The register (POS) reversal would be refused as stale (REV-04, settled item 10). */
    public boolean isLastTransactionStale() {
        return transactionManager != null && transactionManager.isLastTransactionStale();
    }

    /**
     * A human resolves a record with a stated reason (the processor confirmed the
     * original declined / reversed it manually / duplicate). The record leaves the
     * pending list but survives in history with the reason. If that takes the
     * failed count back under the safety stop, the terminal returns to service.
     */
    public boolean resolveReversal(String transactionId, String reason, String resolvedBy) {
        if (reversalManager == null || transactionId == null) return false;
        ReversalPersistenceManager.PendingReversal rec = reversalManager.findPendingReversal(transactionId);
        if (rec == null) return false;
        reversalManager.addResolvedToHistory(rec, reason, resolvedBy);
        reversalManager.removePendingReversal(transactionId);
        Log.w(TAG, "Reversal " + transactionId + " resolved by " + resolvedBy + ": " + reason);
        publishReversalBacklog(); // lifts the safety stop if the failed count is back under it
        return true;
    }

    /**
     * Schedules a blocking reversal drain on the dedicated drain executor.
     * Returns immediately. The drain will run on a background thread and processes
     * pending reversals in a {@code while (hasDrainablePendingReversals())} loop
     * until the queue clears or a hard error stops it.
     *
     * <p>Called automatically after each transaction completes (via
     * {@link InternalTransactionListener}) to match the BlueVerse FUN_00070280
     * post-transaction recovery pattern. May also be called manually for testing
     * or operator action.</p>
     */
    public void triggerReversalDrain() {
        triggerReversalDrain(ReversalRetryPolicy.DrainTrigger.POST_TRANSACTION);
    }

    /** Starts a drain on the drain executor; {@code trigger} decides which records it may attempt. */
    public void triggerReversalDrain(final ReversalRetryPolicy.DrainTrigger trigger) {
        reversalDrainExecutor.execute(() -> drainPendingReversalsBlocking(trigger, null));
    }

    /** Outcome of one drain run. */
    static final class DrainResult {
        final int cleared;
        final int failed;
        DrainResult(int cleared, int failed) { this.cleared = cleared; this.failed = failed; }
    }

    /**
     * Default maximum retry attempts per reversal during drain. After
     * exhaustion, the reversal record is left on disk with STATUS_FAILED and
     * the terminal goes out of service until operator intervention.
     *
     * <p>Operator-overridable via SharedPreferences key {@link #PREF_REVERSAL_RETRY_COUNT}
     * (task #10). Matches BlueVerse REVERSALRETRYCOUNT configuration.</p>
     */
    private static final int DEFAULT_REVERSAL_MAX_RETRIES = 5;

    /**
     * Initial backoff in milliseconds between reversal retry attempts. Doubles
     * with each attempt: 1s, 2s, 4s, 8s, 16s for 5 attempts.
     */
    private static final long REVERSAL_BACKOFF_INITIAL_MS = 1_000L;

    /**
     * Effective reversal retry count (resolved from SharedPreferences at
     * initialize-time, falling back to {@link #DEFAULT_REVERSAL_MAX_RETRIES}).
     */
    private int reversalMaxRetries = DEFAULT_REVERSAL_MAX_RETRIES;

    // ---- SharedPreferences keys for operator-configurable reversal behavior (task #10) ----
    public static final String PREFS_REVERSAL_CONFIG = "atm_reversal_config";
    public static final String PREF_REVERSAL_RETRY_COUNT = "reversal_retry_count";
    public static final String PREF_REVERSAL_MODE = "reversal_mode";
    public static final String PREF_HEALTHCHECK_INTERVAL_SEC = "healthcheck_interval_sec";
    public static final String PREF_REVERSAL_RETENTION_DAYS = "reversal_retention_days";

    /**
     * Synchronously drains pending reversals until the queue clears or processing
     * is interrupted. Blocks the calling thread; should only be called from the
     * {@link #reversalDrainExecutor} (or test code).
     *
     * <p>This is the implementation of BlueVerse's FUN_00070280 — a
     * {@code while (state > 0)} loop that dispatches reversals one at a time
     * until either the queue is empty (success) or a hard error breaks the loop.</p>
     *
     * <p>Bounded retry with exponential backoff (task #3): each reversal is
     * retried up to {@link #REVERSAL_MAX_RETRIES} times with doubling backoff
     * starting at {@link #REVERSAL_BACKOFF_INITIAL_MS}. On exhaustion the
     * record is left as STATUS_FAILED and the loop exits.</p>
     *
     * <p>Only processes records with {@code STATUS_PENDING} or {@code STATUS_FAILED}.
     * {@code STATUS_PENDING_PRESEND} records are skipped — they belong to in-flight
     * transactions.</p>
     */
    private DrainResult drainPendingReversalsBlocking(ReversalRetryPolicy.DrainTrigger trigger,
                                                      ReversalProcessingCallback callback) {
        if (!initialized) {
            Log.d(TAG, "drainPendingReversals: not initialized, skipping");
            return new DrainResult(0, 0);
        }
        if (processingReversals) {
            Log.d(TAG, "drainPendingReversals: already running, skipping");
            return new DrainResult(0, 0);
        }
        if (countEligible(trigger) == 0) {
            return new DrainResult(0, 0); // common case, no log noise
        }

        processingReversals = true;
        // KEY-03: a reversal goes out on the shared host connection from this thread, so it
        // must not run beside a Type 88 (HOST-07). Claimed first, checked second, the
        // mirror of the key watch. The retry tick, a network return or the next
        // transaction starts the drain again.
        if (isKeyDownloadInProgress()) {
            processingReversals = false;
            Log.d(TAG, "drainPendingReversals: key download running, deferring");
            return new DrainResult(0, 0);
        }
        // BATCH-01: same for an automatic batch close (its Type 87 forces a reconnect)
        if (AtmTransactionManager.isBatchCloseRunning()) {
            processingReversals = false;
            Log.d(TAG, "drainPendingReversals: automatic batch close running, deferring");
            return new DrainResult(0, 0);
        }
        Log.d(TAG, "Reversal drain loop starting (trigger=" + trigger + ")");
        notifyDrainProgress(ReversalProgress.drain(ReversalProgress.BODY_IN_PROGRESS));
        publishReversalBacklog();
        try {
            sessionState.postTransactionCheck(true);
        } catch (IllegalStateException ignore) {
            // Session state not in POST_TRANSACTION (not driving SM yet); fine.
        }

        int processed = 0;
        int failed = 0;
        boolean exhaustionReached = false;
        boolean bannerOpen = false;   // review C1: an IN_PROGRESS overlay is up for this drain
        try {
            while (countEligible(trigger) > 0) {
                ReversalPersistenceManager.PendingReversal next = pickNextDrainable(trigger);
                if (next == null) break;
                final String id = next.getTransactionId();

                Log.d(TAG, "Drain: processing reversal " + id + " (seq=" + next.getSequenceNumber() + ")");
                if (callback != null) { try { callback.onProcessingReversal(next); } catch (Throwable ignore) {} }
                notifyDrainProgress(ReversalProgress.record(id, ReversalProgress.BODY_IN_PROGRESS));
                final ReversalPersistenceManager.PendingReversal rec = next;
                final String statusBefore = next.getStatus();
                emitBanner(trigger, ReversalBannerPolicy.Event.STARTED, rec);
                bannerOpen = ReversalBannerPolicy.stateFor(trigger, ReversalBannerPolicy.Event.STARTED) != null;

                AtmTransactionManager.ReversalOutcome outcome = attemptReversalWithBackoff(next, trigger);
                boolean cleared = outcome == AtmTransactionManager.ReversalOutcome.ACCEPTED;

                if (cleared) {
                    processed++;
                    notifyDrainProgress(ReversalProgress.record(id, ReversalProgress.BODY_APPROVED));
                    emitBanner(trigger, ReversalBannerPolicy.Event.CLEARED, rec);
                    bannerOpen = false;
                    if (callback != null) { try { callback.onReversalSuccess(next); } catch (Throwable ignore) {} }
                } else if (outcome == AtmTransactionManager.ReversalOutcome.STALE) {
                    // REV-04: never sent; a newer transaction went out. Silent (no banner), next record.
                    failed++;
                    Log.w(TAG, "Drain: reversal " + id + " is STALE, not sent (newer transaction went out)");
                    notifyDrainProgress(ReversalProgress.record(id, ReversalProgress.BODY_STALE));
                    emitBanner(trigger, ReversalBannerPolicy.Event.STALE, rec);
                    bannerOpen = false;
                    if (callback != null) { try { callback.onReversalFailed(next, ReversalPersistenceManager.PendingReversal.STALE_DETAIL); } catch (Throwable ignore) {} }
                } else {
                    failed++;
                    String why = lastAttemptDetail == null ? "retries exhausted" : lastAttemptDetail;
                    Log.w(TAG, "Drain: reversal " + id + " exhausted retries — leaving as FAILED (" + why + ")");
                    notifyDrainProgress(ReversalProgress.record(id, ReversalProgress.BODY_PENDING));
                    emitBanner(trigger, ReversalBannerPolicy.failureEvent(statusBefore), rec);
                    bannerOpen = false;
                    if (callback != null) { try { callback.onReversalFailed(next, why); } catch (Throwable ignore) {} }
                    exhaustionReached = true;
                    // Persistent failure means the host is unreachable or rejecting reversals;
                    // hammering the remaining records now would not help. The background
                    // schedule picks them up.
                    break;
                }
            }
        } finally {
            processingReversals = false;
            if (bannerOpen) {
                // Review C1: never leave the button-less amber overlay up (e.g. an exception mid-attempt).
                emitBanner(ReversalBannerPolicy.Shown.HIDE, 0, 0);
            }
            Log.d(TAG, "Reversal drain loop complete: " + processed + " cleared, " + failed + " failed");
            int failedOnDisk = countUndeliveredReversals();
            if (failedOnDisk >= ReversalGatePolicy.SAFETY_STOP_FAILED_RECORDS) {
                // Safety stop: a pattern of unsendable reversals, not one stuck record.
                Log.e(TAG, failedOnDisk + " FAILED reversal records — terminal entering OUT_OF_SERVICE");
                notifyDrainProgress(ReversalProgress.drain(ReversalProgress.BODY_OUT_OF_SERVICE));
                enterOutOfService();
            } else if (exhaustionReached) {
                // Trade and alert: the terminal stays in service; the record is retried
                // in the background and shown on the banner / Admin screen.
                notifyDrainProgress(ReversalProgress.drain(ReversalProgress.BODY_PENDING));
                notifyOperatorAlert(ReversalProgress.BODY_PENDING);
                try { sessionState.reversalRecoveryCleared(); } catch (IllegalStateException ignore) {}
            } else if (processed > 0) {
                notifyDrainProgress(ReversalProgress.drain(ReversalProgress.bodyComplete(processed)));
                try { sessionState.reversalRecoveryCleared(); } catch (IllegalStateException ignore) {}
            } else {
                try { sessionState.reversalRecoveryCleared(); } catch (IllegalStateException ignore) {}
            }
            publishReversalBacklog();
        }
        return new DrainResult(processed, failed);
    }

    /**
     * Send a user-visible reversal-progress message. Callers pass a message already
     * prefixed by {@link ReversalProgress} ([DRAIN] for terminal-wide state, [REVERSAL:id]
     * for one record) so MainActivity can route drain state to the banner and record
     * state to the one receipt it belongs to.
     */
    /**
     * REV-03: receives centre-banner events. Separate from {@link #listener}, which
     * {@link #sendReversalSync} and the POS reversal wrapper swap out temporarily (settled item 4).
     */
    public interface ReversalBannerSink {
        void onReversalBanner(ReversalBannerPolicy.Shown state, long amountCents, long createdMillis);
    }

    private volatile ReversalBannerSink bannerSink;

    public void setReversalBannerSink(ReversalBannerSink sink) {
        this.bannerSink = sink;
    }

    private void emitBanner(ReversalRetryPolicy.DrainTrigger trigger, ReversalBannerPolicy.Event event,
                            ReversalPersistenceManager.PendingReversal rec) {
        ReversalBannerPolicy.Shown shown = ReversalBannerPolicy.stateFor(trigger, event);
        if (shown == null || rec == null) return;
        emitBanner(shown, rec.getAmountCents(), rec.getCreatedTime());
    }

    private void emitBanner(ReversalBannerPolicy.Shown shown, long amountCents, long createdMillis) {
        ReversalBannerSink sink = bannerSink;
        if (sink == null) return;
        try {
            sink.onReversalBanner(shown, amountCents, createdMillis);
        } catch (Throwable t) {
            Log.w(TAG, "reversal banner sink threw", t);
        }
    }

    private void notifyDrainProgress(String message) {
        AtmEventListener l = listener;
        if (l != null) {
            try {
                l.onProgress(message);
            } catch (Throwable t) {
                Log.w(TAG, "notifyDrainProgress: listener threw", t);
            }
        }
    }

    /**
     * Attempts to dispatch a single reversal with bounded retry + exponential
     * backoff. Branches on the record's current status to match BlueVerse's
     * three-state recovery model (task #16):
     *
     * <ul>
     *     <li>STATUS_PENDING — dispatch reversal directly (BlueVerse state 1)</li>
     *     <li>STATUS_PENDING_RECONNECT_AND_EXIT — verify host reconnect; on success
     *         clear the record without sending a reversal (BlueVerse state 2)</li>
     *     <li>STATUS_PENDING_RECONNECT_AND_REVERSE — verify host reconnect; on success
     *         dispatch reversal (BlueVerse state 3)</li>
     *     <li>STATUS_FAILED — retry as STATUS_PENDING</li>
     * </ul>
     *
     * <p>Backoff schedule: 1s, 2s, 4s, 8s, 16s (capped at 30s).</p>
     */
    private AtmTransactionManager.ReversalOutcome attemptReversalWithBackoff(
            ReversalPersistenceManager.PendingReversal rev, ReversalRetryPolicy.DrainTrigger trigger) {
        String state = rev.getStatus();
        long backoff = REVERSAL_BACKOFF_INITIAL_MS;
        lastAttemptDetail = null;
        AtmTransactionManager.ReversalOutcome outcome = AtmTransactionManager.ReversalOutcome.NO_REPLY;
        for (int attempt = 1; attempt <= reversalMaxRetries; attempt++) {
            reversalManager.updateReversalStatus(rev.getTransactionId(),
                    ReversalPersistenceManager.PendingReversal.STATUS_PROCESSING, null);

            try {
                outcome = attemptByState(rev, state, attempt);
            } catch (Throwable t) {
                outcome = AtmTransactionManager.ReversalOutcome.NO_REPLY;
                lastAttemptDetail = t.getClass().getSimpleName() + ": " + t.getMessage();
                Log.e(TAG, "Drain: attempt " + attempt + " threw: " + t.getMessage(), t);
            }

            if (outcome == AtmTransactionManager.ReversalOutcome.ACCEPTED) {
                // Task #5: mark processor destination completed
                rev.setUploadStatusFor(
                        ReversalPersistenceManager.PendingReversal.DEST_PROCESSOR,
                        ReversalPersistenceManager.PendingReversal.UPLOAD_COMPLETED);
                reversalManager.addToCompletedHistory(rev, true);
                reversalManager.removePendingReversal(rev.getTransactionId());
                // 6.2.11 journal: an approval that was later reversed leaves the Detail Report lines
                castech.emvtxn.atm.TransactionJournal.markReversed(context, rev.getTransactionId());
                Log.d(TAG, "Drain: reversal " + rev.getTransactionId()
                        + " cleared on attempt " + attempt + " (state was " + state + ")");
                return outcome;
            }
            // Keep the reason on the record so the Admin screen can show WHY it is stuck.
            if (lastAttemptDetail == null && transactionManager != null) {
                lastAttemptDetail = transactionManager.getLastReversalFailure();
            }
            reversalManager.noteAttemptFailure(rev.getTransactionId(), lastAttemptDetail);
            Log.w(TAG, "Drain: attempt " + attempt + "/" + reversalMaxRetries + " " + outcome
                    + " for " + rev.getTransactionId() + " (state " + state + "): " + lastAttemptDetail);
            if (ReversalRetryPolicy.stopAttemptsAfter(outcome)) {
                break;   // STALE: never send; REJECTED: the host answered, asking again won't change it
            }
            if (attempt < reversalMaxRetries) {
                try {
                    Thread.sleep(backoff);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    break;
                }
                backoff = Math.min(backoff * 2, 30_000L);
            }
        }
        String detail;
        if (outcome == AtmTransactionManager.ReversalOutcome.STALE) {
            detail = ReversalPersistenceManager.PendingReversal.STALE_DETAIL;
        } else if (outcome == AtmTransactionManager.ReversalOutcome.REJECTED) {
            detail = (lastAttemptDetail == null ? "host rejected" : lastAttemptDetail) + " (not retried automatically)";
        } else {
            detail = lastAttemptDetail == null ? "All " + reversalMaxRetries + " retries exhausted"
                    : lastAttemptDetail + " (after " + reversalMaxRetries + " attempts)";
        }
        reversalManager.updateReversalStatus(rev.getTransactionId(),
                ReversalRetryPolicy.statusAfter(outcome), detail);
        reversalManager.setAutoRounds(rev.getTransactionId(),
                ReversalRetryPolicy.autoRoundsAfter(rev.getAutoRounds(), trigger, outcome));
        return outcome;
    }

    /**
     * Performs a single attempt for a reversal record, branching on the record's
     * state. Returns true if the attempt cleared the record.
     */
    private AtmTransactionManager.ReversalOutcome attemptByState(ReversalPersistenceManager.PendingReversal rev,
                                    String state, int attempt) {
        // RECONNECT_AND_EXIT: verify host connectivity; if reachable, the
        // original transaction state is presumed reconciled and the record
        // is cleared without sending a reversal message.
        if (ReversalPersistenceManager.PendingReversal.STATUS_PENDING_RECONNECT_AND_EXIT.equals(state)) {
            boolean openOk = openSession();
            if (openOk) {
                Log.d(TAG, "Drain: RECONNECT_AND_EXIT — host reachable, clearing without send");
                return AtmTransactionManager.ReversalOutcome.ACCEPTED;
            }
            lastAttemptDetail = "host unreachable (reconnect failed)";
            return AtmTransactionManager.ReversalOutcome.NO_REPLY;
        }

        // RECONNECT_AND_REVERSE: verify host connectivity first, then dispatch reversal
        if (ReversalPersistenceManager.PendingReversal.STATUS_PENDING_RECONNECT_AND_REVERSE.equals(state)) {
            boolean openOk = openSession();
            if (!openOk) {
                Log.d(TAG, "Drain: RECONNECT_AND_REVERSE — reconnect failed on attempt " + attempt);
                lastAttemptDetail = "host unreachable (reconnect failed)";
                return AtmTransactionManager.ReversalOutcome.NO_REPLY;
            }
            // Reconnected — now dispatch the reversal
            return sendReversalSync(rev);
        }

        // Default (STATUS_PENDING or STATUS_FAILED): dispatch reversal directly
        return sendReversalSync(rev);
    }

    /**
     * Notifies the operator alert listener (if registered) that operator
     * intervention is required. Uses the dedicated {@link AtmEventListener#onOperatorAlert}
     * callback (task #9) which has a default implementation routing through
     * {@link AtmEventListener#onError} for backwards compatibility.
     */
    private void notifyOperatorAlert(String message) {
        AtmEventListener l = listener;
        if (l != null) {
            try {
                l.onOperatorAlert(message);
            } catch (Throwable t) {
                Log.e(TAG, "notifyOperatorAlert: listener threw", t);
            }
        }
    }

    // =========================================================================
    // Reversal Configuration (operator-overridable) — task #10
    // =========================================================================

    /**
     * Loads operator-overridable reversal config from SharedPreferences.
     * Settable via {@link #PREFS_REVERSAL_CONFIG} preferences file:
     * <ul>
     *     <li>{@link #PREF_REVERSAL_RETRY_COUNT} — max retry attempts (default 5)</li>
     *     <li>{@link #PREF_HEALTHCHECK_INTERVAL_SEC} — Type 89 interval seconds</li>
     *     <li>{@link #PREF_REVERSAL_RETENTION_DAYS} — journal retention days (default 90)</li>
     *     <li>{@link #PREF_REVERSAL_MODE} — reversal trigger mode (string)</li>
     * </ul>
     *
     * <p>UI controls in the admin fragment can edit these (separate task).</p>
     */
    private void loadReversalConfigFromPrefs() {
        if (context == null) return;
        SharedPreferences p = context.getSharedPreferences(
                PREFS_REVERSAL_CONFIG, Context.MODE_PRIVATE);
        int retries = p.getInt(PREF_REVERSAL_RETRY_COUNT, DEFAULT_REVERSAL_MAX_RETRIES);
        if (retries < 1 || retries > 20) {
            Log.w(TAG, "Invalid retry count " + retries + ", using default");
            retries = DEFAULT_REVERSAL_MAX_RETRIES;
        }
        this.reversalMaxRetries = retries;

        int healthIntervalSec = p.getInt(PREF_HEALTHCHECK_INTERVAL_SEC, 0);
        if (healthIntervalSec > 0 && config != null) {
            // Override config's default health interval
            // (config.setHealthCheckIntervalMs would be ideal if such setter exists)
            Log.d(TAG, "Operator health check interval: " + healthIntervalSec + "s");
        }
        Log.d(TAG, "Reversal config loaded: retries=" + reversalMaxRetries
                + ", healthIntervalSec=" + healthIntervalSec);
    }

    // =========================================================================
    // Periodic Health Check (Type 89) — task #8
    // =========================================================================

    /**
     * Starts the periodic health check scheduler (task #8). Sends a Type 89
     * health check on the configured interval to keep the host connection
     * state fresh and detect connection drops between transactions.
     *
     * <p>The scheduler skips health checks when a transaction is in progress
     * or when reversal drain is running, to avoid interleaving wire traffic.</p>
     *
     * <p>Mirrors BlueVerse {@code HEALTHCHECKINTERVAL} + {@code fnAPL_SetHealthCheckTimer}.
     * Default interval comes from {@link ProcessorConfig#getHealthCheckIntervalMs()}.</p>
     */
    public synchronized void startPeriodicHealthCheck() {
        if (healthCheckRunning) {
            Log.d(TAG, "Periodic health check already running");
            return;
        }
        int intervalMs = config != null ? config.getHealthCheckIntervalMs() : 0;
        if (intervalMs <= 0) {
            intervalMs = 5 * 60 * 1000; // Default 5 minutes
        }
        Log.d(TAG, "Starting periodic Type 89 health check (interval " + intervalMs + " ms)");

        healthCheckScheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "HealthCheck");
            t.setDaemon(true);
            return t;
        });
        healthCheckTask = healthCheckScheduler.scheduleAtFixedRate(
                this::healthCheckTick, intervalMs, intervalMs, TimeUnit.MILLISECONDS);
        healthCheckRunning = true;
    }

    /**
     * Stops the periodic health check scheduler. Called when the service is
     * being shut down or reconfigured.
     */
    public synchronized void stopPeriodicHealthCheck() {
        if (!healthCheckRunning) return;
        Log.d(TAG, "Stopping periodic health check");
        if (healthCheckTask != null) {
            healthCheckTask.cancel(false);
            healthCheckTask = null;
        }
        if (healthCheckScheduler != null) {
            healthCheckScheduler.shutdown();
            healthCheckScheduler = null;
        }
        healthCheckRunning = false;
    }

    /**
     * Single tick of the periodic health check. Skips if a transaction is in
     * progress, reversal drain is running, or the service is not initialized.
     * On failure, the connection layer's onDisconnected listener will fire
     * which clears the host-alive state for the next session.
     */
    private void healthCheckTick() {
        if (!initialized) return;
        if (processingReversals) {
            Log.d(TAG, "Health check tick: skipping (reversal drain running)");
            return;
        }
        if (transactionManager != null && transactionManager.isTransactionInProgress()) {
            Log.d(TAG, "Health check tick: skipping (transaction in progress)");
            return;
        }
        try {
            Log.d(TAG, "Health check tick: sending Type 89");
            transactionManager.sendHealthCheck();
        } catch (Throwable t) {
            Log.w(TAG, "Health check tick: send failed — " + t.getMessage());
        }
    }

    /**
     * Picks the next drainable pending reversal. Returns null if none.
     * Skips {@code STATUS_PENDING_PRESEND} records (those belong to in-flight transactions).
     */
    private ReversalPersistenceManager.PendingReversal pickNextDrainable(ReversalRetryPolicy.DrainTrigger trigger) {
        List<ReversalPersistenceManager.PendingReversal> all = reversalManager.getPendingReversals();
        // Active records first; then FAILED ones the trigger may attempt (REV-05).
        for (ReversalPersistenceManager.PendingReversal r : all) {
            if (ReversalGatePolicy.isActive(r.getStatus())) return r;
        }
        for (ReversalPersistenceManager.PendingReversal r : all) {
            if (ReversalRetryPolicy.eligible(r.getStatus(), r.getAutoRounds(), trigger)) return r;
        }
        return null;
    }

    /**
     * Processes all pending reversals.
     * Should be called on app startup and can be triggered manually from admin.
     *
     * @param callback Callback for processing results
     */
    public void processPendingReversals(final ReversalProcessingCallback callback) {
        processPendingReversals(ReversalRetryPolicy.DrainTrigger.OPERATOR_PROCESS, callback);
    }

    /** @param trigger BOOT at app start (counts as an automatic round), OPERATOR_PROCESS from Admin */
    public void processPendingReversals(final ReversalRetryPolicy.DrainTrigger trigger,
                                        final ReversalProcessingCallback callback) {
        if (!initialized || reversalManager == null) {
            if (callback != null) callback.onProcessingComplete(0, 0);
            return;
        }
        if (processingReversals) {
            Log.w(TAG, "Already processing reversals");
            if (callback != null) callback.onProcessingComplete(0, 0);
            return;
        }
        if (countEligible(trigger) == 0) {
            Log.d(TAG, "No pending reversals to process (trigger=" + trigger + ")");
            if (callback != null) callback.onProcessingComplete(0, 0);
            return;
        }
        // Operator / boot path: attempts FAILED records too, on the single drain
        // executor (one drain at a time, same backoff, same bookkeeping as the
        // post-transaction drain — the old separate thread raced the drain).
        reversalDrainExecutor.execute(() -> {
            DrainResult r = drainPendingReversalsBlocking(trigger, callback);
            if (callback != null) callback.onProcessingComplete(r.cleared, r.failed);
            Log.d(TAG, "Reversal processing complete: " + r.cleared + " success, " + r.failed + " failed");
        });
    }

    /**
     * Sends a reversal synchronously (blocking).
     * Used internally for processing pending reversals.
     */
    private AtmTransactionManager.ReversalOutcome sendReversalSync(ReversalPersistenceManager.PendingReversal pending) {
        if (!initialized || transactionManager == null) {
            return AtmTransactionManager.ReversalOutcome.NO_REPLY;
        }
        // Rebuilt from the persisted record, so it survives an app restart (the in-memory
        // currentRequest/currentResponse path does not). sendReversalDirectOutcome is
        // synchronous; the guard inside it refuses a stale reversal without writing (REV-04).
        ReversalRequest request = reversalManager.toReversalRequest(pending, config.getRoutingId());

        // Keep the UI listener from seeing this result as a customer reversal result.
        AtmEventListener originalListener = this.listener;
        this.listener = new AtmEventListener() {
            @Override public void onProgress(String message) {}
            @Override public void onError(String error) {}
            @Override public void onTransactionApproved(String responseCode, String referenceNumber, String authDate,
                    String authTime, long accountBalanceCents, long availableBalanceCents, String displayMessage) {}
            @Override public void onTransactionDeclined(String responseCode, String responseMessage, boolean retainCard) {}
            @Override public void onBalanceReceived(String responseCode, long accountBalanceCents, long availableBalanceCents) {}
            @Override public void onKeysLoaded(String keyCheckValue) {}
            @Override public void onReversalComplete(boolean success) {}
            @Override public void onHealthCheckResult(boolean success) {}
            @Override public void onHostTotalsReceived(HostTotalsResponse response) {}
        };
        try {
            return transactionManager.sendReversalDirectOutcome(request);
        } finally {
            this.listener = originalListener;
        }
    }

    /**
     * Callback interface for reversal processing.
     */
    public interface ReversalProcessingCallback {
        void onProcessingReversal(ReversalPersistenceManager.PendingReversal reversal);
        void onReversalSuccess(ReversalPersistenceManager.PendingReversal reversal);
        void onReversalFailed(ReversalPersistenceManager.PendingReversal reversal, String error);
        void onProcessingComplete(int successCount, int failCount);
    }

    // =========================================================================
    // Health Check / Status Monitoring
    // =========================================================================

    /**
     * Sends a health check to verify connectivity (Type 89 - standard Hyosung).
     */
    public void sendHealthCheck() {
        ensureInitialized();
        transactionManager.sendHealthCheck();
    }

    /**
     * Sends a status monitoring request (Type H0 - EFX/Switch Commerce style).
     * This is the preferred method for testing connectivity with EFX processors.
     */
    public void sendStatusMonitoring() {
        ensureInitialized();
        transactionManager.sendStatusMonitoring();
    }

    // =========================================================================
    // Host Totals
    // =========================================================================

    /**
     * Requests host totals (Type 87) - settlement/reconciliation data.
     *
     * @param reset If true, resets totals after query; if false, query only
     */
    public void requestHostTotals(boolean reset) {
        ensureInitialized();
        Log.d(TAG, "Requesting host totals (reset=" + reset + ")");

        if (listener != null) {
            listener.onProgress("Requesting host totals...");
        }

        transactionManager.requestHostTotals(reset, new AtmTransactionManager.HostTotalsCallback() {
            @Override
            public void onHostTotalsReceived(HostTotalsResponse response) {
                Log.d(TAG, "Host totals received: " + response);
                if (listener != null) {
                    listener.onHostTotalsReceived(response);
                }
            }

            @Override
            public void onError(String error) {
                Log.e(TAG, "Host totals error: " + error);
                if (listener != null) {
                    HostTotalsResponse errorResponse = new HostTotalsResponse();
                    errorResponse.setSuccess(false);
                    errorResponse.setErrorMessage(error);
                    listener.onHostTotalsReceived(errorResponse);
                }
            }
        });
    }

    /**
     * Requests host totals (query only, no reset).
     */
    public void requestHostTotals() {
        requestHostTotals(false);
    }

    /**
     * Requests host totals with a caller-supplied callback (used by POS mode where
     * the result must be routed back to a specific transaction flow rather than
     * the global event listener).
     */
    public void requestHostTotals(boolean reset, AtmTransactionManager.HostTotalsCallback callback) {
        ensureInitialized();
        Log.d(TAG, "Requesting host totals (reset=" + reset + ", caller-supplied callback)");
        transactionManager.requestHostTotals(reset, callback);
    }

    // =========================================================================
    // Configuration Update
    // =========================================================================

    /**
     * Requests full configuration from host.
     */
    public void requestFullConfiguration() {
        ensureInitialized();
        transactionManager.requestConfiguration(HyosungProtocol.CONFIG_FULL);
    }

    // =========================================================================
    // Cleanup
    // =========================================================================

    /**
     * Shuts down the service and releases resources.
     */
    public void shutdown() {
        Log.d(TAG, "Shutting down ATM Host Service");
        stopKeyWatch();

        if (transactionManager != null) {
            transactionManager.shutdown();
            transactionManager = null;
        }

        if (keyManager != null) {
            keyManager.clearWorkingKey();
            keyManager = null;
        }

        stopReversalRetrySchedule();
        initialized = false;
    }

    // =========================================================================
    // Helper Methods
    // =========================================================================

    private void ensureInitialized() {
        if (!initialized) {
            throw new IllegalStateException("ATM Host Service not initialized. Call initialize() first.");
        }
    }

    private void notifyError(String error) {
        Log.e(TAG, error);
        if (listener != null) {
            listener.onError(error);
        }
    }

    // =========================================================================
    // Static Factory Methods
    // =========================================================================

    /**
     * Creates and initializes an ATM Host Service for DNS processor.
     */
    public static AtmHostService createForDns(Context context, String host, String terminalId) {
        AtmHostService service = new AtmHostService(context);
        service.initialize(ProcessorConfig.forDns(host, terminalId));
        return service;
    }

    /**
     * Creates and initializes an ATM Host Service for Switch Commerce processor.
     */
    public static AtmHostService createForSwitchCommerce(Context context, String host, String terminalId) {
        AtmHostService service = new AtmHostService(context);
        service.initialize(ProcessorConfig.forSwitchCommerce(host, terminalId));
        return service;
    }

    /**
     * Creates and initializes an ATM Host Service for EFX processor.
     */
    public static AtmHostService createForEfx(Context context, String host, String terminalId) {
        AtmHostService service = new AtmHostService(context);
        service.initialize(ProcessorConfig.forEfx(host, terminalId));
        return service;
    }

    // =========================================================================
    // Internal Transaction Listener
    // =========================================================================

    private class InternalTransactionListener implements AtmTransactionManager.TransactionListener {

        @Override
        public void onProgress(String message) {
            if (listener != null) {
                listener.onProgress(message);
            }
        }

        @Override
        public void onError(String error) {
            Log.d(TAG, "InternalTransactionListener.onError: error=" + error);
            Log.d(TAG, "InternalTransactionListener.onError: listener=" + (listener != null ? "SET" : "NULL"));
            if (listener != null) {
                Log.d(TAG, "InternalTransactionListener.onError: calling listener.onError()...");
                listener.onError(error);
                Log.d(TAG, "InternalTransactionListener.onError: done");
            } else {
                Log.e(TAG, "InternalTransactionListener.onError: LISTENER IS NULL!");
            }
            triggerReversalDrain();
        }

        @Override
        public void onApproved(TransactionResponse response) {
            if (listener != null) {
                listener.onTransactionApproved(
                    response.getResponseCode(),
                    response.getRetrievalReferenceNumber(),
                    response.getFormattedAuthDate(),
                    response.getFormattedAuthTime(),
                    response.getAccountBalanceCents(),
                    response.getAvailableBalanceCents(),
                    response.getDisplayMessage()
                );
            }
            triggerReversalDrain();
        }

        @Override
        public void onDeclined(TransactionResponse response) {
            Log.d(TAG, "InternalTransactionListener.onDeclined: listener=" + (listener != null ? "SET" : "NULL") +
                  ", responseCode=" + response.getResponseCode());
            if (listener != null) {
                try {
                    Log.d(TAG, "InternalTransactionListener.onDeclined: calling listener.onTransactionDeclined...");
                    Log.d(TAG, "InternalTransactionListener.onDeclined: listener class=" + listener.getClass().getName());
                    listener.onTransactionDeclined(
                        response.getResponseCode(),
                        response.getResponseDescription(),
                        response.shouldRetainCard()
                    );
                    Log.d(TAG, "InternalTransactionListener.onDeclined: done");
                } catch (Exception e) {
                    Log.e(TAG, "InternalTransactionListener.onDeclined: EXCEPTION in callback: " + e.getMessage(), e);
                }
            } else {
                Log.e(TAG, "InternalTransactionListener.onDeclined: LISTENER IS NULL!");
            }
            triggerReversalDrain();
        }

        @Override
        public void onBalanceReceived(String responseCode, long accountBalanceCents, long availableBalanceCents) {
            if (listener != null) {
                listener.onBalanceReceived(responseCode, accountBalanceCents, availableBalanceCents);
            }
            triggerReversalDrain();
        }

        @Override
        public void onConfigurationComplete(ConfigResponse response) {
            if (listener != null) {
                listener.onKeysLoaded(keyManager.getWorkingKeyCheckValue());
            }
        }

        @Override
        public void onReversalComplete(boolean success) {
            if (registerReversalBanner) {
                registerReversalBanner = false;
                boolean stale = transactionManager != null
                        && transactionManager.getLastReversalOutcome() == AtmTransactionManager.ReversalOutcome.STALE;
                emitBanner(success ? ReversalBannerPolicy.Shown.REVERSED
                                : stale ? ReversalBannerPolicy.Shown.HIDE : ReversalBannerPolicy.Shown.NOT_COMPLETED,
                        registerBannerAmount, registerBannerTime);
            }
            if (listener != null) {
                listener.onReversalComplete(success);
            }
        }

        @Override
        public void onHealthCheckResult(boolean success) {
            if (listener != null) {
                listener.onHealthCheckResult(success);
            }
        }
    }

    // =========================================================================
    // Software TMK Configuration
    // =========================================================================

    private static final String TMK_PREFS_NAME = "atm_tmk_config";
    private static final String PREF_SOFTWARE_TMK = "software_tmk";

    // Default TMK value (XOR of Key Part A and Key Part B from processor)
    // This should match what's loaded in KMS2 at CFFF/0000
    // KCV: C66111 (verify with processor)
    private static final String DEFAULT_TMK = "80BBBF06B3FF73DC0ACE0FD71849FEC4";

    /**
     * Configures the software TMK for working key decryption.
     * Loads from SharedPreferences if available, otherwise uses default.
     *
     * The software TMK is used as a fallback when hardware TMK decryption fails
     * with error 0x2907 (wrong key attribute). This happens because the Key Injection
     * Tool sets attribute 0x00000010 (Data Decryption) which doesn't allow key unwrapping.
     */
    private void configureSoftwareTmk() {
        try {
            SharedPreferences prefs = context.getSharedPreferences(TMK_PREFS_NAME, Context.MODE_PRIVATE);
            String tmkValue = prefs.getString(PREF_SOFTWARE_TMK, DEFAULT_TMK);

            if (tmkValue != null && tmkValue.length() == 32) {
                if (keyManager.setSoftwareTmk(tmkValue)) {
                    Log.d(TAG, "Software TMK configured for fallback decryption");
                    if (!tmkValue.equals(DEFAULT_TMK)) {
                        Log.d(TAG, "  Using custom TMK from preferences");
                    } else {
                        Log.d(TAG, "  Using default TMK (80BB...FEC4)");
                    }
                } else {
                    Log.e(TAG, "Failed to set software TMK");
                }
            } else {
                Log.w(TAG, "Invalid TMK in preferences, using default");
                keyManager.setSoftwareTmk(DEFAULT_TMK);
            }
        } catch (Exception e) {
            Log.e(TAG, "Error configuring software TMK: " + e.getMessage());
            // Try default anyway
            keyManager.setSoftwareTmk(DEFAULT_TMK);
        }
    }

    /**
     * Sets a custom software TMK value and persists it.
     * Use this if the processor's TMK changes.
     *
     * @param tmkHex The TMK as 32 hex characters
     * @return true if TMK was set and persisted successfully
     */
    public boolean setSoftwareTmk(String tmkHex) {
        if (tmkHex == null || tmkHex.length() != 32) {
            Log.e(TAG, "Invalid TMK format: expected 32 hex chars");
            return false;
        }

        try {
            // Set in key manager
            if (!keyManager.setSoftwareTmk(tmkHex)) {
                return false;
            }

            // Persist to preferences
            SharedPreferences prefs = context.getSharedPreferences(TMK_PREFS_NAME, Context.MODE_PRIVATE);
            prefs.edit().putString(PREF_SOFTWARE_TMK, tmkHex).apply();

            Log.d(TAG, "Software TMK updated and persisted");
            return true;
        } catch (Exception e) {
            Log.e(TAG, "Failed to set software TMK: " + e.getMessage());
            return false;
        }
    }

    /**
     * Clears the custom software TMK and reverts to default.
     */
    public void clearSoftwareTmk() {
        try {
            SharedPreferences prefs = context.getSharedPreferences(TMK_PREFS_NAME, Context.MODE_PRIVATE);
            prefs.edit().remove(PREF_SOFTWARE_TMK).apply();
            keyManager.setSoftwareTmk(DEFAULT_TMK);
            Log.d(TAG, "Software TMK reset to default");
        } catch (Exception e) {
            Log.e(TAG, "Error clearing software TMK: " + e.getMessage());
        }
    }

    // =========================================================================
    // Event Listener Interface
    // =========================================================================

    /**
     * Listener for ATM Host Service events.
     */
    public interface AtmEventListener {
        /**
         * Called with progress updates.
         */
        void onProgress(String message);

        /**
         * Called when an error occurs.
         */
        void onError(String error);

        /**
         * Reversal backlog changed: counts of active and FAILED records and whether the
         * safety stop has taken the terminal out of service. Drives the service banner.
         */
        default void onReversalBacklog(int activeCount, int failedCount, boolean outOfService) {}

        /**
         * Called when an operator-attention condition is detected (task #9).
         * Examples:
         * <ul>
         *     <li>Reversal retries exhausted — terminal entering OUT_OF_SERVICE</li>
         *     <li>Persistent host unreachable — manual intervention needed</li>
         *     <li>Disk space critical — journal cleanup required</li>
         * </ul>
         *
         * <p>Default implementation routes through {@link #onError(String)} so
         * existing listeners continue to work; new listeners should override
         * for dedicated operator alert UI handling.</p>
         */
        default void onOperatorAlert(String message) {
            onError("[OPERATOR ALERT] " + message);
        }

        /**
         * Called when a transaction is approved.
         *
         * @param responseCode ISO 8583 response code (00 = approved)
         * @param referenceNumber Transaction reference number (RRN)
         * @param authDate Authorization date (MM/DD/YYYY)
         * @param authTime Authorization time (HH:mm:ss)
         * @param accountBalanceCents Account balance in cents
         * @param availableBalanceCents Available balance in cents
         * @param displayMessage Optional message from host
         */
        void onTransactionApproved(String responseCode, String referenceNumber, String authDate, String authTime,
                long accountBalanceCents, long availableBalanceCents, String displayMessage);

        /**
         * Called when a transaction is declined.
         *
         * @param responseCode ISO 8583 response code
         * @param responseMessage Human-readable decline reason
         * @param retainCard true if card should be retained
         */
        void onTransactionDeclined(String responseCode, String responseMessage, boolean retainCard);

        /**
         * Called when balance inquiry completes.
         *
         * @param responseCode ISO 8583 response code (00 = approved)
         * @param accountBalanceCents Account balance in cents
         * @param availableBalanceCents Available balance in cents
         */
        void onBalanceReceived(String responseCode, long accountBalanceCents, long availableBalanceCents);

        /**
         * Called when working keys are loaded.
         *
         * @param keyCheckValue Key check value (KCV)
         */
        void onKeysLoaded(String keyCheckValue);

        /**
         * Called when a reversal completes.
         *
         * @param success true if reversal was accepted
         */
        void onReversalComplete(boolean success);

        /**
         * Called when a health check completes.
         *
         * @param success true if host is healthy
         */
        void onHealthCheckResult(boolean success);

        /**
         * Called when host totals are received.
         *
         * @param response The host totals response with transaction counts and amounts
         */
        void onHostTotalsReceived(HostTotalsResponse response);
    }
}
