# Automatic Batch Close (BATCH-01) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A CasHUB parameter `auto_batch_time` makes the terminal close its batch (Type 87 reset + local close + printed report) once per business day at a set local time.

**Architecture:** A pure `AutoBatchTime` value (the parameter) and a pure `AutoBatchPolicy` (which scheduled close is due) are unit-tested. `AtmHostService` runs the close from the existing 60 s key-watch scheduler, using the same claim-then-recheck busy pattern as the key renewal, with its own claim counter that walk-up, register, key watch and reversal drain all respect. Batch records gain a v4 migration (close kind, host reset, processor totals); a pure `BatchCloseSlip` renders the printed report for both the manual and the automatic close; the Detail Report can show the last closed batch.

**Tech Stack:** Java 8 (no `java.time`: minSdk 24, no desugaring; use `Calendar`/`TimeZone`), Android SDK 31, SQLite, JUnit 4. Build with `JAVA_HOME=/opt/homebrew/opt/openjdk@17`.

**Spec:** `docs/superpowers/specs/2026-11-10-auto-batch-close-design.md`

## Global Constraints

- Parameter key `auto_batch_time`: `HH:mm` 24-hour terminal local time, or `off` (any case). Absent = off. Invalid = logged, current value kept. No catalogue default.
- Fires only when the terminal's zone is not GMT/UTC.
- Host failure: 3 tries in all, 5 minutes apart, each only when free; then local close marked "host totals not reset".
- Every automatic close prints its report, even with `receipt_printing` off. An empty batch is not closed and prints nothing.
- Empty batch = no row with result `APPROVED` or `DECLINED` in the open batch.
- The manual Close Batch, Host Totals query and register `settlement` behave exactly as in 6.2.26 (the manual slip text must be byte-identical).
- STD1 sequence mechanism untouched. Journal rows and the MyView push untouched.
- Synthetic identifiers only in tests (TIDs `TEST0001`, PAN `4111111111111111`).
- Unit test command: `cd /Users/broadbent/Documents/TFI/Castle/CashlessATM && JAVA_HOME=/opt/homebrew/opt/openjdk@17 ./gradlew testMkskDebugUnitTest --tests "<pattern>"`. Full suite has 3 known pre-existing failures (EmvTagEnhancerTest x2, HyosungProtocolTest.testProcessorConfigDns); no new ones allowed.
- Commit messages end with `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`. Commit on `release/v6.2.27` only; never push.

## Review Focus

1. A customer taps Withdrawal (or a register sale arrives) in the same second the close starts: the customer waits on "Terminal starting up, please wait" (walk-up) or gets `host_unreachable` "transaction in progress" (register); the close is never cut off and never cuts off a sale. Pinned by `PosReadinessTest.batchCloseRunningIsHostBusy` (Task 5) plus the device check in Task 7.
2. App restarts (crash, CasHUB update install, daily 03:36 reboot) right after a close: no second close that day. Pinned by `AutoBatchPolicyTest.alreadyDealtTodayIsNotDue` and the persisted last-dealt day (Task 5).
3. Terminal set to a time but still on GMT: nothing fires, Admin card says waiting for time zone. Pinned by `AutoBatchPolicyTest.gmtZoneIsNeverDue` (Task 2).
4. Out of paper at 23:30: the batch stays closed, the result says the print failed, the report reprints from Detail Report > Last closed batch. Pinned by `AutoBatchResultTest.printFailureKeepsClose` (Task 5).
5. CasHUB clears the key (blank) after it was set: terminal keeps the old time (only `off` turns it off). Pinned by `KmsConfigStoreAutoBatchTest.blankValueKeepsCurrent` (Task 1).

---

### Task 1: The `auto_batch_time` parameter

**Files:**
- Create: `app/src/main/java/castech/emvtxn/AutoBatchTime.java`
- Modify: `app/src/main/java/castech/emvtxn/GlobalPara.java` (field next to `atmReceiptPrinting`, line ~139)
- Modify: `app/src/main/java/castech/emvtxn/KmsConfigStore.java` (`backup()` payload line; `applyPayload` `case "auto_batch_time"`; helper like `tipRounding(...)`)
- Modify: `app/src/main/java/castech/emvtxn/AtmSettingsManager.java` (key constant, load ~112, both saves ~188/~235)
- Modify: `app/src/main/java/castech/emvtxn/CasHubParams.java` (javadoc key list ~127; apply-log summary ~243-250 adds `autoBatch=<toParam()>`)
- Test: `app/src/test/java/castech/emvtxn/AutoBatchTimeTest.java`, `app/src/test/java/castech/emvtxn/KmsConfigStoreAutoBatchTest.java`

**Interfaces:**
- Produces: `public final class AutoBatchTime` with `public static final AutoBatchTime OFF`; `public static AutoBatchTime parse(String raw)` (throws `IllegalArgumentException` with a reason for anything but `HH:mm` 00:00-23:59 or `off`; trims; `off` case-insensitive; one-digit hour `9:05` accepted, stored as `09:05`); `public boolean isOn()`; `public int hour()`, `public int minute()` (only meaningful when on); `public String toParam()` (`"off"` or `"HH:mm"`); `public String describe()` (`"off"` or `"23:30"`); `equals/hashCode`.
- Produces: `GlobalPara.atmAutoBatchTime` (`public static volatile AutoBatchTime`, default `AutoBatchTime.OFF`).

- [ ] **Step 1: Write the failing tests**

`AutoBatchTimeTest`: `parsesTwentyFourHour` (`"23:30"` → on, 23, 30, toParam `"23:30"`); `padsOneDigitHour` (`"9:05"` → `"09:05"`); `offIsOff` (`"OFF"`, `" off "` → `OFF`); `midnightAllowed` (`"00:00"`); `rejectsOutOfRange` (`"24:00"`, `"12:60"`, `"-1:00"` throw); `rejectsJunk` (`""`, `"2330"`, `"11:30pm"`, `"12:3"` throw); `roundTrips` (`parse(t.toParam()).equals(t)` for `"23:30"`, `"off"`).

`KmsConfigStoreAutoBatchTest` (style of `KmsConfigStoreReceiptPrintingTest`: save/restore `GlobalPara.atmAutoBatchTime` in `@Before/@After`, feed `KmsConfigStore.applyPayload`): `setsTime` (`auto_batch_time=23:30` → `GlobalPara.atmAutoBatchTime.toParam()` is `"23:30"`); `offTurnsOff`; `invalidKeepsCurrent` (start `23:30`, apply `25:00`, still `23:30`); `blankValueKeepsCurrent` (start `23:30`, apply `auto_batch_time=`, still `23:30`); `absentKeyLeavesValue` (payload without the key leaves `23:30`).

- [ ] **Step 2: Run them to verify they fail**

Run: test command with `--tests "*AutoBatchTime*" --tests "*KmsConfigStoreAutoBatch*"`. Expected: compilation failure, `AutoBatchTime` not found.

- [ ] **Step 3: Implement `AutoBatchTime` and the plumbing**

`KmsConfigStore`: `case "auto_batch_time": GlobalPara.atmAutoBatchTime = autoBatchTime(k, v, GlobalPara.atmAutoBatchTime); break;` with a helper shaped exactly like `tipRounding(...)` (log `Config auto_batch_time=<raw> rejected (<reason>) — keeping <current.toParam()>`). `backup()` adds `"auto_batch_time=" + GlobalPara.atmAutoBatchTime.toParam()`. `AtmSettingsManager` persists `toParam()` as a String under `"auto_batch_time"`, default `"off"`, parsed with `AutoBatchTime.parse` and falling back to `OFF` on a bad stored value.

- [ ] **Step 4: Run the tests to verify they pass**

Same command. Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/castech/emvtxn/AutoBatchTime.java app/src/main/java/castech/emvtxn/GlobalPara.java app/src/main/java/castech/emvtxn/KmsConfigStore.java app/src/main/java/castech/emvtxn/AtmSettingsManager.java app/src/main/java/castech/emvtxn/CasHubParams.java app/src/test/java/castech/emvtxn/AutoBatchTimeTest.java app/src/test/java/castech/emvtxn/KmsConfigStoreAutoBatchTest.java
git commit -m "BATCH-01: auto_batch_time CasHUB parameter (HH:mm or off)"
```

---

### Task 2: Which scheduled close is due

**Files:**
- Create: `app/src/main/java/castech/emvtxn/atm/AutoBatchPolicy.java`
- Test: `app/src/test/java/castech/emvtxn/atm/AutoBatchPolicyTest.java`

**Interfaces:**
- Consumes: `AutoBatchTime` (Task 1).
- Produces:
  - `public static boolean zoneReady(TimeZone zone)`: false for ids `GMT`, `UTC`, `Etc/UTC`, `Etc/GMT`, `Etc/Universal`, `Universal`, `Zulu`, `Etc/Zulu`, `Etc/GMT+0`, `Etc/GMT-0`, `Etc/GMT0`, `GMT0`, `Greenwich`; true otherwise.
  - `public static int dueCloseDay(long nowMillis, TimeZone zone, AutoBatchTime time, int lastDealtDay)`: returns the `yyyymmdd` of the most recent scheduled close at or before `now` in `zone` if it is later than `lastDealtDay`; else `0`. Returns `0` when `time` is off or `!zoneReady(zone)`.
  - `public static final long RETRY_GAP_MS = 5 * 60_000L; public static final int MAX_TRIES = 3;`
  - `public static boolean mayTryNow(long nowMillis, int triesSoFar, long lastTryMillis)`: `triesSoFar == 0`, or `triesSoFar < MAX_TRIES && now - lastTryMillis >= RETRY_GAP_MS`.

Algorithm for `dueCloseDay` (the one non-obvious part): build a `Calendar` in `zone` at `now`; set it to today's `hour:minute:00.000` with `setLenient(true)`; if that instant is after `now`, roll back one day and set the same wall time again. On a spring-forward day the lenient calendar moves a missing 02:30 to 03:30, which still yields one close for that date. The close's day is the calendar's `YEAR*10000 + (MONTH+1)*100 + DAY_OF_MONTH` after setting the wall time.

- [ ] **Step 1: Write the failing tests** (zone `America/New_York` unless named; helper `ny(y,m,d,h,min)` → millis)

`offIsNeverDue`; `gmtZoneIsNeverDue` (`GMT`, `UTC`, `Etc/UTC` with 23:30 at 23:45 → 0); `beforeTimeWithNothingDealtReturnsYesterday` (23:30, now 2026-11-10 10:00, last 0 → `20261109`); `atTimeIsDue` (now 2026-11-10 23:30:00 → `20261110`); `alreadyDealtTodayIsNotDue` (now 23:45, last `20261110` → 0); `slipPastMidnightStillYesterday` (now 2026-11-11 00:10, last `20261109` → `20261110`); `tonightStillDueAfterLateClose` (now 2026-11-11 23:31, last `20261110` → `20261111`); `afterMidnightTime` (00:15; now 2026-11-11 00:16, last `20261110` → `20261111`; now 2026-11-11 00:14 → 0 with last `20261110`); `offThreeDaysClosesOnceAsLatest` (now 2026-11-13 12:00, last `20261109` → `20261112`); `springForwardMissingTimeFiresOnce` (02:30 on 2027-03-14: now 03:31 last `20270313` → `20270314`); `fallBackRepeatedTimeFiresOnce` (01:30 on 2026-11-01: now 01:45 second occurrence, last `20261101` → 0); `zoneReadyTrueForNewYork`; `mayTryNowRules` (0 tries → true; 1 try 4 min ago → false; 1 try 5 min ago → true; 3 tries → false).

- [ ] **Step 2: Run to verify they fail**

Command with `--tests "*AutoBatchPolicyTest*"`. Expected: compilation failure.

- [ ] **Step 3: Implement `AutoBatchPolicy`** (pure, no Android imports, `final` class, private constructor).

- [ ] **Step 4: Run to verify they pass.** Expected: PASS (13 tests).

- [ ] **Step 5: Commit** `atm/AutoBatchPolicy.java` and its test: `git commit -m "BATCH-01: AutoBatchPolicy decides which scheduled close is due"`

---

### Task 3: Batch records v4 (close kind, host reset, processor totals)

**Files:**
- Create: `app/src/main/java/castech/emvtxn/atm/BatchClose.java`
- Modify: `app/src/main/java/castech/emvtxn/atm/TransactionLogManager.java` (DB version 3 → 4 at `:22-23`; `SQL_CREATE_BATCHES` gains columns; `onUpgrade` `if (oldVersion < 4)`; `closeCurrentBatch`; new readers)
- Test: `app/src/test/java/castech/emvtxn/atm/BatchCloseTest.java`

**Interfaces:**
- Produces `public final class BatchClose` (immutable): `public final boolean automatic; public final boolean hostReset; public final HostTotals host` (null when none) with nested `public static final class HostTotals { public final int withdrawals, balanceInquiries, transfers, nonCash, total; public final long cashDispensedCents, nonCashCents, surchargesCents; }`; factories `public static BatchClose manual()` (automatic false, hostReset true, host null), `public static BatchClose automatic(HostTotals host)` (hostReset true), `public static BatchClose automaticHostNotReset()` (hostReset false, host null); `public static HostTotals fromResponse(castech.emvtxn.atm.host.HostTotalsResponse r)` (null for null or `!r.isSuccess()`).
- Produces `public final class ClosedBatch` nested in `TransactionLogManager`: `public final int id; public final long openedAt, closedAt; public final BatchClose close;`.
- Produces on `TransactionLogManager`:
  - `public synchronized int closeCurrentBatch(DetailReport.Summary s, BatchClose how)`; the existing `closeCurrentBatch(Summary)` delegates with `BatchClose.manual()` (manual path unchanged).
  - `public synchronized ClosedBatch lastClosedBatch()` (highest id with `closed_at > 0`; null if none).
  - `public synchronized int countHostAnswered(int batchId)` (rows in the batch with result `APPROVED` or `DECLINED`).
- v4 columns on `batches`: `close_kind TEXT DEFAULT 'manual'`, `host_reset INTEGER DEFAULT 1`, `host_withdrawals INTEGER`, `host_bi INTEGER`, `host_transfers INTEGER`, `host_noncash INTEGER`, `host_total INTEGER`, `host_cash_cents INTEGER`, `host_noncash_cents INTEGER`, `host_surcharge_cents INTEGER` (NULL host columns = no processor totals). Each `ALTER` in its own try/catch like `V3_DDL`.

- [ ] **Step 1: Write the failing tests** (`BatchCloseTest`, pure): `manualIsResetNoTotals`; `automaticKeepsTotals`; `hostNotResetHasNoTotals`; `fromResponseNullOrFailedIsNull` (a `HostTotalsResponse` with `setSuccess(false)`); `fromResponseCopiesCountsAndCents` (response with `setSuccess(true)`, `setTransactionCounts("0003000100020000")` (withdrawals 3, transfers 1, balance inquiries 2, non-cash 0), `setTotalCashDispensed(6000)`, `setTotalNonCash(0)`, `setTotalSurcharges(900)`; assert each field, total 6).

- [ ] **Step 2: Run to verify they fail.** `--tests "*BatchCloseTest*"`. Expected: compilation failure.

- [ ] **Step 3: Implement `BatchClose` and the `TransactionLogManager` changes.** `HostTotalsResponse` amounts are already cents (`getTotalCashDispensed()`, `getTotalNonCash()`, `getTotalSurcharges()`); counts come from `getWithdrawalCount()` etc. and `getTotalTransactionCount()`.

- [ ] **Step 4: Run to verify they pass**, then the full suite (no new failures). SQLite parts are covered by the device check in Task 7 (no Robolectric in this project).

- [ ] **Step 5: Commit**: `git commit -m "BATCH-01: batches v4 records close kind, host reset and processor totals"`

---

### Task 4: One batch-close slip for manual and automatic closes; Detail Report for a closed batch

**Files:**
- Create: `app/src/main/java/castech/emvtxn/atm/report/BatchCloseSlip.java`
- Modify: `app/src/main/java/castech/emvtxn/MainActivity.java` (`printHostTotalsReceipt` `:1924` builds its text with `BatchCloseSlip`; `printDetailReport` `:1733` asks which batch)
- Modify: `app/src/main/java/castech/emvtxn/atm/report/DetailReport.java` (`Header` gains closed-batch fields; `render` prints them)
- Test: `app/src/test/java/castech/emvtxn/atm/report/BatchCloseSlipTest.java`, `app/src/test/java/castech/emvtxn/atm/report/DetailReportTest.java`

**Interfaces:**
- Consumes: `BatchClose`, `ClosedBatch` (Task 3).
- Produces `BatchCloseSlip`:
  - `public static String hostTotals(HostTotalsResponse r, boolean batchClosed, int batchId, long nowMillis)`: exactly the text `printHostTotalsReceipt` builds today (date formatted `MM/dd/yyyy HH:mm:ss` in the default zone from `nowMillis`).
  - `public static String autoClose(int batchId, String terminalId, long nowMillis, BatchClose how)`: same layout; header line `   AUTO BATCH CLOSE REPORT`; when `how.host != null` the COUNTS and AMOUNTS blocks from `how.host`; when `!how.hostReset` a block `HOST TOTALS NOT RESET` / `Processor could not be reached.` / `Run Host Totals to check.` in place of COUNTS/AMOUNTS; footer `   BATCH CLOSED (AUTOMATIC)`. Every line <= 32 columns.
- Produces `DetailReport.Header` constructor overload `Header(int batchId, long openedAt, long printedAt, String tid, long closedAt, BatchClose close)`; the old 4-arg constructor stays (open batch: `closedAt 0`, `close null`). `render` adds, for a closed batch: `Closed: MM/dd HH:mm` and `Auto-closed` when automatic; `Host totals not reset` when `!hostReset`; a `PROCESSOR TOTALS` block (withdrawals, cash dispensed, surcharges) when `close.host != null`.

- [ ] **Step 1: Write the failing tests**

`BatchCloseSlipTest`: `hostTotalsMatchesTheSixTwoTwentySixSlip` (golden string copied from the current `printHostTotalsReceipt` body for a fixed `nowMillis` and a synthetic response, `batchClosed=true`, batch 7, TID `TEST0001`; assert `equals`); `queryVariantHasHostTotalsHeader` (`batchClosed=false`); `autoCloseShowsProcessorTotals`; `autoCloseNotResetSaysSo` (contains `HOST TOTALS NOT RESET`, no `COUNTS`); `everyLineFitsThirtyTwo` (both variants).
`DetailReportTest`: `closedBatchHeaderShowsCloseAndAuto`; `closedBatchNotResetLine`; `closedBatchProcessorTotalsBlock`; `openBatchHeaderUnchanged` (old constructor renders exactly as before for an existing fixture).

- [ ] **Step 2: Run to verify they fail.** `--tests "*BatchCloseSlip*" --tests "*DetailReportTest*"`.

- [ ] **Step 3: Implement.** `printHostTotalsReceipt` keeps its printer thread and logging; only the text comes from `BatchCloseSlip.hostTotals(..., System.currentTimeMillis())`. `printDetailReport`: if `lastClosedBatch()` is non-null, first show a two-item chooser "Current batch" / "Last closed batch" (title "Detail Report"), then the existing Print / View / Cancel for the chosen batch; with no closed batch, behave exactly as today. Still refuse while `GlobalPara.atmTransactionInProgress`.

- [ ] **Step 4: Run the tests to verify they pass**, then the full suite.

- [ ] **Step 5: Commit**: `git commit -m "BATCH-01: shared batch-close slip; Detail Report can show the last closed batch"`

---

### Task 5: Run the automatic close

**Files:**
- Create: `app/src/main/java/castech/emvtxn/atm/AutoBatchResult.java`
- Modify: `app/src/main/java/castech/emvtxn/atm/host/AtmTransactionManager.java` (static claim counter beside `keyDownloadsActive` `:811`)
- Modify: `app/src/main/java/castech/emvtxn/atm/host/AtmHostService.java` (tick on the key-watch scheduler `:332`; busy test `:325`; drain deferral `:1235-1241`; new `isBatchCloseInProgress()`)
- Modify: `app/src/main/java/castech/emvtxn/pos/PosReadiness.java`, `app/src/main/java/castech/emvtxn/pos/AtmHostServiceGateway.java` (`getNotReadyReason` `:75`)
- Modify: `app/src/main/java/castech/emvtxn/MainActivity.java` (`isTransactionReady` `:6182`; gate retry counter `:3150`; register a slip printer with the host service after init `:1170-1174`)
- Test: `app/src/test/java/castech/emvtxn/atm/AutoBatchResultTest.java`, `app/src/test/java/castech/emvtxn/pos/PosReadinessTest.java`

**Interfaces:**
- Consumes: `AutoBatchTime`, `GlobalPara.atmAutoBatchTime` (Task 1); `AutoBatchPolicy` (Task 2); `BatchClose`, `TransactionLogManager.closeCurrentBatch(Summary, BatchClose)`, `countHostAnswered`, `currentBatchId` (Task 3); `BatchCloseSlip.autoClose` (Task 4).
- Produces on `AtmTransactionManager`: `public static void claimBatchClose()`, `public static void releaseBatchClose()`, `public static boolean isBatchCloseRunning()` (an `AtomicInteger`, same shape as the key-download claim).
- Produces on `AtmHostService`: `public boolean isBatchCloseInProgress()`; `public interface SlipPrinter { boolean print(String text); }` and `public void setSlipPrinter(SlipPrinter p)`; `public static String autoBatchStatusLine()` for the Admin card (Task 6).
- Produces `AutoBatchResult` (pure): enum `Kind { CLOSED, CLOSED_HOST_NOT_RESET, SKIPPED_EMPTY }`; fields `int closeDay; int batchId; Kind kind; boolean printed; long atMillis`; `public String describe()` e.g. `11/10 23:30 closed batch 012, printed` / `11/10 23:30 closed batch 012, host totals not reset, printed` / `11/10 23:30 skipped, batch empty` / `..., print failed`; `public String toPref()` and `public static AutoBatchResult fromPref(String)` (null on blank or junk).
- `PosReadiness.notReadyReason` gains a sixth argument `boolean batchCloseRunning`, checked right after "key downloading", returning `REASON_HOST_BUSY` ("transaction in progress").

Behaviour of the tick (`autoBatchTick()`, called from `keyWatchTick` after the key logic, own try/catch so neither can kill the other):
1. Return unless initialized, not DUKPT, and `GlobalPara.atmAutoBatchTime.isOn()`.
2. `day = AutoBatchPolicy.dueCloseDay(now, TimeZone.getDefault(), time, lastDealtDay)`; return if 0. When `day` differs from the in-memory pending day, reset tries to 0.
3. Return if `!AutoBatchPolicy.mayTryNow(now, tries, lastTryMs)`, if `keyWatchBusy(tm)`, or if `isKeyDownloadInProgress()`, or a register slot is armed (`PosTransactionObserver.isArmed()` if reachable from the service; otherwise the gateway's busy flags already covered by `keyWatchBusy`).
4. `claimBatchClose()`, then re-check step 3's busy conditions (release and return if busy).
5. If `countHostAnswered(currentBatchId()) == 0`: record `SKIPPED_EMPTY`, set `lastDealtDay = day`, release, return. No 87, no print.
6. `tries++`, `lastTryMs = now`; `tm.requestHostTotals(true, callback)` with its own `HostTotalsCallback` (never the global listener). The claim is held until the callback finishes.
7. Callback success (`response.isSuccess()`): summarize the open batch, `closeCurrentBatch(summary, BatchClose.automatic(BatchClose.fromResponse(response)))`, print `BatchCloseSlip.autoClose(...)` through the `SlipPrinter` (always; ignore `receipt_printing`), record `CLOSED` with `printed`, set `lastDealtDay = day`.
8. Callback error or `!isSuccess()`: if `tries < MAX_TRIES`, release and wait for a later tick. Otherwise close locally with `BatchClose.automaticHostNotReset()`, print, record `CLOSED_HOST_NOT_RESET`, set `lastDealtDay = day`.
9. `lastDealtDay` and the last `AutoBatchResult` live in SharedPreferences `"auto_batch"` (keys `last_dealt_day`, `last_result`), written before the claim is released.
10. Busy everywhere else: `keyWatchBusy` adds `isBatchCloseRunning()`; the drain defers while it runs (same as for a key download); `isTransactionReady()` requires `!isBatchCloseInProgress()`; the walk-up gate does not count down while it runs (same as a key download); `AtmHostServiceGateway.getNotReadyReason` passes it to `PosReadiness`.
11. `MainActivity` registers a `SlipPrinter` that calls `Printer.printf(text)` and returns false on exception or when `Printer == null`; no paper check beyond what `printf` reports.

- [ ] **Step 1: Write the failing tests**

`AutoBatchResultTest`: `describeClosed`, `describeHostNotReset`, `describeSkipped`, `printFailureKeepsClose` (`CLOSED` with `printed=false` describes `closed batch 012, print failed`), `prefRoundTrip`, `junkPrefIsNull`.
`PosReadinessTest` (update existing calls to six arguments, `false` for the new one): `batchCloseRunningIsHostBusy` (initialized, key loaded, not downloading, batch close running → `REASON_HOST_BUSY`); `keyDownloadStillWinsOverBatchClose` (both → `REASON_KEY_DOWNLOADING`).

- [ ] **Step 2: Run to verify they fail.** `--tests "*AutoBatchResult*" --tests "*PosReadinessTest*"`.

- [ ] **Step 3: Implement** as described above.

- [ ] **Step 4: Run the tests, then the full suite.** Expected: PASS; only the 3 known failures.

- [ ] **Step 5: Commit**: `git commit -m "BATCH-01: run the automatic close from the idle watch, claim the host connection, print"`

---

### Task 6: Admin card, hand-off and docs

**Files:**
- Modify: `app/src/main/java/castech/emvtxn/Fragment_page_admin_atm.java` (fee/receipt card `:775-778`)
- Modify: `docs/CODE-REVIEW-BACKLOG.md` (BATCH-01 entry `:233`: built 6.2.27; remove the claim that the portal receives each batch-close summary; add a new open item for the register `settlement` not closing the local batch)
- Modify: `docs/CASTLE_POS_INTEGRATION_SPEC.md` only if it documents `settlement` readiness codes (note: a register request during an automatic close gets `host_unreachable` "transaction in progress")
- Provisioning hand-off: run `tools/provisioning-handoff.sh` per `docs/CASHUB-PARAMETER-HANDOFF.md` (add `AutoBatchTime` to its READERS if it reads only `KmsConfigStore` `case` labels plus reader classes; then `copy`), add `auto_batch_time` to the example payload with `23:30`, write `CHANGES-6.2.26-6.2.27.md` from the template saying: values `HH:mm` or `off`, absent = off, clearing does not revert (send `off`), needs `time_zone` on the same terminal, every automatic close prints.

**Interfaces:**
- Consumes: `GlobalPara.atmAutoBatchTime.describe()` (Task 1), `AtmHostService.autoBatchStatusLine()` (Task 5).

- [ ] **Step 1: Admin line.** Under the Receipt line: `Auto batch close: off` | `Auto batch close: 23:30` | `Auto batch close: 23:30, waiting for time zone` (when `!AutoBatchPolicy.zoneReady(TimeZone.getDefault())`), then `Last: <AutoBatchResult.describe()>` when one exists.
- [ ] **Step 2: Run the hand-off script's check mode** and confirm it lists `auto_batch_time` as new. Expected output names the key.
- [ ] **Step 3: Docs edits** as listed.
- [ ] **Step 4: Full suite + debug build** (`./gradlew --stop; ./gradlew clean assembleMkskDebug` with JDK 17). Expected: BUILD SUCCESSFUL, only the 3 known test failures.
- [ ] **Step 5: Commit**: `git commit -m "BATCH-01: Admin card line, provisioning hand-off, backlog"`

---

### Task 7: Bench check (no code)

On the bench S1F4 PRO over adb, with a build of this branch (release-signed install, since the bench holds the release-signed app):
1. Set `auto_batch_time` to two minutes from now through CasHUB (or provisioning sync) with `time_zone` already set; run one tap balance inquiry first so the batch is not empty.
2. Watch logcat: claim, Type 87 reset, local close, slip printed; Admin card shows `Last: ... closed batch NNN, printed`; Detail Report offers Last closed batch with Auto-closed and processor totals.
3. Restart the app: no second close. Empty batch next day: skipped, nothing printed.
4. Start a walk-up at the set time: the close waits for it.
5. Record results in the hand-off BUILD-INFO when the release is built (owner's request).
