package castech.emvtxn;

import android.content.IntentFilter;
import android.widget.EditText;

import androidx.appcompat.app.AlertDialog;

public class GlobalPara
{
	public static MainActivity mainActivity;
	public static boolean appListOK = false;

	public static short appSelectedIndex = 0;
	public static byte appSelectedConfirmOK = 0;
	public static byte layoutViewCreate = 0;
	public static byte useSeparateSelectAPI = 1;

	public static boolean pinBypassActionOK = false;
	public static byte pinBypassActionIndex = 0;

	public static String asciiPAN;
    public static String cardType;
	public static String DateTime;
	public static String JsonFile = "bin.json";
	public static String expdateFormat = "";
	public static String settingRtn = "";

	public static int[] token;
	public static int token_i;
	public static boolean isTokenOK = false;

	public static byte useVirtualPinEx = 1;

	protected static boolean isContactInterfaceAvaliable = false;
	protected static boolean isContactlessInterfaceAvaliable = false;
	protected static boolean isMSRInterfaceAvaliable = false;
	protected static boolean isEMVEDLAvaliable = true;

	public static boolean isQuickChipTransaction = false;

	public static boolean isInitThreadFinish = false;

	//For UI resource
	public static ClsAudioInidcator audio;
	public static AlertDialog alertDialog;

	public static EditText edtamount;
	public static String strAmount = "0.00";

	public static short transactionResult;
	public static boolean isNeedSignature;

	public static int remainingCounter;
	// Online PIN key location - Use C000/0000 where our DUKPT key is injected
	// Castle support confirmed: modify to match your injected key location
	// Same key used for both card data encryption and online PIN (like their sample)
	// PIN key location — set by AtmHostService based on protocol:
	// Triton: CFFF/0000 (TMK/Master Key)
	// Hyosung: C000/0000 (DUKPT)
	public static int onlinePinKeySet = 0x0000C000;
	public static int onlinePinKeyIndex = 0x00000000;

	public static String tag = "TAG";
	public static ClessLed clLED;
	public static boolean isEuropeUIType = true;
	//public static boolean isEuropeUIType = false;

	public static boolean MEInitOK = false;

	public static boolean isScrnBrdcstRecverReg = false;
	public static ClsScreenBroadcastReceiver scrnBrdcstRecver = null;
	public static IntentFilter scrnIntentFilter = null;

	// ATM Mode flag - when true, forces online-only and PIN required
	public static boolean atmMode = true;

	// ATM-specific parameters
	public static String atmSelectedAmount = "0.00";
	public static String atmFee = "0.00";
	public static String atmTotal = "0.00";
	/** AMT-03 (6.2.13): the current transaction's money, computed once. The three strings above and strAmount are mirrors of it. */
	public static volatile AmountBreakdown atmAmounts = AmountBreakdown.balanceInquiry();
	public static boolean atmTransactionComplete = false;
	public static String atmTransactionId = "";
	public static String atmLastFourDigits = "";

	// Account type selection - used in Processing Code Field 3
	// Values match ISO 8583 account type codes
	public static final int ATM_ACCOUNT_DEFAULT = 0;   // 00 - Default/Unspecified
	public static final int ATM_ACCOUNT_SAVINGS = 10;  // 10 - Savings
	public static final int ATM_ACCOUNT_CHECKING = 20; // 20 - Checking
	public static final int ATM_ACCOUNT_CREDIT = 30;   // 30 - Credit
	public static int atmAccountType = ATM_ACCOUNT_CHECKING; // Default to Checking

	/**
	 * Converts atmAccountType to Hyosung protocol account code.
	 * Maps: CHECKING(20) -> "CA", SAVINGS(10) -> "SA", CREDIT(30) -> "CR"
	 * @return Hyosung account type code (CA, SA, or CR)
	 */
	public static String getHyosungAccountType() {
		switch (atmAccountType) {
			case ATM_ACCOUNT_SAVINGS:
				return "SA";
			case ATM_ACCOUNT_CREDIT:
				return "CR";
			case ATM_ACCOUNT_CHECKING:
			default:
				return "CA";
		}
	}

	/**
	 * Gets a human-readable account type name for display.
	 * @return Account type name (Checking, Savings, or Credit)
	 */
	public static String getAccountTypeName() {
		switch (atmAccountType) {
			case ATM_ACCOUNT_SAVINGS:
				return "Savings";
			case ATM_ACCOUNT_CREDIT:
				return "Credit";
			case ATM_ACCOUNT_CHECKING:
			default:
				return "Checking";
		}
	}

	// Fee configuration
	public static boolean atmUseFlatFee = true;
	/** TIP-01 (6.2.14): CasHUB `tips_enabled`. Off → the tip screen is not in either flow, tip is always 0. */
	public static volatile boolean atmTipsEnabled = false;
	/** TIP-02 (6.2.20): the three suggested tips, from CasHUB {@code tip_presets}; 10%, 15%, 20% unless pushed. */
	public static volatile TipPresets atmTipPresets = TipPresets.DEFAULT;
	/** TIP-03 (6.2.22): CasHUB {@code tip_rounding}; none unless pushed (nickel / dollar round every tip so the tender has no pennies). */
	public static volatile TipRounding atmTipRounding = TipRounding.NONE;
	/** MSR-01 (6.2.14): CasHUB `swipe_enabled`, default ON. Off → every swipe is refused at the terminal. */
	public static volatile boolean atmSwipeEnabled = true;
	/** RCPT-04 (6.2.21): CasHUB `receipt_printing`, default ON. Off → no slip is printed after a transaction (the screen is the record; Reprint Receipt and the reports still print). */
	public static volatile boolean atmReceiptPrinting = true;
	/** BATCH-01 (6.2.27): CasHUB {@code auto_batch_time}; off unless pushed (HH:mm = close the batch by itself once a day at that local time). */
	public static volatile AutoBatchTime atmAutoBatchTime = AutoBatchTime.OFF;
	public static double atmFlatFeeAmount = 3.00;
	public static double atmPercentageFee = 0.0;

	// Withdrawal limits
	public static double atmMinAmount = 20.00;
	public static double atmMaxAmount = 500.00;

	// =========================================================================
	// ATM PIN Encryption Configuration
	// =========================================================================

	// PIN block format: "FORMAT0" (ISO 9564-1 Format 0)
	// Using DUKPT for PIN encryption - processor needs matching BDK
	public static String atmPinBlockFormat = "FORMAT0";  // Format 0 with DUKPT

	// DUKPT settings - ENABLED for PIN encryption
	// Key material is managed via Key Injection Tool / KeyBRIDGE HSM
	// See DUKPT_KEY_REFERENCE.md for key ceremony documentation
	// Default MUST follow the build flavor. Hard-coding `true` meant the MKSK build
	// ran the DUKPT PIN path before AtmHostService.initialize() had run (or at all,
	// if init failed), encrypting at C000/0000 where MKSK has no key → 0x2905.
	public static boolean atmDukptEnabled = "DUKPT".equals(BuildConfig.KEY_MODE);
	public static int atmDukptKeySet = 0x0000C000;    // DUKPT key set - C000 has PIN attribute, C001 only has DECRYPT
	public static int atmDukptKeyIndex = 0x00000000;  // DUKPT key index
	public static String atmDukptKsn = "";            // KSN captured after PIN encryption
	public static String atmEncryptedTrack2 = "";     // Encrypted Track2 from DF33

	// =========================================================================
	// Kiosk Mode Configuration
	// =========================================================================
	public static boolean atmKioskMode = true;         // Lock app as default, disable nav buttons
	public static boolean atmDisableNavButtons = true;  // Disable Home/Back/Search
	public static boolean atmAutoStartOnBoot = true;    // Set as default app (launches on boot)
	public static boolean atmScreenAlwaysOn = true;     // Prevent screen timeout
	public static boolean atmAutoReboot = false;        // Auto reboot daily
	public static int atmAutoRebootHour = 3;            // Reboot hour (24h format)
	public static int atmAutoRebootMinute = 0;          // Reboot minute

	// Printer / Paper Handling
	// =========================================================================
	// Policy when the receipt printer reports out-of-paper (CtPrint.STATUS_NOPAPPER_ERR):
	//   false (default) = allow the transaction to proceed receipt-less; the customer
	//                     is warned on screen and the host is told Paper=0.
	//   true            = block new transactions until paper is refilled (out-of-service
	//                     behaviour). Use where a printed receipt is mandatory.
	public static boolean atmBlockTxnWhenOutOfPaper = false;

	// Live paper state, refreshed from the printer. Read by the host status builder
	// (STD1 Field 12) and the receipt UI. True when the printer reports paper out.
	public static boolean atmPrinterOutOfPaper = false;

	// ATM Host Configuration
	// =========================================================================

	// Processor selection: "DNS", "SWITCH_COMMERCE", "EFX", "CARDTRONICS", etc.
	public static String atmProcessorType = "DNS";

	// Protocol selection: "HYOSUNG" or "TRITON"
	// ENQ handshake: true = send ENQ before request (Triton spec), false = skip ENQ (some MUX/processors)
	public static boolean atmTritonEnqEnabled = false;  // Default OFF — MUX may not support ENQ
	public static String atmProtocolType = "HYOSUNG";  // Default to Hyosung for MUX compatibility

	// Host connection settings
	public static String atmHostAddress = "";  // e.g., "atm.processor.com"
	public static int atmHostPort = 8002;      // Default DNS port
	public static String atmTerminalId = "";   // e.g., "TERM001"
	public static boolean atmUseTls = true;    // Use TLS/SSL for connection

	// Current transaction data (captured during card read)
	// W1 fix: volatile for thread safety — written by EMV thread, read by UI/host threads
	public static volatile String atmTrack2Data = "";
	public static volatile String atmEncryptedPinBlock = "";
	public static volatile String atmEmvData = "";
	public static volatile String atmSensitiveEmvData = "";  // Separate 5A/57 data (clear PAN for PIN translation)
	public static volatile int atmEntryMode = 0;  // 0=unknown, 1=contact, 2=contactless, 3=MSR
	public static volatile String atmClearPan = "";  // Clear PAN from server (for PIN block creation)

	// PIN collected after transaction flag (for No-CVM cryptogram approach)
	// When true, PIN was collected AFTER Generate AC (cryptogram already exists)
	// This is needed because SDK can't do internal PIN with DUKPT (error 0x00001003)
	public static volatile boolean atmPinCollectedPostTransaction = false;

	// Host response data
	public static volatile String atmAuthCode = "";
	public static volatile String atmReferenceNumber = "";
	public static volatile String atmAuthDate = "";
	public static volatile String atmAuthTime = "";
	public static volatile String atmResponseCode = "";
	public static volatile String atmResponseMessage = "";
	public static volatile long atmAccountBalance = 0;
	public static volatile long atmAvailableBalance = 0;

	// ---- Reversal status (set by drain progress notifications, read by receipt UI/printer) ----
	/** Latest [REVERSAL] progress message — "in progress…", "approved (...)", "pending — contact merchant", etc. */
	public static volatile String atmReversalStatus = "";
	/** True while a reversal drain is actively running. UI uses this to delay auto-print. */
	public static volatile boolean atmReversalInProgress = false;
	/** True if at least one reversal was successfully sent in the last drain. Receipt printer keys off this. */
	public static volatile boolean atmReversalSent = false;

	// EMV host response data for txnCompletion (tags 91, 71, 72)
	public static volatile byte[] atmIssuerAuthData = null;      // Tag 91 - Issuer Authentication Data
	public static volatile byte[] atmIssuerScript71 = null;      // Tag 71 - Issuer Script Template 1
	public static volatile byte[] atmIssuerScript72 = null;      // Tag 72 - Issuer Script Template 2

	// Transaction state
	public static volatile boolean atmHostCallInProgress = false;
	public static volatile boolean atmHostCallSuccess = false;
	public static volatile boolean atmNeedsReversal = false;
	/** Id of the reversal record belonging to the CURRENT transaction (pre-send record); "" when none.
	 *  Only progress messages tagged with this id may touch the receipt's reversal block. */
	public static volatile String atmCurrentReversalId = "";
	/** 6.2.11 journal: our STD1 sequence for the current transaction (set when the request is built). */
	public static volatile int atmSequenceNumber = 0;
	/** 6.2.11 journal: register-supplied clerk / invoice for a POS sale; "" for walk-up. */
	public static volatile String atmClerkId = "";
	public static volatile String atmInvoiceNo = "";
	/** TNDR-01 (6.2.20): true while a register (POS) sale is running; the clerk id alone is optional on the wire. */
	public static volatile boolean atmRegisterSale = false;
	/** Debug builds only: the approval screen is a staged preview (DebugReceiptPreview) — never auto-print. */
	public static volatile boolean atmPreview = false;

	// Balance inquiry mode
	public static volatile boolean atmBalanceInquiryMode = false;

	// Transaction in progress flag - prevents starting new transaction while one is active
	public static volatile boolean atmTransactionInProgress = false;

	// KEY-02: true while the pager shows a resting page (GlobalDef.isRestingPage). The idle key
	// watch renews only then: atmTransactionInProgress is set at card detection, so a customer
	// on the menu or amount screen looked idle and a renewal could start under them.
	public static volatile boolean terminalAtRestingPage = true;

	/**
	 * Reset all ATM transaction state.
	 * Call this before starting a new transaction or when returning to main menu.
	 */
	public static void resetATMTransactionState() {
		android.util.Log.d("GlobalPara", "resetATMTransactionState() called");

		// POS-17 (6.2.24): the "register may not have this result" notice belongs to one transaction
		castech.emvtxn.pos.PosRegisterDelivery.clear();

		// Reset amount selection
		clearAmounts();

		// Reset transaction mode
		atmBalanceInquiryMode = false;
		atmTransactionComplete = false;
		atmTransactionInProgress = false;
		// EMV result code from the prior transaction — must clear so the receipt
		// fragment's onResume doesn't treat stale data as "has transaction data"
		// and auto-print the previous receipt.
		transactionResult = 0;
		atmAccountType = ATM_ACCOUNT_CHECKING; // Default to Checking

		// Reset card data
		atmTrack2Data = "";
		atmEncryptedPinBlock = "";
		atmEmvData = "";
		atmSensitiveEmvData = "";
		atmEntryMode = 0;
		atmLastFourDigits = "";
		atmTransactionId = "";
		atmClearPan = "";
		atmDukptKsn = "";
		atmEncryptedTrack2 = "";
		atmPinCollectedPostTransaction = false;

		// Reset host response
		atmAuthCode = "";
		atmReferenceNumber = "";
		atmAuthDate = "";
		atmAuthTime = "";
		atmResponseCode = "";
		atmResponseMessage = "";
		atmAccountBalance = 0;
		atmAvailableBalance = 0;

		// Reset reversal status — prior reversal info should not leak into the next txn
		atmReversalStatus = "";
		atmReversalInProgress = false;
		atmReversalSent = false;
		atmCurrentReversalId = "";
		atmSequenceNumber = 0;
		atmClerkId = "";
		atmInvoiceNo = "";
		atmRegisterSale = false;
		atmPreview = false;
		atmIssuerAuthData = null;
		atmIssuerScript71 = null;
		atmIssuerScript72 = null;

		// Reset host call state
		atmHostCallInProgress = false;
		atmHostCallSuccess = false;
		atmNeedsReversal = false;

		// Reset EMV-related state
		isQuickChipTransaction = false;
		pinBypassActionOK = false;
		pinBypassActionIndex = 0;
		appSelectedIndex = 0;
		appSelectedConfirmOK = 0;
		asciiPAN = null;
		cardType = null;

		android.util.Log.d("GlobalPara", "ATM transaction state reset complete");
	}

	/** TIP-01: every amount string and the chip amount from the ONE breakdown. The only writer of these mirrors. */
	public static void applyAmounts(AmountBreakdown a) {
		atmPreview = false;   // a real transaction is starting (DebugReceiptPreview sets the flag after this call)
		atmAmounts = a;
		atmSelectedAmount = Money.dollars(a.withdrawal);
		atmFee = Money.dollars(a.fee);
		atmTotal = Money.dollars(a.total);
		strAmount = a.sale > 0 ? a.chipAmountCents() : "0";
	}

	/** The amount state of "no transaction": used by every reset site (6.2.13 review M7). */
	public static void clearAmounts() {
		atmAmounts = AmountBreakdown.balanceInquiry();
		atmSelectedAmount = "0.00";
		atmFee = "0.00";
		atmTotal = "0.00";
		strAmount = "0";
	}

	/**
	 * Partial reset - only resets host response but keeps amount/mode.
	 * Call this when retrying a transaction after an error.
	 */
	public static void resetATMHostResponse() {
		android.util.Log.d("GlobalPara", "resetATMHostResponse() called");

		// Reset card data for retry
		atmTrack2Data = "";
		atmEncryptedPinBlock = "";
		atmEmvData = "";
		atmSensitiveEmvData = "";
		atmEntryMode = 0;
		atmLastFourDigits = "";
		atmDukptKsn = "";
		atmEncryptedTrack2 = "";

		// Reset host response
		atmAuthCode = "";
		atmReferenceNumber = "";
		atmResponseCode = "";
		atmResponseMessage = "";

		// Reset host call state
		atmHostCallInProgress = false;
		atmHostCallSuccess = false;
		atmTransactionComplete = false;
		// NOT atmTransactionInProgress: that is the transaction's lifecycle flag, owned by
		// MainActivity (set when a transaction starts, cleared on every exit of the
		// transaction thread). This method is called at the START of a transaction, one
		// line after the flag is set; clearing it here left the flag false for the whole
		// transaction, so every guard that read it (duplicate start, POS "customer
		// transaction in progress", printer and report guards) was asleep during the card
		// and PIN phase — since the baseline (TXN-01, 6.2.12).
	}
}