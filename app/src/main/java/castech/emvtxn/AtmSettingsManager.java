package castech.emvtxn;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

/**
 * Manages persistent storage of ATM configuration settings.
 * Uses regular SharedPreferences (encryption disabled due to Castle terminal compatibility).
 */
public class AtmSettingsManager {

    private static final String TAG = "AtmSettingsManager";

    // Preference file names
    private static final String HOST_PREFS_FILE = "atm_host_settings";
    private static final String REGULAR_PREFS_FILE = "atm_settings";

    // Host configuration keys
    private static final String KEY_HOST_ADDRESS = "host_address";
    private static final String KEY_HOST_PORT = "host_port";
    private static final String KEY_TERMINAL_ID = "terminal_id";
    private static final String KEY_PROCESSOR_TYPE = "processor_type";

    // Regular preference keys (non-sensitive data)
    private static final String KEY_USE_FLAT_FEE = "use_flat_fee";
    private static final String KEY_TIPS_ENABLED = "tips_enabled";   // TIP-01 (6.2.14)
    private static final String KEY_SWIPE_ENABLED = "swipe_enabled"; // MSR-01 (6.2.14)
    private static final String KEY_RECEIPT_PRINTING = "receipt_printing"; // RCPT-04 (6.2.21)
    private static final String KEY_AUTO_BATCH_TIME = "auto_batch_time"; // BATCH-01 (6.2.27)
    private static final String KEY_FLAT_FEE_AMOUNT = "flat_fee_amount";
    private static final String KEY_PERCENTAGE_FEE = "percentage_fee";
    private static final String KEY_MIN_AMOUNT = "min_amount";
    private static final String KEY_MAX_AMOUNT = "max_amount";
    private static final String KEY_SETTINGS_INITIALIZED = "settings_initialized";

    private final Context context;
    private SharedPreferences hostPrefs;
    private SharedPreferences regularPrefs;
    private boolean initialized = false;

    /**
     * Creates a new AtmSettingsManager instance.
     *
     * @param context Application context
     */
    public AtmSettingsManager(Context context) {
        this.context = context.getApplicationContext();
        initialize();
    }

    /**
     * Initializes the SharedPreferences instances.
     */
    private void initialize() {
        try {
            // Use regular SharedPreferences (encryption disabled for Castle terminal compatibility)
            hostPrefs = context.getSharedPreferences(HOST_PREFS_FILE, Context.MODE_PRIVATE);
            regularPrefs = context.getSharedPreferences(REGULAR_PREFS_FILE, Context.MODE_PRIVATE);

            initialized = true;
            Log.d(TAG, "Settings manager initialized successfully");

        } catch (Exception e) {
            Log.e(TAG, "Failed to initialize preferences: " + e.getMessage());
            initialized = false;
        }
    }

    /**
     * Checks if this is the first time the app is running (no saved settings).
     *
     * @return true if no settings have been saved yet
     */
    public boolean isFirstRun() {
        return !regularPrefs.getBoolean(KEY_SETTINGS_INITIALIZED, false);
    }

    /**
     * Loads all saved settings into GlobalPara.
     * Should be called during app startup after SDK initialization.
     */
    public void loadSettings() {
        if (!initialized) {
            Log.e(TAG, "Settings manager not initialized");
            return;
        }

        Log.d(TAG, "Loading ATM settings from storage");

        // If SharedPreferences is empty (fresh install OR — under CasHUB — the agent
        // clean-reinstalled the app on boot and wiped app data), try to restore the
        // config from KMS-II storage, which survives reinstalls. Then re-persist it
        // to SharedPreferences so the rest of this method loads the restored values.
        if (isFirstRun()) {
            Log.w(TAG, "No saved settings (fresh install/reinstall) — attempting KMS-II restore");
            if (KmsConfigStore.restore()) {
                persistToPrefs();  // write the KMS-restored GlobalPara values into prefs
                Log.w(TAG, "Settings restored from KMS-II backup and re-persisted to prefs");
            }
        }

        // Load host configuration
        GlobalPara.atmHostAddress = hostPrefs.getString(KEY_HOST_ADDRESS, "");
        GlobalPara.atmHostPort = hostPrefs.getInt(KEY_HOST_PORT, 8002);
        GlobalPara.atmTerminalId = hostPrefs.getString(KEY_TERMINAL_ID, "");
        GlobalPara.atmProcessorType = hostPrefs.getString(KEY_PROCESSOR_TYPE, "DNS");

        // Load fee configuration
        GlobalPara.atmUseFlatFee = regularPrefs.getBoolean(KEY_USE_FLAT_FEE, true);
        GlobalPara.atmTipsEnabled = regularPrefs.getBoolean(KEY_TIPS_ENABLED, false);
        GlobalPara.atmSwipeEnabled = regularPrefs.getBoolean(KEY_SWIPE_ENABLED, true);
        GlobalPara.atmReceiptPrinting = regularPrefs.getBoolean(KEY_RECEIPT_PRINTING, true);
        GlobalPara.atmAutoBatchTime = loadAutoBatchTime(regularPrefs);
        GlobalPara.atmFlatFeeAmount = getDouble(regularPrefs, KEY_FLAT_FEE_AMOUNT, 3.00);
        GlobalPara.atmPercentageFee = getDouble(regularPrefs, KEY_PERCENTAGE_FEE, 0.0);
        GlobalPara.atmMinAmount = getDouble(regularPrefs, KEY_MIN_AMOUNT, 20.00);
        GlobalPara.atmMaxAmount = getDouble(regularPrefs, KEY_MAX_AMOUNT, 500.00);

        // CENTRAL CONFIG: whatever CasHUB pushed for this package is authoritative
        // and overrides the local values above. The agent re-serves it on every
        // boot, so a CasHUB-managed terminal never needs on-terminal entry. Persist
        // the applied values to prefs (so hasHostConfiguration()/admin screen see
        // them) and to KMS-II (so they survive even if the param is later removed).
        if (CasHubParams.applyToConfig(context)) {
            persistToPrefs();
            KmsConfigStore.backup();
            Log.w(TAG, "CasHUB central config applied and persisted (overrides local)");
        }

        Log.d(TAG, "Settings loaded - Host: " + GlobalPara.atmHostAddress +
                ", Port: " + GlobalPara.atmHostPort +
                ", Terminal: " + GlobalPara.atmTerminalId +
                ", Processor: " + GlobalPara.atmProcessorType);
        Log.d(TAG, "Fee settings - Flat: " + GlobalPara.atmUseFlatFee +
                ", Amount: $" + GlobalPara.atmFlatFeeAmount +
                ", Min: $" + GlobalPara.atmMinAmount +
                ", Max: $" + GlobalPara.atmMaxAmount);
    }

    /**
     * Saves all current GlobalPara settings to persistent storage.
     * Should be called when settings are changed in the admin screen.
     */
    public void saveSettings() {
        if (!initialized) {
            Log.e(TAG, "Settings manager not initialized");
            return;
        }

        Log.d(TAG, "Saving ATM settings to storage");

        persistToPrefs();

        // Also back up to KMS-II so the config survives a CasHUB clean-reinstall,
        // which wipes SharedPreferences (see KmsConfigStore).
        KmsConfigStore.backup();

        Log.d(TAG, "Settings saved successfully");
    }

    /**
     * Public wrapper for {@link #persistToPrefs()} so a live CasHUB parameter
     * update (handled off the admin screen) can flush the applied GlobalPara
     * config into SharedPreferences. Does not touch KMS-II.
     */
    public void persistCurrentToPrefs() {
        if (!initialized) return;
        persistToPrefs();
    }

    /**
     * Writes the current GlobalPara ATM config to SharedPreferences. Does NOT
     * touch KMS-II (used by the KMS restore path to avoid a redundant re-backup).
     */
    private void persistToPrefs() {
        // Save host configuration
        SharedPreferences.Editor hostEditor = hostPrefs.edit();
        hostEditor.putString(KEY_HOST_ADDRESS, GlobalPara.atmHostAddress);
        hostEditor.putInt(KEY_HOST_PORT, GlobalPara.atmHostPort);
        hostEditor.putString(KEY_TERMINAL_ID, GlobalPara.atmTerminalId);
        hostEditor.putString(KEY_PROCESSOR_TYPE, GlobalPara.atmProcessorType);
        hostEditor.apply();

        // Save fee configuration
        SharedPreferences.Editor regularEditor = regularPrefs.edit();
        regularEditor.putBoolean(KEY_USE_FLAT_FEE, GlobalPara.atmUseFlatFee);
        regularEditor.putBoolean(KEY_TIPS_ENABLED, GlobalPara.atmTipsEnabled);
        regularEditor.putBoolean(KEY_SWIPE_ENABLED, GlobalPara.atmSwipeEnabled);
        regularEditor.putBoolean(KEY_RECEIPT_PRINTING, GlobalPara.atmReceiptPrinting);
        regularEditor.putString(KEY_AUTO_BATCH_TIME, GlobalPara.atmAutoBatchTime.toParam());
        putDouble(regularEditor, KEY_FLAT_FEE_AMOUNT, GlobalPara.atmFlatFeeAmount);
        putDouble(regularEditor, KEY_PERCENTAGE_FEE, GlobalPara.atmPercentageFee);
        putDouble(regularEditor, KEY_MIN_AMOUNT, GlobalPara.atmMinAmount);
        putDouble(regularEditor, KEY_MAX_AMOUNT, GlobalPara.atmMaxAmount);
        regularEditor.putBoolean(KEY_SETTINGS_INITIALIZED, true);
        regularEditor.apply();
    }

    /**
     * Saves only the host configuration settings.
     * Called when host settings are changed in admin screen.
     */
    public void saveHostSettings() {
        if (!initialized) {
            Log.e(TAG, "Settings manager not initialized");
            return;
        }

        SharedPreferences.Editor editor = hostPrefs.edit();
        editor.putString(KEY_HOST_ADDRESS, GlobalPara.atmHostAddress);
        editor.putInt(KEY_HOST_PORT, GlobalPara.atmHostPort);
        editor.putString(KEY_TERMINAL_ID, GlobalPara.atmTerminalId);
        editor.putString(KEY_PROCESSOR_TYPE, GlobalPara.atmProcessorType);
        editor.apply();

        // Mark settings as initialized
        regularPrefs.edit().putBoolean(KEY_SETTINGS_INITIALIZED, true).apply();

        KmsConfigStore.backup();  // survive CasHUB reinstall
        Log.d(TAG, "Host settings saved");
    }

    /**
     * Saves only the fee configuration settings.
     * Called when fee settings are changed in admin screen.
     */
    public void saveFeeSettings() {
        if (!initialized) {
            Log.e(TAG, "Settings manager not initialized");
            return;
        }

        SharedPreferences.Editor editor = regularPrefs.edit();
        editor.putBoolean(KEY_USE_FLAT_FEE, GlobalPara.atmUseFlatFee);
        editor.putBoolean(KEY_TIPS_ENABLED, GlobalPara.atmTipsEnabled);
        editor.putBoolean(KEY_SWIPE_ENABLED, GlobalPara.atmSwipeEnabled);
        editor.putBoolean(KEY_RECEIPT_PRINTING, GlobalPara.atmReceiptPrinting);
        editor.putString(KEY_AUTO_BATCH_TIME, GlobalPara.atmAutoBatchTime.toParam());
        putDouble(editor, KEY_FLAT_FEE_AMOUNT, GlobalPara.atmFlatFeeAmount);
        putDouble(editor, KEY_PERCENTAGE_FEE, GlobalPara.atmPercentageFee);
        putDouble(editor, KEY_MIN_AMOUNT, GlobalPara.atmMinAmount);
        putDouble(editor, KEY_MAX_AMOUNT, GlobalPara.atmMaxAmount);
        editor.putBoolean(KEY_SETTINGS_INITIALIZED, true);
        editor.apply();

        KmsConfigStore.backup();  // survive CasHUB reinstall
        Log.d(TAG, "Fee settings saved");
    }

    /**
     * Clears all saved settings.
     * Use with caution - this will reset all configuration to defaults.
     */
    public void clearAllSettings() {
        if (!initialized) {
            Log.e(TAG, "Settings manager not initialized");
            return;
        }

        hostPrefs.edit().clear().apply();
        regularPrefs.edit().clear().apply();

        Log.d(TAG, "All settings cleared");
    }

    /**
     * Checks if host configuration has been set.
     *
     * @return true if host address and terminal ID are configured
     */
    public boolean hasHostConfiguration() {
        String hostAddress = hostPrefs.getString(KEY_HOST_ADDRESS, "");
        String terminalId = hostPrefs.getString(KEY_TERMINAL_ID, "");
        return hostAddress != null && !hostAddress.isEmpty() &&
               terminalId != null && !terminalId.isEmpty();
    }

    // Getter methods for ATM host initialization

    /**
     * Gets the configured processor type.
     * @return Processor type string (DNS, SWITCH_COMMERCE, EFX)
     */
    public String getProcessorType() {
        return GlobalPara.atmProcessorType;
    }

    /**
     * Gets the configured host address.
     * @return Host address string
     */
    public String getHostAddress() {
        return GlobalPara.atmHostAddress;
    }

    /**
     * Gets the configured terminal ID.
     * @return Terminal ID string
     */
    public String getTerminalId() {
        return GlobalPara.atmTerminalId;
    }

    /**
     * Gets the configured host port.
     * @return Host port number
     */
    public int getHostPort() {
        return GlobalPara.atmHostPort;
    }

    // Helper methods for storing doubles (SharedPreferences doesn't support double directly)

    private void putDouble(SharedPreferences.Editor editor, String key, double value) {
        editor.putLong(key, Double.doubleToRawLongBits(value));
    }

    private double getDouble(SharedPreferences prefs, String key, double defaultValue) {
        if (!prefs.contains(key)) {
            return defaultValue;
        }
        return Double.longBitsToDouble(prefs.getLong(key, Double.doubleToRawLongBits(defaultValue)));
    }

    /**
     * Gets a summary of current settings for display.
     *
     * @return String summary of settings
     */
    public String getSettingsSummary() {
        StringBuilder sb = new StringBuilder();
        sb.append("Host: ").append(GlobalPara.atmHostAddress.isEmpty() ? "(not set)" : GlobalPara.atmHostAddress);
        sb.append("\nPort: ").append(GlobalPara.atmHostPort);
        sb.append("\nTerminal ID: ").append(GlobalPara.atmTerminalId.isEmpty() ? "(not set)" : GlobalPara.atmTerminalId);
        sb.append("\nProcessor: ").append(GlobalPara.atmProcessorType);
        sb.append("\nTips: ").append(GlobalPara.atmTipsEnabled ? "on" : "off");
        sb.append("\nSwipe: ").append(GlobalPara.atmSwipeEnabled ? "on" : "off");
        sb.append("\nReceipt printing: ").append(GlobalPara.atmReceiptPrinting ? "on" : "off");
        sb.append("\nFee Type: ").append(GlobalPara.atmUseFlatFee ? "Flat" : "Percentage");
        if (GlobalPara.atmUseFlatFee) {
            sb.append("\nFee Amount: $").append(String.format("%.2f", GlobalPara.atmFlatFeeAmount));
        } else {
            sb.append("\nFee Percent: ").append(String.format("%.2f%%", GlobalPara.atmPercentageFee));
        }
        sb.append("\nMin Amount: $").append(String.format("%.2f", GlobalPara.atmMinAmount));
        sb.append("\nMax Amount: $").append(String.format("%.2f", GlobalPara.atmMaxAmount));
        return sb.toString();
    }

    /** BATCH-01: the stored auto_batch_time; off when absent or unreadable. */
    private static AutoBatchTime loadAutoBatchTime(SharedPreferences prefs) {
        try {
            return AutoBatchTime.parse(prefs.getString(KEY_AUTO_BATCH_TIME, "off"));
        } catch (RuntimeException bad) {
            return AutoBatchTime.OFF;
        }
    }
}
