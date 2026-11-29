package castech.emvtxn;

import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.text.InputType;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.fragment.app.Fragment;

import java.util.ArrayList;
import java.util.List;

import castech.emvtxn.atm.host.AtmHostService;
import castech.emvtxn.atm.host.CastleKeyManager;
import castech.emvtxn.test.EmvCryptogramTest;

/**
 * Admin Configuration Fragment for Cashless ATM
 * Features:
 * - PIN-protected access (4-6 digit PIN)
 * - Fee configuration (flat/percentage)
 * - Withdrawal limits
 * - Host settings (processor, host, port, terminal ID)
 * - Key management (TMK injection, working key download)
 * - Diagnostics (printer test, card reader test)
 */
public class Fragment_page_admin_atm extends Fragment {
    private static final String TAG = "AdminATM";
    private static final String PREFS_NAME = "ATM_Admin_Prefs";
    private static final String KEY_FAILED_ATTEMPTS = "failed_attempts";
    private static final String KEY_LOCKOUT_TIME = "lockout_time";
    private static final int MAX_FAILED_ATTEMPTS = 3;
    private static final long LOCKOUT_DURATION_MS = 5 * 60 * 1000; // 5 minutes

    // Admin PINs (SEC-03, 6.2.15): pushed from CasHUB (`admin_pin` per merchant/terminal,
    // `super_admin_pin` for TFI), kept only as salted hashes in AdminPinStore. Until 6.2.14 both
    // were constants in this file — identical on every terminal and readable from the APK.
    // Super Admin sees everything; Normal Admin is limited to Reversal Management, View
    // Transaction History, WiFi, and Diagnostics. No fallback PIN: an unconfigured terminal
    // refuses Admin until CasHUB pushes one (CasHUB has been mandatory since 6.2.9).

    // Access tiers returned by verifyPinTier().
    private static final int ACCESS_NONE = 0;
    private static final int ACCESS_NORMAL = 1;
    private static final int ACCESS_SUPER = 2;

    private static MainActivity mainActivity = null;
    private View rootView;
    private boolean isAuthenticated = false;
    private int accessLevel = ACCESS_NONE;  // set on successful admin login
    private boolean isUserVisible = false;  // Track actual user visibility from setMenuVisibility

    // UI Elements - Fee Configuration

    // UI Elements - Withdrawal Limits

    // UI Elements - Host Settings
    private TextView txvHostStatus;
    // Fee / limits / host are CasHUB-managed since 6.2.9: read-only text, no inputs.
    private TextView txvFeeConfig;
    private TextView txvLimits;
    private TextView txvHostConfig;
    private TextView txvNetwork;
    // RPT-02 (6.2.13): MyView push status line + Super-only Retry now
    private TextView txvReporting;
    private Button btnReportingRetry;

    // UI Elements - Terminal Info
    private TextView txvTerminalInfo;

    // UI Elements - Buttons
    private Button btnRequestNewKey;
    private Button btnTestPrinter;

    // Network Configuration (NET-03, 6.2.28): one button per native settings page
    private Button btnWifiSettings;     // ADM-09: opens the Android Wi‑Fi panel
    private Button btnEthernetSettings; // NET-02: opens the native Ethernet settings page
    private Button btnMobileSettings;   // NET-03: opens the native mobile network (SIM) page
    /** Re-renders the Network Configuration card while Admin is in front and the network changes. */
    private android.net.ConnectivityManager.NetworkCallback adminNetworkCallback;
    private final android.os.Handler networkCardHandler = new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable networkCardRefresh = () -> { if (isAuthenticated && isAdded()) renderNetworkCard(); };
    /** Set while the code (not the operator) moves the WiFi switch. */
    private Button btnTestCardReader;
    private Button btnSaveSettings;
    private Button btnClearHistory;
    private Button btnViewHistory;            // HIST-01 (6.2.16)
    private Button btnReprintReceipt;         // RCPT-02 (6.2.19)
    private TextView txvTransactionStats;     // HIST-01 (6.2.16)
    private Button btnExit;

    // UI Elements - Reversal Management
    private TextView txvReversalStatus;
    private Button btnProcessReversals;
    private LinearLayout layReversalRecords;

    // UI Elements - POS Mode (semi-integrated proxy)
    private CheckBox cbEnablePosMode;
    private EditText edtPosProxyUrl;
    private EditText edtPosAccessKey;
    private TextView txvPosStatus;
    private castech.emvtxn.pos.PosConfig posConfig;

    // Processor list

    // UI Elements - Kiosk Mode
    private android.widget.Switch switchKioskMode;
    private android.widget.Switch switchAutoStart;
    private android.widget.Switch switchScreenAlwaysOn;
    private android.widget.Switch switchAutoReboot;
    private Button btnApplyKiosk;

    // For cleanup - track pending operations
    private android.os.Handler connectionHandler;
    private Runnable connectionCheckRunnable;
    private AtmHostService.AtmEventListener currentEventListener;

    public Fragment_page_admin_atm(MainActivity activity) {
        mainActivity = activity;
    }

    // Required no-arg constructor for Android fragment restoration on activity
    // recreation (see Fragment_page_main_menu). mainActivity is static so it
    // survives. Without this, recreation crashed with NoSuchMethodException.
    public Fragment_page_admin_atm() {
    }

    @Override
    public View onCreateView(LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState) {
        try {
            rootView = inflater.inflate(R.layout.fragment_page_admin_atm, container, false);
            initializeViews();
            loadSettings();
            setupListeners();
            updateTerminalInfo();

            // Initially hide content until PIN verified
            setContentVisible(false);

            // Show PIN dialog after a short delay to ensure view is ready
            // This fixes the blank screen on first selection issue
            // IMPORTANT: Use isUserVisible (set by setMenuVisibility) instead of isVisible()
            // because isVisible() returns true even when ViewPager pre-creates adjacent fragments
            rootView.post(() -> {
                if (isUserVisible && !isAuthenticated && !pinDialogShown) {
                    Log.d(TAG, "onCreateView post: showing PIN dialog (isUserVisible=true)");
                    pinDialogShown = true;
                    showPinDialog();
                } else {
                    Log.d(TAG, "onCreateView post: NOT showing PIN dialog (isUserVisible=" + isUserVisible + ", isAuthenticated=" + isAuthenticated + ", pinDialogShown=" + pinDialogShown + ")");
                }
            });

            return rootView;
        } catch (Exception e) {
            Log.e(TAG, "Error creating admin view: " + e.getMessage());
            android.widget.FrameLayout fallback = new android.widget.FrameLayout(inflater.getContext());
            fallback.setBackgroundColor(0xFFFF0000); // Red = admin error
            return fallback;
        }
    }

    // Track if PIN dialog has been shown for this session
    private boolean pinDialogShown = false;

    @Override
    public void setMenuVisibility(boolean menuVisible) {
        super.setMenuVisibility(menuVisible);
        isUserVisible = menuVisible;  // Track user visibility for onCreateView post check
        Log.d(TAG, "setMenuVisibility: " + menuVisible + ", authenticated: " + isAuthenticated);

        // Only show PIN dialog when this page becomes visible and we haven't authenticated yet
        if (menuVisible && !isAuthenticated && !pinDialogShown && rootView != null) {
            Log.d(TAG, "Admin page now visible - showing PIN dialog");
            pinDialogShown = true;
            showPinDialog();
        }
    }

    @Override
    public void onResume() {
        super.onResume();
        // NET-03: back from a Wi-Fi / Ethernet / mobile settings page, show the result; then keep
        // the card live while Admin is in front (docking, Wi-Fi joining, LTE taking over).
        if (isAuthenticated) renderNetworkCard();
        registerAdminNetworkCallback();
        // Reset pinDialogShown if we're coming back to admin and not authenticated
        if (!isAuthenticated) {
            pinDialogShown = false;
        }
        // Refresh reversal status — host may have been initialized since fragment created
        updateReversalStatus();
    }

    @Override
    public void onPause() {
        super.onPause();
        unregisterAdminNetworkCallback();
    }

    /** NET-03: network changes while Admin is resumed re-render the card (debounced, they come in bursts). */
    private void registerAdminNetworkCallback() {
        if (adminNetworkCallback != null || getContext() == null) return;
        android.net.ConnectivityManager cm = (android.net.ConnectivityManager)
                getContext().getApplicationContext().getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) return;
        adminNetworkCallback = new android.net.ConnectivityManager.NetworkCallback() {
            private void changed() {
                networkCardHandler.removeCallbacks(networkCardRefresh);
                networkCardHandler.postDelayed(networkCardRefresh, 1000);
            }
            @Override public void onAvailable(android.net.Network n) { changed(); }
            @Override public void onLost(android.net.Network n) { changed(); }
            @Override public void onLinkPropertiesChanged(android.net.Network n, android.net.LinkProperties lp) { changed(); }
        };
        try { cm.registerDefaultNetworkCallback(adminNetworkCallback); }
        catch (Throwable t) { adminNetworkCallback = null; Log.w(TAG, "admin network callback: " + t.getMessage()); }
    }

    private void unregisterAdminNetworkCallback() {
        networkCardHandler.removeCallbacks(networkCardRefresh);
        if (adminNetworkCallback == null || getContext() == null) return;
        android.net.ConnectivityManager cm = (android.net.ConnectivityManager)
                getContext().getApplicationContext().getSystemService(Context.CONNECTIVITY_SERVICE);
        try { if (cm != null) cm.unregisterNetworkCallback(adminNetworkCallback); } catch (Throwable ignore) {}
        adminNetworkCallback = null;
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();

        // Cancel any pending connection checks
        if (connectionHandler != null && connectionCheckRunnable != null) {
            connectionHandler.removeCallbacks(connectionCheckRunnable);
        }
        connectionHandler = null;
        connectionCheckRunnable = null;

        // Clear event listener to prevent callbacks to destroyed fragment
        if (mainActivity != null) {
            AtmHostService hostService = mainActivity.getAtmHostService();
            if (hostService != null && currentEventListener != null) {
                hostService.setEventListener(null);
            }
        }
        currentEventListener = null;

        // Clear view reference
        rootView = null;

        Log.d(TAG, "onDestroyView: cleaned up handlers and listeners");
    }

    private void initializeViews() {
        // Fee / limits / host: CasHUB-managed, read-only (6.2.9)
        txvFeeConfig = rootView.findViewById(R.id.txvFeeConfig);
        txvLimits = rootView.findViewById(R.id.txvLimits);
        txvHostConfig = rootView.findViewById(R.id.txvHostConfig);
        txvHostStatus = rootView.findViewById(R.id.txvHostStatus);

        // Terminal Info
        txvTerminalInfo = rootView.findViewById(R.id.txvTerminalInfo);
        txvNetwork = rootView.findViewById(R.id.txvNetwork);
        txvReporting = rootView.findViewById(R.id.txvReporting);
        btnReportingRetry = rootView.findViewById(R.id.btnReportingRetry);

        // Buttons
        btnRequestNewKey = rootView.findViewById(R.id.btnRequestNewKey);
        btnTestPrinter = rootView.findViewById(R.id.btnTestPrinter);
        btnTestCardReader = rootView.findViewById(R.id.btnTestCardReader);
        btnSaveSettings = rootView.findViewById(R.id.btnSaveSettings);
        btnClearHistory = rootView.findViewById(R.id.btnClearHistory);
        btnViewHistory = rootView.findViewById(R.id.btnViewHistory);
        btnReprintReceipt = rootView.findViewById(R.id.btnReprintReceipt);
        txvTransactionStats = rootView.findViewById(R.id.txvTransactionStats);
        btnExit = rootView.findViewById(R.id.btnExit);

        // POS Mode controls
        cbEnablePosMode = rootView.findViewById(R.id.cbEnablePosMode);
        edtPosProxyUrl = rootView.findViewById(R.id.edtPosProxyUrl);
        edtPosAccessKey = rootView.findViewById(R.id.edtPosAccessKey);
        txvPosStatus = rootView.findViewById(R.id.txvPosStatus);
        posConfig = new castech.emvtxn.pos.PosConfig(getContext());
        loadPosSettings();

        // Reversal Management
        txvReversalStatus = rootView.findViewById(R.id.txvReversalStatus);
        btnProcessReversals = rootView.findViewById(R.id.btnProcessReversals);
        layReversalRecords = rootView.findViewById(R.id.layReversalRecords);

        // Kiosk Mode
        switchKioskMode = rootView.findViewById(R.id.switchKioskMode);
        switchAutoStart = rootView.findViewById(R.id.switchAutoStart);
        switchScreenAlwaysOn = rootView.findViewById(R.id.switchScreenAlwaysOn);
        switchAutoReboot = rootView.findViewById(R.id.switchAutoReboot);
        btnApplyKiosk = rootView.findViewById(R.id.btnApplyKiosk);

        // Network Configuration (NET-03)
        btnWifiSettings = rootView.findViewById(R.id.btnWifiSettings);
        btnEthernetSettings = rootView.findViewById(R.id.btnEthernetSettings);
        btnMobileSettings = rootView.findViewById(R.id.btnMobileSettings);
        setupNetworkButtons();
    }

    // ==================== Network Configuration ====================
    // NET-03 (6.2.28): one section for Wi-Fi, Ethernet and mobile. The status is the Network card
    // (renderNetworkCard), kept live by onResume and the admin network callback; each button opens
    // the terminal's native page (ADM-09 Wi-Fi panel since 6.2.15). No Refresh button, no switches.

    private void setupNetworkButtons() {
        if (btnWifiSettings != null) btnWifiSettings.setOnClickListener(v -> openWifiPanel());
        if (btnEthernetSettings != null) btnEthernetSettings.setOnClickListener(v -> openEthernetSettings());
        if (btnMobileSettings != null) btnMobileSettings.setOnClickListener(v -> openMobileSettings());
    }

    /**
     * Opens Android's Wi‑Fi panel (a system sheet over this screen: toggle, network list, password
     * prompt; DONE returns here). Falls back to the full Wi‑Fi settings page if a build has no panel.
     * Admin is PIN-protected, so only an operator ever reaches this.
     */
    private void openWifiPanel() {
        if (getContext() == null) return;
        try {
            startActivity(new android.content.Intent(AdminWifi.PANEL_ACTION));
            Log.d(TAG, "Wi-Fi panel opened");
        } catch (android.content.ActivityNotFoundException noPanel) {
            try {
                startActivity(new android.content.Intent(AdminWifi.SETTINGS_ACTION));
                Log.w(TAG, "Wi-Fi panel not available - opened Wi-Fi settings instead");
            } catch (android.content.ActivityNotFoundException none) {
                Toast.makeText(getContext(), "Wi-Fi settings are not available on this terminal", Toast.LENGTH_LONG).show();
                Log.e(TAG, "No Wi-Fi settings activity on this build");
            }
        }
    }


    /**
     * NET-02 (6.2.28): opens the terminal's own Ethernet settings page (on/off and IP settings for
     * the LAN cradle). Back returns here. No switch of ours, by owner decision.
     */
    private void openEthernetSettings() {
        if (getContext() == null) return;
        try {
            startActivity(new android.content.Intent(AdminNetwork.ETHERNET_SETTINGS_ACTION));
            Log.d(TAG, "Ethernet settings opened");
        } catch (android.content.ActivityNotFoundException none) {
            Toast.makeText(getContext(), "Ethernet settings are not available on this terminal", Toast.LENGTH_LONG).show();
            Log.e(TAG, "No Ethernet settings activity on this build");
        }
    }

    /**
     * NET-03 (6.2.28): opens the terminal's mobile network page (SIM, mobile data, APN); "Network &amp;
     * internet" if a build lacks it. APN itself stays CasHUB-managed (6.2.10).
     */
    private void openMobileSettings() {
        if (getContext() == null) return;
        try {
            startActivity(new android.content.Intent(AdminNetwork.MOBILE_SETTINGS_ACTION));
            Log.d(TAG, "Mobile network settings opened");
        } catch (android.content.ActivityNotFoundException noMobile) {
            try {
                startActivity(new android.content.Intent(AdminNetwork.MOBILE_FALLBACK_ACTION));
                Log.w(TAG, "Mobile network page not available - opened Network & internet instead");
            } catch (android.content.ActivityNotFoundException none) {
                Toast.makeText(getContext(), "Mobile network settings are not available on this terminal", Toast.LENGTH_LONG).show();
                Log.e(TAG, "No mobile network settings activity on this build");
            }
        }
    }

    /**
     * NET-03/NET-04: what Castle's settings service knows about the joined Wi-Fi (keys lower-cased:
     * the SSID key, networktype = security, mac, dhcp, ...). Its map carries the SSID even where
     * WifiInfo hides it. Its address fields are the STATIC settings (0.0.0.0 on DHCP), so the card
     * takes live addresses from LinkProperties instead. Binder call: worker thread only.
     */
    private static java.util.Map<String, String> castlesWifiConfig() {
        java.util.Map<String, String> out = new java.util.HashMap<>();
        try {
            java.util.Map<?, ?> cfg = new CTOS.CtSettings().getWifiConfig();
            if (cfg != null) {
                for (java.util.Map.Entry<?, ?> e : cfg.entrySet()) {
                    if (e.getKey() == null || e.getValue() == null) continue;
                    String k = String.valueOf(e.getKey()).toLowerCase(java.util.Locale.US);
                    out.put(k.contains("ssid") ? "ssid" : k, String.valueOf(e.getValue()).replace("\"", "").trim());
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "getWifiConfig failed: " + t.getMessage());
        }
        return out;
    }

    private void setupListeners() {
        // Request New Key button (the only host action left on the terminal, 6.2.9)
        btnRequestNewKey.setOnClickListener(v -> requestNewWorkingKey());

        // Test Printer button
        btnTestPrinter.setOnClickListener(v -> testPrinter());

        // Test Card Reader button
        btnTestCardReader.setOnClickListener(v -> testCardReader());

        // Save Settings button
        btnSaveSettings.setOnClickListener(v -> saveSettings());
        // Clear Transaction History (6.2.11): closed batches only, Super
        if (btnClearHistory != null) btnClearHistory.setOnClickListener(v -> clearClosedBatches());
        // View Transaction History (HIST-01, 6.2.16): both tiers, read-only
        if (btnViewHistory != null) btnViewHistory.setOnClickListener(v -> viewTransactionHistory());
        // Reprint Receipt (RCPT-02, 6.2.19): both tiers, duplicate from the journal
        if (btnReprintReceipt != null) btnReprintReceipt.setOnClickListener(v -> reprintReceipt());

        // Exit button
        btnExit.setOnClickListener(v -> exitAdmin());

        // Reversal Management buttons
        if (btnProcessReversals != null) {
            btnProcessReversals.setOnClickListener(v -> processPendingReversals());
        }

        // Update reversal status
        updateReversalStatus();

        // Kiosk Mode controls
        if (switchKioskMode != null) {
            switchKioskMode.setChecked(GlobalPara.atmKioskMode);
            switchAutoStart.setChecked(GlobalPara.atmAutoStartOnBoot);
            switchScreenAlwaysOn.setChecked(GlobalPara.atmScreenAlwaysOn);
            switchAutoReboot.setChecked(GlobalPara.atmAutoReboot);

            // Master toggle enables/disables sub-switches
            switchKioskMode.setOnCheckedChangeListener((buttonView, isChecked) -> {
                switchAutoStart.setEnabled(isChecked);
                switchScreenAlwaysOn.setEnabled(isChecked);
                switchAutoReboot.setEnabled(isChecked);
            });

            // Set initial enabled state
            switchAutoStart.setEnabled(switchKioskMode.isChecked());
            switchScreenAlwaysOn.setEnabled(switchKioskMode.isChecked());
            switchAutoReboot.setEnabled(switchKioskMode.isChecked());
        }

        if (btnApplyKiosk != null) {
            btnApplyKiosk.setOnClickListener(v -> applyKioskSettings());
        }
    }

    // ==================== PIN Protection ====================

    private void showPinDialog() {
        if (isLockedOut()) {
            long remainingTime = getRemainingLockoutTime();
            long minutes = remainingTime / 60000;
            long seconds = (remainingTime % 60000) / 1000;
            Toast.makeText(getContext(),
                String.format("Locked out. Try again in %d:%02d", minutes, seconds),
                Toast.LENGTH_LONG).show();
            exitAdmin();
            return;
        }

        if (!adminPinConfigured()) {
            // Only reachable on a build made without admin-pins.properties (no built-in Super PIN)
            // on a terminal that has had nothing pushed. Release builds always carry the built-in PIN.
            new AlertDialog.Builder(getContext())
                    .setTitle("Admin PIN not available")
                    .setMessage("No Admin PIN is available on this terminal.\nThis build has no built-in Super Admin PIN and none has been pushed from CasHUB.")
                    .setPositiveButton("OK", (d, w) -> exitAdmin())
                    .setCancelable(false)
                    .show();
            Log.w(TAG, "Admin refused: no PIN available (SEC-03/SEC-05)");
            return;
        }

        AlertDialog.Builder builder = new AlertDialog.Builder(getContext());
        builder.setTitle("Admin PIN Required");

        final EditText input = new EditText(getContext());
        input.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        input.setHint("Enter admin PIN");

        LinearLayout layout = new LinearLayout(getContext());
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(50, 40, 50, 10);
        layout.addView(input);
        builder.setView(layout);

        builder.setPositiveButton("OK", (dialog, which) -> {
            String enteredPin = input.getText().toString();
            int tier = verifyPinTier(enteredPin);
            if (tier != ACCESS_NONE) {
                isAuthenticated = true;
                accessLevel = tier;
                resetFailedAttempts();
                setContentVisible(true);
                applyAccessLevel(tier);
                Toast.makeText(getContext(),
                    tier == ACCESS_SUPER ? "Super Admin access granted" : "Admin access granted",
                    Toast.LENGTH_SHORT).show();
            } else {
                incrementFailedAttempts();
                int remaining = MAX_FAILED_ATTEMPTS - getFailedAttempts();
                if (remaining > 0) {
                    Toast.makeText(getContext(),
                        "Invalid PIN. " + remaining + " attempts remaining.",
                        Toast.LENGTH_LONG).show();
                    showPinDialog(); // Show dialog again
                } else {
                    setLockoutTime();
                    Toast.makeText(getContext(),
                        "Too many failed attempts. Locked for 5 minutes.",
                        Toast.LENGTH_LONG).show();
                    exitAdmin();
                }
            }
        });

        builder.setNegativeButton("Cancel", (dialog, which) -> {
            dialog.cancel();
            exitAdmin();
        });

        builder.setCancelable(false);
        builder.show();
    }

    /**
     * Returns the access tier for an entered password, or {@link #ACCESS_NONE}.
     * PINs come from CasHUB ({@code admin_pin}, {@code super_admin_pin}) or, for the
     * Super tier until one is pushed, from the build (SEC-05) — there is no
     * on-terminal PIN change.
     */
    private int verifyPinTier(String enteredPin) {
        if (getContext() == null) return ACCESS_NONE;
        int tier = new castech.emvtxn.admin.AdminPinStore(getContext()).check(enteredPin);
        if (tier == castech.emvtxn.admin.AdminPins.TIER_SUPER) return ACCESS_SUPER;
        if (tier == castech.emvtxn.admin.AdminPins.TIER_NORMAL) return ACCESS_NORMAL;
        return ACCESS_NONE;
    }

    /** SEC-03/SEC-05: true when some PIN is in force — pushed by CasHUB, or the build's Super PIN. */
    private boolean adminPinConfigured() {
        if (getContext() == null) return false;
        castech.emvtxn.admin.AdminPinStore st = new castech.emvtxn.admin.AdminPinStore(getContext());
        return st.isAdminConfigured() || st.isSuperConfigured();
    }

    /** Any valid admin password (used by the kiosk-apply re-confirmation). */
    private boolean verifyPin(String enteredPin) {
        return verifyPinTier(enteredPin) != ACCESS_NONE;
    }

    /**
     * Enables/greys admin sections by access tier — restricted sections stay
     * VISIBLE but are disabled and dimmed, not hidden.
     * <ul>
     *   <li>Super Admin (built-in PIN, or CasHUB {@code super_admin_pin}) — everything active.</li>
     *   <li>Normal Admin (CasHUB {@code admin_pin}) — only Reversal Management,
     *       View Transaction History, WiFi Configuration, and Diagnostics are
     *       active; all other sections are greyed out. The destructive "Clear"
     *       buttons stay Super-only (greyed for Normal).</li>
     * </ul>
     * Sections are flat siblings in the scroll column, each led by a header
     * with an id; {@link #setSectionEnabled} enables/dims the run of views
     * between one header and the next.
     */
    private void applyAccessLevel(int tier) {
        if (rootView == null) return;
        boolean sup = (tier == ACCESS_SUPER);

        // Fee / limits / terminal info / host are CasHUB-managed read-only text since
        // 6.2.9 — readable by both tiers; the only control there (Request New Working
        // Key) is for both tiers.
        setSectionEnabled(R.id.hdrFeeConfig,    R.id.hdrWithdrawal,   true);
        setSectionEnabled(R.id.hdrWithdrawal,   R.id.hdrTerminalInfo, true);
        setSectionEnabled(R.id.hdrTerminalInfo, R.id.hdrHostSettings, true);
        setSectionEnabled(R.id.hdrHostSettings, R.id.hdrReversal,     true);
        // Normal-admin sections — always active once authenticated
        setSectionEnabled(R.id.hdrReversal,     R.id.hdrHistory,      true);
        setSectionEnabled(R.id.hdrHistory,      R.id.hdrDiagnostics,  true);  // WiFi section folded into Network Configuration (NET-03)
        setSectionEnabled(R.id.hdrDiagnostics,  R.id.hdrKiosk,        true);
        // Kiosk is the last section — 0 = "to end of column"
        setSectionEnabled(R.id.hdrKiosk,        0,                    sup);

        // Destructive "Clear" actions live inside the normal sections, so re-apply
        // them AFTER the section pass above: Super-only, greyed for Normal. (Per-record
        // reversal Resolve buttons are built in updateReversalStatus() with the tier.)
        setViewEnabledDimmed(rootView.findViewById(R.id.btnClearHistory), sup);
        updateReversalStatus();

        setViewEnabledDimmed(rootView.findViewById(R.id.btnRequestNewKey), true);
        renderManagedConfig();
        updateTerminalInfo();   // NET-03: now carries time zone + notification sounds, so refresh on each entry
        renderNetworkCard();
        renderReportingLine();
        updateHistoryStats();
    }

    /** RPT-02: one line from the pusher's last published status; Retry now for Super only. */
    private void renderReportingLine() {
        if (txvReporting == null || getContext() == null) return;
        castech.emvtxn.reporting.ReportingConfig cfg = new castech.emvtxn.reporting.ReportingConfig(getContext());
        String state = cfg.isConfigured() ? cfg.getStatusState() : castech.emvtxn.reporting.ReportingStatus.NOT_CONFIGURED;
        txvReporting.setText(castech.emvtxn.reporting.ReportingStatus.render(
                state, cfg.getPending(), cfg.getParked(), cfg.getLastSentAt(), cfg.getLastError(), System.currentTimeMillis()));
        if (btnReportingRetry != null) {
            btnReportingRetry.setVisibility(accessLevel == ACCESS_SUPER && cfg.isConfigured() ? View.VISIBLE : View.GONE);
            btnReportingRetry.setOnClickListener(v -> {
                if (GlobalPara.mainActivity != null) GlobalPara.mainActivity.onReportingParamsChanged();
                Toast.makeText(getContext(), "Reporting: retry requested", Toast.LENGTH_SHORT).show();
                txvReporting.postDelayed(this::renderReportingLine, 3000);
            });
        }
    }

    /**
     * Enables (or disables + dims) every direct child of the scroll column from
     * {@code startHeaderId} (inclusive) up to {@code endHeaderId} (exclusive);
     * {@code endHeaderId <= 0} means "to the end of the column". Views stay
     * visible either way.
     */
    private void setSectionEnabled(int startHeaderId, int endHeaderId, boolean enabled) {
        View start = rootView.findViewById(startHeaderId);
        if (start == null || !(start.getParent() instanceof ViewGroup)) return;
        ViewGroup col = (ViewGroup) start.getParent();
        int from = col.indexOfChild(start);
        if (from < 0) return;
        int to = col.getChildCount();
        if (endHeaderId > 0) {
            View end = rootView.findViewById(endHeaderId);
            if (end != null) {
                int ei = col.indexOfChild(end);
                if (ei >= 0) to = ei;
            }
        }
        for (int i = from; i < to; i++) {
            setViewEnabledDimmed(col.getChildAt(i), enabled);
        }
    }

    /**
     * Enables/disables a view and its entire subtree, dimming to 40% alpha when
     * disabled so a restricted control reads as "greyed out". Leaves visibility
     * untouched: a control the layout defaults to gone (the flat/percentage fee
     * sub-layouts, the Clear buttons) must stay hidden until its own logic shows
     * it — forcing VISIBLE here showed both fee layouts at once and surfaced the
     * Clear buttons with nothing to clear.
     */
    private void setViewEnabledDimmed(View v, boolean enabled) {
        if (v == null) return;
        v.setAlpha(enabled ? 1f : 0.4f);
        setViewTreeEnabled(v, enabled);
    }

    private void setViewTreeEnabled(View v, boolean enabled) {
        if (v == null) return;
        v.setEnabled(enabled);
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                setViewTreeEnabled(vg.getChildAt(i), enabled);
            }
        }
    }

    private boolean isLockedOut() {
        SharedPreferences prefs = getContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        long lockoutTime = prefs.getLong(KEY_LOCKOUT_TIME, 0);
        return System.currentTimeMillis() < lockoutTime;
    }

    private long getRemainingLockoutTime() {
        SharedPreferences prefs = getContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        long lockoutTime = prefs.getLong(KEY_LOCKOUT_TIME, 0);
        return Math.max(0, lockoutTime - System.currentTimeMillis());
    }

    private int getFailedAttempts() {
        SharedPreferences prefs = getContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        return prefs.getInt(KEY_FAILED_ATTEMPTS, 0);
    }

    private void incrementFailedAttempts() {
        SharedPreferences prefs = getContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        int attempts = prefs.getInt(KEY_FAILED_ATTEMPTS, 0) + 1;
        prefs.edit().putInt(KEY_FAILED_ATTEMPTS, attempts).apply();
    }

    private void resetFailedAttempts() {
        getContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putInt(KEY_FAILED_ATTEMPTS, 0).apply();
    }

    private void setLockoutTime() {
        long lockoutUntil = System.currentTimeMillis() + LOCKOUT_DURATION_MS;
        // The lockout IS the penalty for the failed attempts, so the counter starts
        // over with it. It used to stay at MAX after the lockout expired (it was only
        // reset on success), so one mistype on the next visit gave remaining = -1 and
        // an immediate 5-minute relock — a permanent one-strike lockout. No attempt
        // is possible while locked (the PIN dialog is gated on isLockedOut()), so
        // resetting here cannot grant extra tries.
        getContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putLong(KEY_LOCKOUT_TIME, lockoutUntil).putInt(KEY_FAILED_ATTEMPTS, 0).apply();
    }

    private void setContentVisible(boolean visible) {
        View scrollView = rootView.findViewById(R.id.scrollView);
        if (scrollView != null) {
            scrollView.setVisibility(visible ? View.VISIBLE : View.INVISIBLE);
        }
    }

    // ==================== Settings Management ====================

    private void loadSettings() {
        SharedPreferences prefs = getContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);

        // Migration: one-time PIN-key reset. MUST follow the build flavor — this
        // previously forced DUKPT at C000/0000 unconditionally, which broke the MKSK
        // build on every fresh install (PIN encrypt at C000/0000 → 0x2905 key not
        // exist; MKSK's master key lives at C000/0010).
        if (!prefs.getBoolean("migrated_to_dukpt_v2", false)) {
            boolean dukptMode = "DUKPT".equals(BuildConfig.KEY_MODE);
            Log.d(TAG, "Migrating settings: KEY_MODE=" + BuildConfig.KEY_MODE
                    + " → dukpt_enabled=" + dukptMode);
            SharedPreferences.Editor editor = prefs.edit();
            editor.putBoolean("dukpt_enabled", dukptMode);
            if (dukptMode) {
                editor.putInt("dukpt_key_set", 0x0000C000);    // DUKPT IPEK at C000/0000
                editor.putInt("dukpt_key_index", 0x00000000);
            }
            editor.putString("pin_block_format", "FORMAT0");
            editor.putBoolean("migrated_to_dukpt_v2", true);
            editor.apply();
            // Re-read prefs after migration
            prefs = getContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        }

        // 6.2.9: fee, limit and host values are CasHUB-managed — shown read-only, never
        // written from this screen.
        renderManagedConfig();
        renderReportingLine();

        // PIN encryption settings — key location depends on protocol (the protocol itself
        // comes from CasHUB's protocol_type; default HYOSUNG)
        GlobalPara.atmPinBlockFormat = prefs.getString("pin_block_format", "FORMAT0");

        // Build flavor determines DUKPT vs MKSK; key location depends on protocol
        GlobalPara.atmDukptEnabled = "DUKPT".equals(BuildConfig.KEY_MODE);
        if ("TRITON".equals(GlobalPara.atmProtocolType)) {
            GlobalPara.atmDukptKeySet = 0x0000CFFF;
            GlobalPara.atmDukptKeyIndex = 0x00000000;
        } else {
            GlobalPara.atmDukptKeySet = prefs.getInt("dukpt_key_set", 0x0000C000);
            GlobalPara.atmDukptKeyIndex = prefs.getInt("dukpt_key_index", 0x00000000);
        }
        GlobalPara.onlinePinKeySet = GlobalPara.atmDukptKeySet;
        GlobalPara.onlinePinKeyIndex = GlobalPara.atmDukptKeyIndex;
        Log.d(TAG, "Loaded PIN settings (" + GlobalPara.atmProtocolType + "/" +
                   BuildConfig.KEY_MODE + "): key=" +
                   String.format("0x%04X/0x%04X", GlobalPara.atmDukptKeySet, GlobalPara.atmDukptKeyIndex));
    }

    /**
     * Renders the CasHUB-managed values read-only (6.2.9): processor as a CODE (never its
     * name), the port but never the host address, the terminal ID in full (field techs
     * quote it to the processor).
     */
    /** SEC-05: which Super Admin PIN is in force, for the Admin card. */
    private static String superPinLabel(castech.emvtxn.admin.AdminPinStore pinStore) {
        if (pinStore == null) return "unknown";
        switch (pinStore.superSource()) {
            case CASHUB:   return "from CasHUB";
            case BUILT_IN: return "built-in default";
            default:       return "NONE";
        }
    }

    private void renderManagedConfig() {
        if (txvFeeConfig != null) {
            String fee = GlobalPara.atmUseFlatFee
                    ? "Flat fee: $" + Money.dollars(Money.toCents(GlobalPara.atmFlatFeeAmount))
                    : "Percentage fee: " + String.format(java.util.Locale.US, "%.2f", GlobalPara.atmPercentageFee) + " %";
            castech.emvtxn.admin.AdminPinStore pinStore = getContext() != null ? new castech.emvtxn.admin.AdminPinStore(getContext()) : null;
            txvFeeConfig.setText(fee + "\nTips: " + (GlobalPara.atmTipsEnabled ? "on (" + GlobalPara.atmTipPresets.describe()
                    + (GlobalPara.atmTipRounding == TipRounding.NONE ? "" : "; " + GlobalPara.atmTipRounding.describe()) + ")" : "off")
                    + "  ·  Swipe: " + (GlobalPara.atmSwipeEnabled ? "on" : "off")
                    + "  ·  Receipt: " + (GlobalPara.atmReceiptPrinting ? "on" : "off")
                    + "\n" + castech.emvtxn.atm.host.AtmHostService.autoBatchStatusLine(getContext())   // BATCH-01
                    + "\nMerchant Admin PIN: " + (pinStore != null && pinStore.isAdminConfigured() ? "from CasHUB" : "NOT pushed")
                    + "  ·  Super PIN: " + superPinLabel(pinStore));
        }
        if (txvLimits != null) {
            txvLimits.setText("Minimum: $" + Money.dollars(Money.toCents(GlobalPara.atmMinAmount))
                    + "  ·  Maximum: $" + Money.dollars(Money.toCents(GlobalPara.atmMaxAmount)));
        }
        if (txvHostConfig != null) {
            boolean configured = GlobalPara.atmHostAddress != null && !GlobalPara.atmHostAddress.trim().isEmpty()
                    && GlobalPara.atmTerminalId != null && !GlobalPara.atmTerminalId.trim().isEmpty();
            if (!configured) {
                txvHostConfig.setText("Awaiting configuration from CasHUB\n(no host parameters have been pushed to this terminal)");
                txvHostConfig.setTextColor(0xFFD32F2F);
            } else {
                txvHostConfig.setText("Processor: " + ProcessorLabel.codeFor(GlobalPara.atmProcessorType)
                        + "  ·  Port " + GlobalPara.atmHostPort + (GlobalPara.atmUseTls ? "  ·  TLS" : "")
                        + "\nTerminal ID: " + GlobalPara.atmTerminalId);
                txvHostConfig.setTextColor(0xFF333333);
            }
        }
    }

    /** The Save button: persists everything on the page, POS-mode settings included. */
    private void saveSettings() {
        saveSettings(true);
    }

    /**
     * @param includePosSettings false for the IMPLICIT saves that Test Connection,
     *        Download Keys and Request New Working Key run before their host call.
     *        Those exist to persist the host settings they depend on; they must not
     *        also commit the POS-mode checkbox. That is how a POS-site terminal lost
     *        POS mode on 2026-09-18: a stray tap had unchecked "Enable POS Mode" and a
     *        later Request New Working Key silently persisted it.
     */
    private void saveSettings(boolean includePosSettings) {
        try {
            // 6.2.9: host, fee and limit values are CasHUB-managed and never written from
            // this screen. The only editable section left is POS mode.
            if (!includePosSettings) {
                Log.d(TAG, "saveSettings(false): nothing to persist — host/fee/limits are CasHUB-managed");
                return;
            }
            savePosSettings();
            // Same re-init the explicit Save always did, so a POS-mode change takes effect
            // without a reboot (idempotent when nothing changed).
            if (mainActivity != null) {
                new Thread(() -> {
                    try {
                        mainActivity.initializeAtmHostService();
                    } catch (Exception ex) {
                        Log.e(TAG, "Re-init failed after settings save: " + ex.getMessage());
                    }
                }, "SaveSettings-Reinit").start();
            }
            Toast.makeText(getContext(), "POS settings saved", Toast.LENGTH_SHORT).show();
            Log.d(TAG, "Settings saved (POS section; host/fee/limits are CasHUB-managed)");
        } catch (Exception e) {
            Log.e(TAG, "Error saving settings: " + e.getMessage());
            Toast.makeText(getContext(), "Error saving settings", Toast.LENGTH_SHORT).show();
        }
    }

    /**
     * Network card (6.2.10): what the terminal is actually using right now. System APIs
     * that need no runtime permission, plus the APN the Castle settings service reports.
     * The APN lookup is a binder call, so the card is assembled on a worker thread.
     */
    private void renderNetworkCard() {
        if (txvNetwork == null || getContext() == null) return;
        final Context ctx = getContext().getApplicationContext();
        new Thread(() -> {
            StringBuilder sb = new StringBuilder();
            try {
                // Transport in use, then its own line, then the live IP details (NET-04, 6.2.28)
                String transport = null;
                boolean validated = false;
                String cellType = null;
                java.util.List<String> lines = new java.util.ArrayList<>();
                android.net.ConnectivityManager cm = (android.net.ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
                if (cm != null) {
                    android.net.Network n = cm.getActiveNetwork();
                    android.net.NetworkCapabilities caps = n == null ? null : cm.getNetworkCapabilities(n);
                    android.net.LinkProperties lp = n == null ? null : cm.getLinkProperties(n);
                    Boolean dhcp = null;
                    String mac = null;
                    if (caps != null) {
                        validated = caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED);
                        boolean hasDhcpServer = lp != null && android.os.Build.VERSION.SDK_INT >= 30 && lp.getDhcpServerAddress() != null;
                        if (caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI)) {
                            transport = "WiFi";
                            java.util.Map<String, String> wc = castlesWifiConfig();
                            android.net.wifi.WifiManager wm = (android.net.wifi.WifiManager) ctx.getSystemService(Context.WIFI_SERVICE);
                            android.net.wifi.WifiInfo wi = wm == null ? null : wm.getConnectionInfo();
                            if (wi != null) {
                                // ADM-11 signal/band, NET-03 network name, NET-04 link speed + security
                                String ssid = wc.containsKey("ssid") ? wc.get("ssid") : wi.getSSID();
                                lines.add(castech.emvtxn.net.WifiDetails.line(ssid, wi.getRssi(), wi.getFrequency(),
                                        wi.getLinkSpeed(), wc.get("networktype")));
                            }
                            String d = wc.get("dhcp");
                            dhcp = hasDhcpServer ? Boolean.TRUE
                                    : d == null ? null : Boolean.valueOf("true".equalsIgnoreCase(d) || "enable".equalsIgnoreCase(d) || "1".equals(d));
                            mac = wc.get("mac");
                        } else if (caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET)) {
                            transport = "Ethernet";
                            lines.add(castech.emvtxn.net.EthernetDetails.line(lp == null ? null : lp.getInterfaceName()));
                            dhcp = hasDhcpServer;   // the cradle LAN is DHCP or a static IpConfiguration
                            try {   // the Ethernet NetworkInfo carries the interface MAC as its extra info
                                android.net.NetworkInfo ni = cm.getNetworkInfo(n);
                                if (ni != null) mac = ni.getExtraInfo();
                            } catch (Throwable ignore) {}
                        } else if (caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR)) {
                            transport = "Cellular";   // SIM/carrier lines follow below; DHCP/static not meaningful
                        }
                    }
                    if (transport != null && lp != null) {
                        String ip = null, gw = null; int prefix = 0;
                        for (android.net.LinkAddress la : lp.getLinkAddresses()) {
                            if (la.getAddress() instanceof java.net.Inet4Address) { ip = la.getAddress().getHostAddress(); prefix = la.getPrefixLength(); break; }
                        }
                        for (android.net.RouteInfo r : lp.getRoutes()) {
                            if (r.isDefaultRoute() && r.getGateway() instanceof java.net.Inet4Address
                                    && !r.getGateway().isAnyLocalAddress()) { gw = r.getGateway().getHostAddress(); break; }
                        }
                        lines.add(castech.emvtxn.net.NetworkDetails.ipLine(ip, prefix, gw, dhcp));
                        java.util.List<String> dns4 = new java.util.ArrayList<>(), dns6 = new java.util.ArrayList<>();
                        for (java.net.InetAddress a : lp.getDnsServers()) {
                            (a instanceof java.net.Inet4Address ? dns4 : dns6).add(a.getHostAddress());
                        }
                        String dnsLine = castech.emvtxn.net.NetworkDetails.dnsLine(dns4.isEmpty() ? dns6 : dns4);
                        if (dnsLine != null) lines.add(dnsLine);
                        String macLine = castech.emvtxn.net.NetworkDetails.macLine(mac);
                        if (macLine != null) lines.add(macLine);
                        android.net.ProxyInfo px = lp.getHttpProxy();
                        String pxLine = px == null ? null : castech.emvtxn.net.NetworkDetails.proxyLine(px.getHost(), px.getPort());
                        if (pxLine != null) lines.add(pxLine);
                    }
                    // NET-04: LTE / NR for the SIM line, from the cellular network even when it is standby
                    try {
                        for (android.net.Network cn : cm.getAllNetworks()) {
                            android.net.NetworkCapabilities cc = cm.getNetworkCapabilities(cn);
                            if (cc != null && cc.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR)) {
                                android.net.NetworkInfo ci = cm.getNetworkInfo(cn);
                                if (ci != null && ci.getSubtypeName() != null && !ci.getSubtypeName().isEmpty()) { cellType = ci.getSubtypeName(); break; }
                            }
                        }
                    } catch (Throwable ignore) {}
                }
                sb.append(castech.emvtxn.net.NetworkDetails.inUse(transport, validated)).append("\n");
                for (String l : lines) sb.append(l).append("\n");
                // Time zone and notification sounds moved to Terminal Information (NET-03, 6.2.28)

                // Cellular
                android.telephony.TelephonyManager tm = (android.telephony.TelephonyManager) ctx.getSystemService(Context.TELEPHONY_SERVICE);
                if (tm == null) {
                    sb.append("Cellular: not available\n");
                } else {
                    // ADM-10 (6.2.20): the IMEI through Castles' telephony service, with or without a SIM;
                    // shown as the 15-digit form on the device label (the modem reports 14). Worker thread.
                    String imei = castech.emvtxn.TerminalImei.read(ctx);
                    sb.append("IMEI: ").append(imei != null ? castech.emvtxn.Imei.display(imei) : "not available").append("\n");
                    boolean sim = tm.getSimState() == android.telephony.TelephonyManager.SIM_STATE_READY;
                    if (!sim) {
                        sb.append("SIM: none / not ready\n");
                    } else {
                        String simCarrier = String.valueOf(tm.getSimOperatorName());
                        String netCarrier = String.valueOf(tm.getNetworkOperatorName());
                        String data;
                        switch (tm.getDataState()) {
                            case android.telephony.TelephonyManager.DATA_CONNECTED:  data = "connected"; break;
                            case android.telephony.TelephonyManager.DATA_CONNECTING: data = "connecting"; break;
                            case android.telephony.TelephonyManager.DATA_SUSPENDED:  data = "suspended"; break;
                            default: data = "not connected"; break;
                        }
                        int bars = -1;
                        try {
                            if (android.os.Build.VERSION.SDK_INT >= 28 && tm.getSignalStrength() != null) bars = tm.getSignalStrength().getLevel();
                        } catch (Throwable ignore) {}
                        sb.append("SIM: ").append(simCarrier.isEmpty() ? "present" : simCarrier)
                          .append("  ·  Network: ").append(netCarrier.isEmpty() ? "not registered" : netCarrier)
                          .append(cellType != null ? " " + cellType : "")
                          .append("  ·  Data: ").append(data)
                          .append(bars >= 0 ? "  ·  Signal " + bars + "/4" : "").append("\n");
                        sb.append("APN in use: ").append(castech.emvtxn.net.ApnApplier.currentApnSummary()).append("\n");
                        castech.emvtxn.net.ApnApplier.Status st = castech.emvtxn.net.ApnApplier.readStatus(ctx);
                        if (st.attempted()) {
                            sb.append("CasHUB APN: ").append(st.desiredApn).append(" — ").append(st.result)
                              .append(" (").append(new java.text.SimpleDateFormat("MM/dd HH:mm", java.util.Locale.US).format(new java.util.Date(st.at))).append(")\n");
                        }
                    }
                }

                // Battery present? (the strip shows "No batt" when the OS reports none)
                android.content.Intent bat = ctx.registerReceiver(null, new android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED));
                if (bat != null && !bat.getBooleanExtra(android.os.BatteryManager.EXTRA_PRESENT, true)) {
                    sb.append("Battery: NOT PRESENT (check the pack is seated)\n");
                }
            } catch (Throwable t) {
                sb.append("Network state unavailable: ").append(t.getMessage()).append("\n");
            }
            final String text = sb.toString().trim();
            if (getActivity() != null) {
                getActivity().runOnUiThread(() -> { if (txvNetwork != null) txvNetwork.setText(text); });
            }
        }, "AdminNetworkCard").start();
    }

    /** Super only (greyed for Normal in applyAccessLevel). Clears journal rows of CLOSED batches; the open batch is never touched. */
    private void clearClosedBatches() {
        if (accessLevel != ACCESS_SUPER) {
            Toast.makeText(getContext(), "Super Admin only", Toast.LENGTH_SHORT).show();
            return;
        }
        new AlertDialog.Builder(getContext())
            .setTitle("Clear transaction history?")
            .setMessage("Deletes the journal rows of closed batches. The current (open) batch is kept so its Detail Report stays complete.")
            .setPositiveButton("Clear", (d, w) -> {
                final Context app = getContext().getApplicationContext();
                new Thread(() -> {
                    String msg;
                    try {
                        int n = castech.emvtxn.atm.TransactionLogManager.getInstance(app).clearClosedBatches();
                        // RPT-02: -1 = refused, a closed batch still holds rows not yet sent to MyView
                        msg = n < 0 ? "Not cleared: unsent reporting rows in closed batches" : n + " row(s) cleared";
                    } catch (Throwable t) {
                        msg = "Clear failed: " + t.getMessage();
                    }
                    final String m = msg;
                    if (getActivity() != null) getActivity().runOnUiThread(() -> {
                        Toast.makeText(getContext(), m, Toast.LENGTH_SHORT).show();
                        updateHistoryStats();
                    });
                }, "ClearHistory").start();
            })
            .setNegativeButton("Cancel", null)
            .show();
    }

    // ==================== Transaction History (HIST-01, 6.2.16) ====================

    /** Admin card line: row count across every batch still on the terminal, plus the open batch number. */
    private void updateHistoryStats() {
        if (txvTransactionStats == null || getContext() == null) return;
        final Context app = getContext().getApplicationContext();
        new Thread(() -> {
            String line;
            try {
                castech.emvtxn.atm.TransactionLogManager m = castech.emvtxn.atm.TransactionLogManager.getInstance(app);
                line = castech.emvtxn.atm.report.HistoryReport.statsLine(m.getTransactionCount(), m.currentBatchId());
            } catch (Throwable t) {
                Log.w(TAG, "history stats unavailable: " + t.getMessage());
                line = "Total Transactions: unavailable";
            }
            final String l = line;
            if (getActivity() != null) getActivity().runOnUiThread(() -> {
                if (txvTransactionStats != null) txvTransactionStats.setText(l);
            });
        }, "HistoryStats").start();
    }

    /**
     * Both tiers. Newest first, every batch still on the terminal (closed batches stay until a
     * Super clears them), capped at {@link castech.emvtxn.atm.report.HistoryReport#MAX_ROWS}.
     * Read-only: no printer, no host, so it needs no transaction-in-progress gate.
     */
    private void viewTransactionHistory() {
        if (getContext() == null) return;
        final Context app = getContext().getApplicationContext();
        new Thread(() -> {
            String text;
            try {
                castech.emvtxn.atm.TransactionLogManager m = castech.emvtxn.atm.TransactionLogManager.getInstance(app);
                text = castech.emvtxn.atm.report.HistoryReport.render(GlobalPara.atmTerminalId, System.currentTimeMillis(),
                        m.currentBatchId(), m.getTransactionCount(),
                        m.getRecentTransactions(castech.emvtxn.atm.report.HistoryReport.MAX_ROWS));
            } catch (Throwable t) {
                Log.w(TAG, "history unavailable: " + t.getMessage());
                text = "Transaction journal unavailable: " + t.getMessage();
            }
            final String out = text;
            if (getActivity() != null) getActivity().runOnUiThread(() -> {
                if (isAdded()) showMonospaceDialog("Transaction History", out);
            });
        }, "ViewHistory").start();
    }

    /**
     * Reprint Receipt (RCPT-02, 6.2.19): the same picker as the ellipsis menu, kept here too so the
     * history card is complete. A frontline employee does not need Admin for a duplicate.
     */
    private void reprintReceipt() {
        if (mainActivity != null) mainActivity.showReprintReceiptPicker();
    }

    /** The scrolling monospace dialog MainActivity uses for the on-screen Detail Report. */
    private void showMonospaceDialog(String title, String text) {
        TextView tv = new TextView(getContext());
        tv.setTypeface(android.graphics.Typeface.MONOSPACE);
        tv.setTextSize(12);
        tv.setPadding(24, 16, 24, 16);
        tv.setText(text);
        android.widget.ScrollView sv = new android.widget.ScrollView(getContext());
        sv.addView(tv);
        new AlertDialog.Builder(getContext()).setTitle(title).setView(sv).setPositiveButton("Close", null).show();
    }

    private void updateTerminalInfo() {
        String info = "Terminal: S1F4 PRO\n" +
                     "App Version: " + MainActivity.APP_VERSION + "\n" +
                     "Serial: " + getDeviceSerial();
        // NET-03 (6.2.28): moved here from the Network card. TZ-01: the live zone, so a field tech can
        // confirm the CasHUB time_zone without a cable; SND-01: whether the update chime is silenced.
        String tz = "Time zone: " + castech.emvtxn.TimeZoneApplier.currentZoneSummary();
        String tzLast = castech.emvtxn.TimeZoneApplier.lastResult();
        if (tzLast.startsWith("failed")) tz += " — CasHUB time_zone " + tzLast;
        info += "\n" + tz;
        if (getContext() != null) {
            String snd = "Notification sounds: " + castech.emvtxn.NotificationSoundsApplier.currentSummary(getContext());
            String sndLast = castech.emvtxn.NotificationSoundsApplier.lastResult();
            if (sndLast.startsWith("failed")) snd += " — " + sndLast;
            info += "\n" + snd;
        }
        if (txvTerminalInfo != null) {
            txvTerminalInfo.setText(info);
        }
    }

    private String getDeviceSerial() {
        if (GlobalPara.mainActivity != null) {
            String sn = GlobalPara.mainActivity.getHardwareSerialNumber();
            if (!sn.isEmpty()) return sn;
        }
        return "(unavailable)";
    }

    // ==================== Host Operations ====================

    private void updateStatus(String message) {
        if (getActivity() != null) {
            getActivity().runOnUiThread(() -> {
                txvHostStatus.setText("Status: " + message);
            });
        }
    }

    private void showError(String error) {
        if (getActivity() != null) {
            getActivity().runOnUiThread(() -> {
                txvHostStatus.setText("Status: Error - " + error);
                txvHostStatus.setTextColor(0xFFFF0000);
                Toast.makeText(getContext(), "Key download failed: " + error, Toast.LENGTH_LONG).show();
            });
        }
    }

    private void requestNewWorkingKey() {
        String terminalId = GlobalPara.atmTerminalId == null ? "" : GlobalPara.atmTerminalId.trim();
        if (terminalId.isEmpty() || GlobalPara.atmHostAddress == null || GlobalPara.atmHostAddress.trim().isEmpty()) {
            Toast.makeText(getContext(), "Terminal not configured — push host parameters from CasHUB first",
                    Toast.LENGTH_LONG).show();
            return;
        }
        txvHostStatus.setText("Status: Initializing...");
        txvHostStatus.setTextColor(0xFF666666);

        // Run on background thread to avoid ANR (KMS2 SDK calls can block)
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    if (mainActivity == null) {
                        showError("Main activity not available");
                        return;
                    }

                    // Always reinitialize to pick up current protocol/host settings
                    updateStatus("Initializing host service...");
                    mainActivity.initializeAtmHostService();
                    AtmHostService hostService = mainActivity.getAtmHostService();

                    if (hostService == null) {
                        showError("Host service not configured");
                        return;
                    }

                    // Refresh reversal status now that host is (re)initialized
                    if (getActivity() != null) {
                        getActivity().runOnUiThread(() -> updateReversalStatus());
                    }

                    updateStatus("Requesting new working key...");

                    // Set up listener
                    hostService.setEventListener(new AtmHostService.AtmEventListener() {
                        @Override
                        public void onProgress(String message) {
                            updateStatus(message);
                        }

                        @Override
                        public void onError(String error) {
                            showError(error);
                        }

                        @Override
                        public void onTransactionApproved(String responseCode, String referenceNumber, String authDate, String authTime,
                                long accountBalanceCents, long availableBalanceCents, String displayMessage) {}

                        @Override
                        public void onTransactionDeclined(String responseCode, String responseMessage, boolean retainCard) {}

                        @Override
                        public void onBalanceReceived(String responseCode, long accountBalanceCents, long availableBalanceCents) {}

                        @Override
                        public void onKeysLoaded(String keyCheckValue) {
                            if (getActivity() != null) {
                                getActivity().runOnUiThread(() -> {
                                    String kcvDisplay = keyCheckValue != null ? keyCheckValue : "N/A";
                                    txvHostStatus.setText("Status: New key loaded (KCV: " + kcvDisplay + ")");
                                    txvHostStatus.setTextColor(0xFF00AA00);
                                });
                            }
                        }

                        @Override
                        public void onReversalComplete(boolean success) {}

                        @Override
                        public void onHealthCheckResult(boolean success) {}

                        @Override
                        public void onHostTotalsReceived(castech.emvtxn.atm.host.HostTotalsResponse response) {}
                    });

                    // Clear current key and request new one
                    hostService.requestNewWorkingKey();

                } catch (Exception e) {
                    Log.e(TAG, "requestNewWorkingKey error: " + e.getMessage(), e);
                    showError("Error: " + e.getMessage());
                }
            }
        }).start();
    }

    // ==================== Diagnostics ====================

    private void testPrinter() {
        Toast.makeText(getContext(), "Testing printer...", Toast.LENGTH_SHORT).show();

        if (mainActivity != null) {
            try {
                MainActivity.CTOS_Printer printer = mainActivity.getPrinter();
                if (printer != null) {
                    // Build ONE page and print it in a single printf() call.
                    // (printf is self-contained: initPage + drawText + printPage.
                    // Calling it per-line printed a separate page each time, and
                    // goprintf() printed the legacy hard-coded SAMPLE RECEIPT.)
                    // This exercises the real receipt print path so the test shows
                    // exactly the font/bold/width a live receipt will have.
                    String test =
                        "================================\n" +
                        "         PRINTER TEST           \n" +
                        "================================\n" +
                        "\n" +
                        "ATM Version: " + MainActivity.APP_VERSION + "\n" +
                        "Date: " + new java.text.SimpleDateFormat("MM/dd/yyyy HH:mm:ss")
                                .format(new java.util.Date()) + "\n" +
                        "Terminal ID: " + GlobalPara.atmTerminalId + "\n" +
                        "--------------------------------\n" +
                        "Withdrawal Amount: $100.00\n" +
                        "Service Fee:       $3.00\n" +
                        "Total Charged:     $103.00\n" +
                        "TransID: TXN1786284020883\n" +
                        "================================\n" +
                        "\n\n\n";
                    printer.printf(test);
                    Toast.makeText(getContext(), "Printer test successful", Toast.LENGTH_SHORT).show();
                } else {
                    Toast.makeText(getContext(), "Printer not available", Toast.LENGTH_SHORT).show();
                }
            } catch (Exception e) {
                Log.e(TAG, "Printer test error: " + e.getMessage());
                Toast.makeText(getContext(), "Printer error: " + e.getMessage(), Toast.LENGTH_SHORT).show();
            }
        }
    }

    private void testCardReader() {
        // Repurposed as "EMV Diagnostics" button - scans keys and tests EMV cryptogram config
        Toast.makeText(getContext(), "Running EMV Diagnostics...", Toast.LENGTH_SHORT).show();

        if (mainActivity == null) {
            Toast.makeText(getContext(), "Error: Activity not available", Toast.LENGTH_SHORT).show();
            return;
        }

        StringBuilder fullReport = new StringBuilder();

        // 1. Run EMV Cryptogram Test (diagnoses missing 9F26, 9F27, etc.)
        try {
            fullReport.append("=== EMV CRYPTOGRAM DIAGNOSTICS ===\n\n");
            EmvCryptogramTest cryptogramTest = new EmvCryptogramTest(getContext());
            String cryptogramReport = cryptogramTest.runAllTests();
            fullReport.append(cryptogramReport);
            fullReport.append("\n");
        } catch (Exception e) {
            fullReport.append("EMV Cryptogram Test Error: " + e.getMessage() + "\n\n");
            Log.e(TAG, "EMV Cryptogram Test failed", e);
        }

        // 2. Scan for DUKPT keys (using CtKMS2Dukpt API)
        try {
            fullReport.append("\n=== DUKPT KEY SCAN ===\n\n");
            String dukptReport = mainActivity.scanDukptKeyLocations();
            fullReport.append(dukptReport);
            fullReport.append("\n");
        } catch (Exception e) {
            fullReport.append("DUKPT Scan Error: " + e.getMessage() + "\n\n");
        }

        // 3. Scan for regular keys (using CtKMS2Key API)
        try {
            fullReport.append("\n=== REGULAR KEY SCAN ===\n\n");
            AtmHostService hostService = mainActivity.getAtmHostService();
            CastleKeyManager keyManager = (hostService != null) ? hostService.getKeyManager() : null;

            if (keyManager == null) {
                // Create a temporary key manager just for scanning
                keyManager = new CastleKeyManager(getContext());
                keyManager.initialize();
            }

            String regularReport = keyManager.getKeyDiagnosticReport();
            fullReport.append(regularReport);
        } catch (Exception e) {
            fullReport.append("Regular Key Scan Error: " + e.getMessage() + "\n\n");
        }

        Log.d(TAG, fullReport.toString());

        // Show in an alert dialog (scrollable for long content)
        new AlertDialog.Builder(getContext())
            .setTitle("EMV Diagnostics Results")
            .setMessage(fullReport.toString())
            .setPositiveButton("OK", null)
            .show();
    }

    // ==================== Reversal Management ====================

    /**
     * Updates the reversal status display.
     */
    private void updateReversalStatus() {
        if (txvReversalStatus == null) return;

        AtmHostService hostService = (mainActivity != null) ? mainActivity.getAtmHostService() : null;
        if (hostService == null || !hostService.isInitialized()) {
            txvReversalStatus.setText("Pending Reversals: N/A (Host not configured)");
            if (btnProcessReversals != null) btnProcessReversals.setEnabled(false);
            if (layReversalRecords != null) layReversalRecords.removeAllViews();
            return;
        }

        castech.emvtxn.atm.host.ReversalPersistenceManager mgr = hostService.getReversalManager();
        List<castech.emvtxn.atm.host.ReversalPersistenceManager.PendingReversal> records =
                (mgr != null) ? mgr.getPendingReversals() : new ArrayList<>();
        AtmHostService.ReversalBacklog backlog = hostService.getReversalBacklog();
        castech.emvtxn.atm.host.ReversalGatePolicy.Decision gate = backlog.gate();

        String gateText;
        switch (gate.outcome) {
            case OUT_OF_SERVICE:   gateText = castech.emvtxn.atm.host.ReversalGatePolicy.ADMIN_OUT_OF_SERVICE; break;
            case WAIT_DRAIN_RUNNING: gateText = "Reversal running. Customers wait."; break;
            case WAIT_START_DRAIN:   gateText = "Reversal waiting. The next customer starts it."; break;
            default:                 gateText = backlog.failedCount > 0
                    ? castech.emvtxn.atm.host.ReversalGatePolicy.ADMIN_IN_SERVICE_UNDELIVERED
                    : "In service"; break;
        }
        txvReversalStatus.setText("Pending Reversals: " + records.size()
                + " (active " + backlog.activeCount + ", undelivered " + backlog.failedCount + ")\n" + gateText);
        if (btnProcessReversals != null) {
            btnProcessReversals.setEnabled(!records.isEmpty() && !backlog.drainRunning);
        }
        renderReversalRecords(hostService, records);
    }

    /**
     * One card per pending record: when / seq / amount / status / attempts / last error,
     * with Retry (any admin) and Resolve (Super only, reason required, kept in history).
     */
    private void renderReversalRecords(final AtmHostService hostService,
                                       List<castech.emvtxn.atm.host.ReversalPersistenceManager.PendingReversal> records) {
        if (layReversalRecords == null || getContext() == null) return;
        layReversalRecords.removeAllViews();
        final boolean isSuper = accessLevel == ACCESS_SUPER;
        final java.text.SimpleDateFormat fmt = new java.text.SimpleDateFormat("MM/dd HH:mm", java.util.Locale.US);
        for (final castech.emvtxn.atm.host.ReversalPersistenceManager.PendingReversal rec : records) {
            LinearLayout card = new LinearLayout(getContext());
            card.setOrientation(LinearLayout.VERTICAL);
            card.setPadding(12, 8, 12, 8);
            card.setBackgroundColor(0xFFF5F5F5);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = 8;
            card.setLayoutParams(lp);

            boolean stale = castech.emvtxn.atm.host.ReversalPersistenceManager.PendingReversal.STATUS_STALE
                    .equals(rec.getStatus());
            // REV-06: FAILED and STALE are both undelivered (red); STALE can never be retried.
            boolean failed = castech.emvtxn.atm.host.ReversalGatePolicy.isUndelivered(rec.getStatus());
            String last = rec.getLastAttemptTime() > 0 ? fmt.format(new java.util.Date(rec.getLastAttemptTime())) : "never";
            String err = (rec.getLastError() == null || rec.getLastError().isEmpty()) ? "none" : rec.getLastError();

            TextView head = new TextView(getContext());
            head.setTextSize(13);
            head.setTextColor(failed ? 0xFFD32F2F : 0xFF333333);
            head.setText(fmt.format(new java.util.Date(rec.getCreatedTime()))
                    + "  seq " + rec.getSequenceNumber()
                    + "  " + rec.getFormattedAmount()
                    + "  " + (stale ? castech.emvtxn.atm.host.ReversalPersistenceManager.PendingReversal.STALE_DETAIL
                                    : rec.getStatus().toUpperCase(java.util.Locale.US)));
            card.addView(head);

            TextView detail = new TextView(getContext());
            detail.setTextSize(11);
            detail.setTextColor(0xFF666666);
            detail.setText("Attempts: " + rec.getAttemptCount() + "   Last: " + last
                    + (rec.getRetrievalReference() != null && !rec.getRetrievalReference().isEmpty()
                        ? "   RRN: " + rec.getRetrievalReference() : "")
                    + "\nLast error: " + err);
            card.addView(detail);

            LinearLayout row = new LinearLayout(getContext());
            row.setOrientation(LinearLayout.HORIZONTAL);
            Button btnRetry = new Button(getContext());
            btnRetry.setText("Retry now");
            btnRetry.setTextSize(12);
            btnRetry.setOnClickListener(v -> retryReversal(hostService, rec));
            btnRetry.setEnabled(!stale);           // REV-04: a stale reversal is never sent again
            btnRetry.setAlpha(stale ? 0.4f : 1f);
            row.addView(btnRetry, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            Button btnResolve = new Button(getContext());
            btnResolve.setText("Resolve…");
            btnResolve.setTextSize(12);
            btnResolve.setEnabled(isSuper);
            btnResolve.setAlpha(isSuper ? 1f : 0.4f);
            btnResolve.setOnClickListener(v -> resolveReversal(hostService, rec));
            row.addView(btnResolve, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            card.addView(row);

            layReversalRecords.addView(card);
        }
    }

    private void retryReversal(AtmHostService hostService,
                               castech.emvtxn.atm.host.ReversalPersistenceManager.PendingReversal rec) {
        if (hostService.isTransactionInProgress()) {
            Toast.makeText(getContext(), "Transaction in progress — try again shortly", Toast.LENGTH_SHORT).show();
            return;
        }
        txvReversalStatus.setText("Retrying reversal seq " + rec.getSequenceNumber() + "…");
        if (btnProcessReversals != null) btnProcessReversals.setEnabled(false);
        hostService.retryReversal(rec.getTransactionId(), reversalUiCallback());
    }

    /**
     * Super-only. Removes the record from the pending list with a REQUIRED reason; it
     * stays in history (reason + who). Lifts the safety stop if the failed count drops
     * under it. This is the field escape hatch for a record the host will never accept.
     */
    private void resolveReversal(final AtmHostService hostService,
                                 final castech.emvtxn.atm.host.ReversalPersistenceManager.PendingReversal rec) {
        if (accessLevel != ACCESS_SUPER) {
            Log.w(TAG, "resolveReversal refused — Super Admin only (tier=" + accessLevel + ")");
            Toast.makeText(getContext(), "Super Admin only", Toast.LENGTH_SHORT).show();
            return;
        }
        final EditText input = new EditText(getContext());
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        input.setHint("Reason (required) — e.g. processor confirmed original declined");
        new AlertDialog.Builder(getContext())
            .setTitle("Resolve reversal seq " + rec.getSequenceNumber() + " (" + rec.getFormattedAmount() + ")")
            .setMessage("Removes this record from the pending list WITHOUT sending it. "
                    + "It stays in history with your reason.\n\n"
                    + "Only resolve after confirming with the processor that the original "
                    + "was declined or has already been reversed. Last error:\n"
                    + (rec.getLastError() == null ? "—" : rec.getLastError()))
            .setView(input)
            .setPositiveButton("Resolve", (dialog, which) -> {
                String reason = input.getText() == null ? "" : input.getText().toString().trim();
                if (reason.length() < 4) {
                    Toast.makeText(getContext(), "A reason is required", Toast.LENGTH_SHORT).show();
                    return;
                }
                boolean ok = hostService.resolveReversal(rec.getTransactionId(), reason, "super-admin");
                Toast.makeText(getContext(), ok ? castech.emvtxn.atm.host.ReversalGatePolicy.ADMIN_RESOLVED : "Record not found",
                        Toast.LENGTH_SHORT).show();
                updateReversalStatus();
            })
            .setNegativeButton("Cancel", null)
            .show();
    }

    /**
     * Processes all pending reversals (FAILED ones included) on the drain executor.
     */
    private void processPendingReversals() {
        AtmHostService hostService = (mainActivity != null) ? mainActivity.getAtmHostService() : null;
        if (hostService == null || !hostService.isInitialized()) {
            Toast.makeText(getContext(), "Host service not initialized", Toast.LENGTH_SHORT).show();
            return;
        }

        int pendingCount = hostService.getPendingReversalCount();
        if (pendingCount == 0) {
            Toast.makeText(getContext(), "No pending reversals", Toast.LENGTH_SHORT).show();
            return;
        }

        // Disable button during processing
        if (btnProcessReversals != null) btnProcessReversals.setEnabled(false);
        txvReversalStatus.setText("Processing " + pendingCount + " reversal(s)...");
        hostService.processPendingReversals(reversalUiCallback());
    }

    /** Shared UI callback for Process / Retry: shows WHY a record failed, not just a count. */
    private AtmHostService.ReversalProcessingCallback reversalUiCallback() {
        final List<String> failures = new ArrayList<>();
        return new AtmHostService.ReversalProcessingCallback() {
            @Override
            public void onProcessingReversal(castech.emvtxn.atm.host.ReversalPersistenceManager.PendingReversal reversal) {
                if (getActivity() != null) {
                    getActivity().runOnUiThread(() ->
                            txvReversalStatus.setText("Processing: " + reversal.getFormattedAmount()
                                    + " (seq " + reversal.getSequenceNumber() + ")"));
                }
            }

            @Override
            public void onReversalSuccess(castech.emvtxn.atm.host.ReversalPersistenceManager.PendingReversal reversal) {
                Log.d(TAG, "Reversal success: " + reversal.getTransactionId());
            }

            @Override
            public void onReversalFailed(castech.emvtxn.atm.host.ReversalPersistenceManager.PendingReversal reversal, String error) {
                Log.w(TAG, "Reversal failed: " + reversal.getTransactionId() + " - " + error);
                failures.add("seq " + reversal.getSequenceNumber() + ": " + error);
            }

            @Override
            public void onProcessingComplete(final int successCount, final int failCount) {
                if (getActivity() != null) {
                    getActivity().runOnUiThread(() -> {
                        updateReversalStatus();
                        String message = successCount + " succeeded, " + failCount + " failed";
                        if (!failures.isEmpty()) message += "\n" + String.join("\n", failures);
                        Toast.makeText(getContext(), "Reversal processing: " + message, Toast.LENGTH_LONG).show();
                    });
                }
            }
        };
    }

    private void applyKioskSettings() {
        boolean kioskEnabled = switchKioskMode != null && switchKioskMode.isChecked();
        boolean autoStart = switchAutoStart != null && switchAutoStart.isChecked();
        boolean screenOn = switchScreenAlwaysOn != null && switchScreenAlwaysOn.isChecked();
        boolean autoReboot = switchAutoReboot != null && switchAutoReboot.isChecked();

        // Confirm with password before applying
        AlertDialog.Builder builder = new AlertDialog.Builder(getContext());
        builder.setTitle("Confirm Kiosk Settings");

        String message = kioskEnabled ?
            "This will:\n" +
            (autoStart ? "- Set ATM as default app (auto-start on boot)\n" : "") +
            "- " + (kioskEnabled ? "Disable" : "Enable") + " navigation buttons\n" +
            (screenOn ? "- Keep screen always on\n" : "") +
            (autoReboot ? "- Enable daily reboot at 3:00 AM\n" : "") +
            "\nEnter admin PIN to confirm:" :
            "This will DISABLE kiosk mode:\n" +
            "- Re-enable navigation buttons\n" +
            "- Remove auto-start\n" +
            "- Restore screen timeout\n" +
            "\nEnter admin PIN to confirm:";

        builder.setMessage(message);

        final EditText pinInput = new EditText(getContext());
        pinInput.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        pinInput.setHint("Admin PIN");
        builder.setView(pinInput);

        builder.setPositiveButton("Apply", (dialog, which) -> {
            String pin = pinInput.getText().toString();
            if (verifyPin(pin)) {
                // Update GlobalPara
                GlobalPara.atmKioskMode = kioskEnabled;
                GlobalPara.atmAutoStartOnBoot = autoStart;
                GlobalPara.atmDisableNavButtons = kioskEnabled;
                GlobalPara.atmScreenAlwaysOn = screenOn;
                GlobalPara.atmAutoReboot = autoReboot;

                // Apply via CtSettings on real hardware
                if (mainActivity != null && !mainActivity.isEmulator()) {
                    try {
                        CTOS.CtSettings ctSettings = new CTOS.CtSettings();

                        if (kioskEnabled) {
                            // Enable kiosk
                            if (autoStart) {
                                ctSettings.setDefaultApp(mainActivity.getPackageName());
                            }
                            ctSettings.setNavigation(false, false, false);
                            if (screenOn) {
                                ctSettings.setScreenTimeOut(0);
                            }
                            if (autoReboot) {
                                ctSettings.setAutoRebootTime(GlobalPara.atmAutoRebootHour, GlobalPara.atmAutoRebootMinute);
                            }
                        } else {
                            // Disable kiosk - restore defaults
                            ctSettings.setDefaultApp("");
                            ctSettings.setNavigation(true, true, true);
                            ctSettings.setScreenTimeOut(300 * 1000); // 5 min timeout
                        }

                        Log.d(TAG, "Kiosk settings applied: mode=" + kioskEnabled);
                        Toast.makeText(getContext(), "Kiosk settings applied", Toast.LENGTH_SHORT).show();
                    } catch (Exception e) {
                        Log.e(TAG, "Error applying kiosk settings: " + e.getMessage());
                        Toast.makeText(getContext(), "Error: " + e.getMessage(), Toast.LENGTH_LONG).show();
                    }
                } else {
                    Log.d(TAG, "Kiosk settings saved (emulator - not applied to hardware)");
                    Toast.makeText(getContext(), "Settings saved (emulator mode)", Toast.LENGTH_SHORT).show();
                }
            } else {
                Toast.makeText(getContext(), "Invalid PIN", Toast.LENGTH_SHORT).show();
                // Revert switches
                if (switchKioskMode != null) switchKioskMode.setChecked(GlobalPara.atmKioskMode);
                if (switchAutoStart != null) switchAutoStart.setChecked(GlobalPara.atmAutoStartOnBoot);
                if (switchScreenAlwaysOn != null) switchScreenAlwaysOn.setChecked(GlobalPara.atmScreenAlwaysOn);
                if (switchAutoReboot != null) switchAutoReboot.setChecked(GlobalPara.atmAutoReboot);
            }
        });

        builder.setNegativeButton("Cancel", (dialog, which) -> {
            // Revert switches
            if (switchKioskMode != null) switchKioskMode.setChecked(GlobalPara.atmKioskMode);
            if (switchAutoStart != null) switchAutoStart.setChecked(GlobalPara.atmAutoStartOnBoot);
            if (switchScreenAlwaysOn != null) switchScreenAlwaysOn.setChecked(GlobalPara.atmScreenAlwaysOn);
            if (switchAutoReboot != null) switchAutoReboot.setChecked(GlobalPara.atmAutoReboot);
        });

        builder.show();
    }

    private void exitAdmin() {
        isAuthenticated = false;
        accessLevel = ACCESS_NONE;
        if (mainActivity != null) {
            mainActivity.navigateToPage(GlobalDef.d_PAGE_MAIN_MENU);
        }
    }

    // ---- POS Mode settings ----------------------------------------------------

    /** Populates the POS Mode controls from {@link castech.emvtxn.pos.PosConfig}. */
    private void loadPosSettings() {
        if (posConfig == null) return;
        if (cbEnablePosMode != null)  cbEnablePosMode.setChecked(posConfig.isEnabled());
        if (edtPosProxyUrl != null)   edtPosProxyUrl.setText(posConfig.getProxyBaseUrl());
        if (edtPosAccessKey != null)  edtPosAccessKey.setText(posConfig.getTerminalAccessKey());
        if (txvPosStatus != null) {
            String state = (mainActivity != null && mainActivity.getPosOrchestratorState() != null)
                    ? mainActivity.getPosOrchestratorState() : "not running";
            boolean jwtExpired = posConfig.isJwtExpired();
            int pending = (mainActivity != null && mainActivity.getAtmHostService() != null)
                    ? mainActivity.getAtmHostService().getPendingReversalCount() : 0;
            // POS-18 (6.2.24): the drops this terminal saw, so a cycling link shows without proxy logs
            String drops = castech.emvtxn.pos.PosLinkStats.get().snapshot(System.currentTimeMillis())
                    .summary(java.util.TimeZone.getDefault());
            txvPosStatus.setText("POS state: " + state
                    + " | JWT: " + (jwtExpired ? "expired/missing" : "cached")
                    + " | pending reversals: " + pending
                    + "\n" + drops);
        }
    }

    /**
     * Persists the POS Mode controls to {@link castech.emvtxn.pos.PosConfig}.
     * Changes take effect on next app restart (orchestrator boots from
     * MainActivity.startPosModeIfEnabled at startup).
     */
    private void savePosSettings() {
        if (posConfig == null) return;
        // A greyed control is read-only for this tier (the POS section is Super-only);
        // its state is never persisted, whatever it happens to hold.
        if (edtPosProxyUrl != null && edtPosProxyUrl.isEnabled()) {
            posConfig.setProxyBaseUrl(edtPosProxyUrl.getText().toString().trim());
        }
        if (edtPosAccessKey != null && edtPosAccessKey.isEnabled()) {
            posConfig.setTerminalAccessKey(edtPosAccessKey.getText().toString().trim());
        }
        if (cbEnablePosMode != null && cbEnablePosMode.isEnabled()) {
            boolean wasEnabled = posConfig.isEnabled();
            boolean nowEnabled = cbEnablePosMode.isChecked();
            posConfig.setEnabled(nowEnabled);
            if (wasEnabled != nowEnabled) {
                // Loud and attributable: this flips the terminal between POS-driven
                // and walk-up operation.
                Log.w(TAG, "POS Mode toggled " + (nowEnabled ? "ON" : "OFF")
                        + " by admin tier=" + (accessLevel == ACCESS_SUPER ? "SUPER" : "NORMAL")
                        + " via Save Settings — restart required");
            }
        }
    }
}
