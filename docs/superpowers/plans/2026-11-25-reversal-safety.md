# Reversal Safety (6.2.28) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** a reversal reply from the switch is read correctly. A stale reversal can never reach the host. Automatic retrying is capped. Frontline staff see a centre banner when a transaction is being cancelled.

**Architecture:**
- The decisions live in small pure-Java classes that unit tests drive without a device:
  - `LastSentSequence`
  - `ReversalSendGuard`
  - `ReversalRetryPolicy`
  - `ReversalBannerPolicy`
- `AtmTransactionManager` and `AtmHostService` call those classes at the few points the spec names.
- Every Type 86 already funnels through `AtmTransactionManager.sendReversalWithRetry`, so the guard sits there once. The integration tests prove that funnel with an injected connection.

**Tech Stack:** Java 8, Android SDK 31, JUnit 4 (pure JVM, `unitTests.returnDefaultValues = true`), org.json in tests.

**Spec:** `docs/superpowers/specs/2026-11-25-reversal-safety-design.md`. Read it with this plan. Its "Settled after the builder check" items 1 to 10 are binding.

## Global Constraints

- **Branch:** `release/v6.2.28`. It already holds the owner-approved, uncommitted Network Configuration work and the REV-03 banner scaffolding (`ReversalBanner`, `overlay_reversal_banner.xml`, `DebugReversalBannerPreview`, `DebugForceReversal`). Do not revert or reformat any of it.
- **No commits, pushes or tags.** The owner commits. Each task ends with a green test run, not a commit.
- **Build:**
  - `JAVA_HOME=/opt/homebrew/opt/openjdk@17`. Run `./gradlew --stop` before the first build.
  - Delete Finder duplicates `* [0-9].*` under `app/build` if D8 complains.
- **Test command (whole suite):** `cd /Users/broadbent/Documents/TFI/Castle/CashlessATM && JAVA_HOME=/opt/homebrew/opt/openjdk@17 ./gradlew testMkskDebugUnitTest`.
  - Three failures already exist on main and are not ours: `EmvTagEnhancerTest` ×2 and `testProcessorConfigDns`.
  - "Green" means no other failures.
- **`SequenceCounter`** stays byte-for-byte unchanged (owner rule).
- **Synthetic identifiers only** in tests:
  - TID `TEST0001`;
  - PAN 4111111111111111;
  - no real TIDs, serials or keys.
- **On-screen and receipt text:**
  - no "TFI";
  - no phone number;
  - no em dash (U+2014) and no en dash (U+2013);
  - never "DO NOT GIVE CASH".
  - Grep for both dashes before finishing Task 6.
- **Never log the Type 86 F9 (EMV) field.**
- **`SAFETY_STOP_FAILED_RECORDS = 2`** is unchanged in value. The automatic-round cap is **3**.
- **Use these exact strings:**
  - **Out-of-service text** (both `banner_out_of_service` and `ReversalGatePolicy.MSG_OUT_OF_SERVICE`): `OUT OF SERVICE. CALL SUPPORT.`
  - **`banner_reversal_pending`:** `A previous transaction could not be cancelled. CALL SUPPORT.`
  - **`MSG_PROCESSING`:** `Please wait. Processing a previous transaction.`
  - **POS stale reply:** `PosWire.ERR_INVALID_REQUEST` with `Reversal not sent: a newer transaction has completed`.

## Review Focus

1. **Upgrade with records already on disk:**
   - A field terminal installs 6.2.28 holding 1 or 2 FAILED records and no last-sent sequence.
   - Each becomes STALE and is never sent.
   - 1 record keeps the terminal in service; 2 take it out of service, as they did before.
   - Test: `ReversalRetryPolicyTest.upgradeWithUnknownLastSent_failedBecomesStale_andCounts`.
2. **The sequence wraps from 9999 to 1:**
   - The guard compares by equality only.
   - A reversal for 9999 after an 85 for 1 is stale; a reversal for 1 after an 85 for 1 is sent.
   - Test: `ReversalSendGuardTest.wrapAroundComparesByEquality`.
3. **A reversal racing a new withdrawal:**
   - While an 85 for N+1 holds the lock, a reversal for N must wait. It then finds itself stale and writes nothing.
   - Test: `ReversalSendGuardTest.reversalWaitsForInFlight85ThenIsStale`, using two threads and a latch.
4. **A reply with a short or odd F3:**
   - `0002` for seq 2 is accepted.
   - `2` for seq 2 is accepted (numeric compare).
   - Blank F3 is accepted when F4 is blank.
   - Non-numeric F3 is ignored for matching.
   - Tests in `ReversalReplyAcceptanceTest`.
5. **The register (POS) path after a connect failure:**
   - `currentRequest` is a newer, never-sent 85, so its sequence is not the last sent.
   - The POS reversal must be refused with the stale message and must not write.
   - Test: `AtmTransactionManagerReversalGuardTest.posPathAfterConnectFailure_isRefused`.

---

### Task 1: REV-08 accept the switch's acknowledgement, plus REV-07 logging

**Files:**
- Modify: `app/src/main/java/castech/emvtxn/atm/host/ReversalResponse.java`
- Modify: `app/src/main/java/castech/emvtxn/atm/host/HyosungMessageParser.java:173-190`
- Modify: `app/src/main/java/castech/emvtxn/atm/host/AtmHostConnection.java:276-303`
- Modify: `app/src/main/java/castech/emvtxn/LogMask.java`
- Test: `app/src/test/java/castech/emvtxn/atm/host/ReversalReplyAcceptanceTest.java` (new)

**Interfaces:**
- Produces:
  - `ReversalResponse.setRawSequenceField(String)`.
  - `String getRawSequenceField()`.
  - `boolean isAccepted()`: F4 blank (null or "") or `"00"`.
  - `boolean isAcceptedFor(int originalSequence)`: `isAccepted()`, and when the raw F3 is non-blank and all digits, `Integer.parseInt(F3) == originalSequence`.
  - `String describeReply()`: `fields=N F2="86" F3="0002" F4=""`.
  - `LogMask.std1Fields(byte[] msg, int lastField)`: `std1` rendering of fields 0 to `lastField` only, followed by `<FS>…(+K fields not logged)`.

- [ ] **Step 1: Write the failing tests.**
  - `benchReply_blankF4_isAccepted`:
    - Frame the exact live shape for EFX: `0x00 0x1B` + `H0.000000␜TEST0001␜86␜0002␜` (27 payload bytes).
    - Parse it with `HyosungMessageParser.forEfx().parseReversalResponse(bytes)`.
    - Assert `isAccepted()` and `isAcceptedFor(2)`.
    - Assert `getResponseCode()` is `""`.
  - `f4_00_isAccepted`: build the fields directly with `parseReversalResponseFromFields(new String[]{"H0.000000","TEST0001","86","0002","00"})`. Assert `isAcceptedFor(2)`.
  - `f4_12_isRejected`: F4 `"12"`. Assert `!isAccepted()` and code `"12"`.
  - `f3Mismatch_isRejected`: F3 `"0003"`, F4 `""`. Assert `!isAcceptedFor(2)` and `isAccepted()`.
  - `shortNumericF3_matches`: F3 `"2"`. Assert `isAcceptedFor(2)`.
  - `blankOrNonNumericF3_ignoredForMatching`: F3 `""`, then F3 `"AB12"`. Assert `isAcceptedFor(2)` for both.
  - `wrongF2_isParseError`: F2 `"85"`. `@Test(expected = HyosungMessageParser.ParseException.class)`.
  - `describeReply_quotesBlankF4`: contains `F4=""`.
  - `std1Fields_neverRendersF9`:
    - Build a reversal with `HyosungMessageBuilder.forEfx().buildReversalRequest(r)`, where `r` has `emvData = "ud9F0206000000001100"`.
    - Assert `LogMask.std1Fields(msg, 8)` does not contain `9F02`, and contains `not logged`.

- [ ] **Step 2: Run the tests and confirm they fail.**
  - Run: `... ./gradlew testMkskDebugUnitTest --tests "*ReversalReplyAcceptanceTest*"`
  - Expected: compile failure on `isAcceptedFor`, `getRawSequenceField` and `std1Fields`.

- [ ] **Step 3: Implement.**
  - **Parser:** stores `getField(fields,3)` via `setRawSequenceField`. It keeps `setSequenceNumber(parseSequence(...))`.
  - **`isAccepted()`:** the blank-or-00 rule above.
  - **`AtmHostConnection.sendReversal`:**
    - The request log becomes `Log.d(TAG, "[" + name + "] Reversal REQ: " + LogMask.std1Fields(requestMessage, 8))`.
    - After parsing, add `Log.i(TAG, "[" + name + "] Reversal reply: " + response.describeReply() + " bytes=" + responseMessage.length)`.
    - On `ParseException`, log at INFO the field count and the first 5 fields (via `LogMask.std1Fields(responseMessage, 4)`), then rethrow.

- [ ] **Step 4: Run the tests and confirm they pass.** Same command. Expected: 9/9 PASS.

- [ ] **Step 5: Run the whole suite.** Expected: only the 3 known failures.

---

### Task 2: Last sent sequence and the send guard (pure)

**Files:**
- Create: `app/src/main/java/castech/emvtxn/atm/host/LastSentSequence.java`
- Create: `app/src/main/java/castech/emvtxn/atm/host/ReversalSendGuard.java`
- Test: `app/src/test/java/castech/emvtxn/atm/host/ReversalSendGuardTest.java`

**Interfaces:**
- Produces:
  - **`LastSentSequence`.** A `Store` interface like `SequenceCounter`'s: `int load(); void save(int seq);`, where 0 means unknown. Also:
    - `static LastSentSequence persistent(Context)`: prefs `atm_last_sent`, key `seq`, `commit()`.
    - `static LastSentSequence inMemory()`.
    - `int get()`.
    - `void set(int seq)`.
    - `void clear()`: saves 0.
  - **`ReversalSendGuard(LastSentSequence last)`:**
    - `Object lock()`.
    - `void markSent(int seq)`: called holding `lock()`.
    - `boolean mayReverse(int originalSequence)`: true only when `last.get() != 0 && last.get() == originalSequence`.
    - `void onBatchClose()`: `last.clear()`.
    - `int lastSent()`.
  - **`StaleReversalException extends Exception`** (nested in `ReversalSendGuard`), with `int originalSequence` and `int lastSent`.

- [ ] **Step 1: Write the failing tests.**
  - `unknown_isStale`: fresh store, so `mayReverse(5)` is false.
  - `sameSequence_mayReverse`: `markSent(70)`, so `mayReverse(70)` is true.
  - `incidentReplay_newer85_makesStale`: `markSent(70)`, then `markSent(71)`, so `mayReverse(70)` is false.
  - `batchClose_makesEverythingStale`: `markSent(70)` and `onBatchClose()`, so `mayReverse(70)` is false.
  - `persistsAcrossRestart`: share one fake `Store`, create two `LastSentSequence` instances over it, and assert the second reads 70.
  - `wrapAroundComparesByEquality`: `markSent(1)`. Then `mayReverse(9999)` is false and `mayReverse(1)` is true.
  - `reversalWaitsForInFlight85ThenIsStale`:
    - Thread A holds `lock()`, calls `markSent(71)`, waits on a latch, then releases.
    - Thread B does `synchronized(lock()) { result = mayReverse(70); }`.
    - Assert B finishes only after A releases, and `result == false`.

- [ ] **Step 2: Run them and confirm they fail** (the classes do not exist yet).
- [ ] **Step 3: Implement both classes.**
- [ ] **Step 4: Run them and confirm 7/7 PASS.** Then run the whole suite and confirm it is green.

---

### Task 3: Wire the guard into `AtmTransactionManager` (G1 at the funnel)

**Files:**
- Modify: `app/src/main/java/castech/emvtxn/atm/host/AtmTransactionManager.java`:
  - constructor ~102;
  - withdrawal ~443-472;
  - balance inquiry ~655-680;
  - host totals ~1290-1315;
  - `sendReversalDirect` ~1410;
  - `sendReversal(String)` ~1440;
  - `sendReversalWithRetry` ~1481.
- Modify: `app/src/main/java/castech/emvtxn/atm/host/AtmHostService.java`, where it constructs the `AtmTransactionManager` (pass `LastSentSequence.persistent(context)`).
- Test: `app/src/test/java/castech/emvtxn/atm/host/AtmTransactionManagerReversalGuardTest.java`

**Interfaces:**
- Consumes: Task 1 `isAcceptedFor`, and Task 2 `ReversalSendGuard` and `LastSentSequence`.
- Produces:
  - `enum ReversalOutcome { ACCEPTED, REJECTED, STALE, NO_REPLY }`, nested in `AtmTransactionManager`:
    - `REJECTED` means a parseable reply that is not accepted;
    - `NO_REPLY` means a connection error or timeout.
  - `ReversalOutcome sendReversalDirectOutcome(ReversalRequest)`. The existing `boolean sendReversalDirect` delegates to it and returns `== ACCEPTED`.
  - `ReversalOutcome getLastReversalOutcome()`.
  - `ReversalSendGuard getSendGuard()`.
  - `boolean isLastTransactionStale()`: `currentRequest != null && !guard.mayReverse(currentRequest.getSequenceNumber())`.
  - Package-private test constructor `AtmTransactionManager(ProcessorConfig, CastleKeyManager, SequenceCounter, LastSentSequence, AtmHostConnection)`. The public 3-arg constructor passes `LastSentSequence.inMemory()`; the 4-arg production constructor takes `LastSentSequence`.

- [ ] **Step 1: Write the failing tests.**
  - **Setup:**
    - `ProcessorConfig.forEfx("127.0.0.1", "TEST0001")`.
    - An `AtmHostConnection` with `injectStreamsForTest(out, in)`. `in` holds the Task 1 bench reply bytes.
    - `out` is a `ByteArrayOutputStream`. Assert on `out.size()` to prove whether anything was written.
  - `incidentReplay_staleReversal_writesNothing`:
    - `guard.markSent(70)` then `markSent(71)`.
    - Send a reversal whose `originalSequenceNumber` is 70.
    - Expect outcome `STALE` and `out.size() == 0`.
  - `sameSequence_isSent_andAccepted`: `markSent(2)` and a reversal for 2. Expect `ACCEPTED` and `out.size() > 0`.
  - `unknownLastSent_isStale_writesNothing`.
  - `hostRejection_isRejected_notRetried`:
    - The reply has F4 `12`.
    - Expect `REJECTED`, exactly one request written, and no second attempt, even though `getMaxReversalRetries()` is 3.
  - `posPathAfterConnectFailure_isRefused`:
    - `markSent(5)`, then set `currentRequest` to seq 6 (never sent) via the existing package-private state, or a `setCurrentRequestForTest` hook you add.
    - Assert `isLastTransactionStale()` is true.
    - `sendReversal("01")` writes nothing.
    - Use a `CountDownLatch` listener on `onReversalComplete(false)`.
  - `batchClose_clearsLastSent`: call the host-totals success branch through a small extracted method, `onHostTotalsSent()`. Assert `getSendGuard().lastSent() == 0`.

- [ ] **Step 2: Run the tests and confirm they fail.**

- [ ] **Step 3: Implement.**
  1. **Both 85 points.** Replace the bare `requestSentToHost = true;` with:
     - `synchronized (guard.lock()) {`
     - `guard.markSent(request.getSequenceNumber());`
     - `requestSentToHost = true;`
     - the existing send call (`sendTransaction` or the Triton `sendAndReceiveRaw` pair)
     - `}`
     - `processTransactionResponse` stays outside the lock.
     - `markSent` runs after `connectFresh()`, so a connect failure never records it.
  2. **Proactive marking.** After `markSent`, call `reversalManager.markOlderStale(seq)` when the manager is non-null. Task 4 creates that method.
  3. **Host totals.** After a successful send, call `onHostTotalsSent()`. It runs `guard.onBatchClose()` and `reversalManager.markAllUndeliveredStale()` (Task 4).
  4. **`sendReversalWithRetry`.**
     - It first does `synchronized (guard.lock()) { if (!guard.mayReverse(reversal.getOriginalSequenceNumber())) throw new ReversalSendGuard.StaleReversalException(...); <write and read> }`.
     - It retries only on `ConnectionException`.
     - The guard check repeats inside the lock on every attempt.
  5. **Outcome mapping.**
     - Map to the `ReversalOutcome` values: accepted is `isAcceptedFor(original)`.
     - Log the not-accepted line with the F4 in quotes: `responseCode="" `.
     - `sendReversal(String)` notifies `false` on `STALE` and logs `Reversal not sent: stale (orig=N lastSent=M)`.

- [ ] **Step 4: Run the tests and confirm 6/6 PASS.** Then run the whole suite and confirm it is green.

---

### Task 4: The record model: STALE, automatic rounds, and gate messages

**Files:**
- Modify: `app/src/main/java/castech/emvtxn/atm/host/ReversalPersistenceManager.java` (`PendingReversal` ~521-830, `markForRetry` ~354)
- Modify: `app/src/main/java/castech/emvtxn/atm/host/ReversalGatePolicy.java`
- Test: extend `ReversalRecordHistoryTest.java` and `ReversalGatePolicyTest.java`

**Interfaces:**
- Produces:
  - **`PendingReversal`:**
    - `STATUS_STALE = "stale"`.
    - `int getAutoRounds()` and `setAutoRounds(int)`. JSON key `autoRounds`, default 0.
  - **`ReversalPersistenceManager`:**
    - `int markOlderStale(int lastSentSeq)`: every record in PENDING*, FAILED or PROCESSING whose sequence `!= lastSentSeq` becomes STALE, with lastError `Not sent: newer transaction`. It returns the count.
    - `int markAllUndeliveredStale()`: the same, for every sequence.
    - `markForRetry` leaves STALE untouched and returns `boolean` (false for STALE or missing).
  - **`ReversalGatePolicy`:**
    - `isActive` and `isRetryable` exclude STALE.
    - `static boolean isUndelivered(String status)` is FAILED or STALE.
    - `decide(drainRunning, activeCount, undeliveredCount)` takes the undelivered count (parameter renamed).
    - The new `MSG_*` strings are listed in Global Constraints.

- [ ] **Step 1: Write the failing tests.**
  - `staleAndAutoRounds_roundTripJson`: use `PendingReversal.fromJson(toJson())`.
  - `oldRecordWithoutAutoRounds_defaultsZero`.
  - `isUndelivered_failedAndStale`.
  - `staleIsNeitherActiveNorRetryable`.
  - `safetyStop_oneStaleOneFailed_outOfService` (decide with 2), and `oneAlone_staysInService`.
  - `messages_haveNoDashesNoTfi`: for both MSG strings, assert there is no `\u2014`, no `\u2013` and no `TFI`.

  `markOlderStale` needs `SharedPreferences`. Test it through a static pure helper, `static String staleStatusFor(String status, int seq, int lastSent)` (returns the new status or null). Cover it in `staleStatusFor_rules`:
  - PRESEND is left alone;
  - same sequence is left alone;
  - an older FAILED record becomes STALE.

- [ ] **Step 2: Run them and confirm they fail.**
- [ ] **Step 3: Implement.** Update every caller of `ReversalGatePolicy.decide` and of the failed count in `AtmHostService`:
  - `countFailedReversals` becomes `countUndeliveredReversals`;
  - `getReversalBacklog`;
  - `blockedByReversalGate`;
  - the drain `finally` block.
  - `ReversalBacklog.failedCount` keeps its name but now carries the undelivered count (Admin and the banner treat both the same).
- [ ] **Step 4: Run them and confirm they PASS.** Then run the whole suite and confirm it is green.

---

### Task 5: Retry cap, rejection handling and triggers (REV-05, settled items 1, 2, 5 and 9)

**Files:**
- Create: `app/src/main/java/castech/emvtxn/atm/host/ReversalRetryPolicy.java`
- Modify: `AtmHostService.java`:
  - `backgroundRetryTick` and `onNetworkAvailable` (~1291-1314);
  - `retryReversal` (~1318);
  - `processPendingReversals` (~1795);
  - `drainPendingReversalsBlocking` (~1421);
  - `attemptReversalWithBackoff` (~1550);
  - `sendReversalSync` (~1824).
- Modify: `MainActivity.java:1548` (`processPendingReversalsOnStartup`): pass `DrainTrigger.BOOT` and call `sweepOrphanedPresend()` first.
- Modify: `Fragment_page_admin_atm.java:1512` ("Process Reversals"): pass `DrainTrigger.OPERATOR_PROCESS`.
- Modify: `pos/AtmHostServiceGateway.java:246`: add the stale pre-check.
- Test: `app/src/test/java/castech/emvtxn/atm/host/ReversalRetryPolicyTest.java`

**Interfaces:**
- Consumes:
  - Task 3: `ReversalOutcome`, `sendReversalDirectOutcome` and `isLastTransactionStale`.
  - Task 4: `STATUS_STALE`, `autoRounds` and `isUndelivered`.
- Produces:
  - `enum DrainTrigger { POST_TRANSACTION, BACKGROUND, NETWORK, BOOT, OPERATOR_RETRY, OPERATOR_PROCESS }` in `ReversalRetryPolicy`, with `boolean isAutomatic()` (BACKGROUND, NETWORK, BOOT) and `boolean showsBanner()` (POST_TRANSACTION, OPERATOR_RETRY, OPERATOR_PROCESS).
  - `ReversalRetryPolicy.MAX_AUTO_ROUNDS = 3`.
  - `static boolean eligible(String status, int autoRounds, DrainTrigger t)`:
    - STALE is never eligible.
    - PRESEND is never eligible.
    - Active records are always eligible.
    - FAILED is eligible for operator triggers, and for automatic triggers when `autoRounds < MAX_AUTO_ROUNDS`.
    - POST_TRANSACTION takes active records only (as today).
  - `static boolean stopAttemptsAfter(ReversalOutcome o)`: true for ACCEPTED, REJECTED and STALE.
  - `static String statusAfter(ReversalOutcome o)`: STALE gives STATUS_STALE; REJECTED and NO_REPLY give STATUS_FAILED.
  - `static int autoRoundsAfter(int current, DrainTrigger t, ReversalOutcome o)`:
    - REJECTED gives `MAX_AUTO_ROUNDS` (the host answered; no automatic retry);
    - an automatic trigger gives `current + 1`;
    - otherwise `current`.
  - `static String presendSweepStatus(int recordSeq, int lastSent)`: the same, non-zero sequence gives STATUS_PENDING (reason timeout); anything else gives STATUS_STALE.
  - **`AtmHostService`:**
    - `drainPendingReversalsBlocking(DrainTrigger, ReversalProcessingCallback)` replaces the boolean.
    - `triggerReversalDrain(DrainTrigger)`. The no-arg form means POST_TRANSACTION.
    - `processPendingReversals(DrainTrigger, ReversalProcessingCallback)`.
    - `void sweepOrphanedPresend()`.
    - `boolean isLastTransactionStale()`.
    - `retryReversal` returns early with `callback.onProcessingComplete(0,0)` when `markForRetry` returns false.

- [ ] **Step 1: Write the failing tests.**
  - `fourthBackgroundRound_doesNotSend`: `eligible(FAILED, 3, BACKGROUND)` is false.
  - `thirdIsAllowed`: `eligible(FAILED, 2, BACKGROUND)` is true.
  - `operatorRetry_ignoresCap`: `eligible(FAILED, 3, OPERATOR_RETRY)` is true.
  - `staleNeverEligible_anyTrigger`: loop over every trigger.
  - `boot_and_network_countAsRounds`: `autoRoundsAfter(0, BOOT, NO_REPLY) == 1`, and the same for NETWORK.
  - `operator_doesNotCount`: `autoRoundsAfter(1, OPERATOR_PROCESS, NO_REPLY) == 1`.
  - `rejection_endsAutomaticRetry`: `autoRoundsAfter(0, BACKGROUND, REJECTED) == 3` and `stopAttemptsAfter(REJECTED)`.
  - `presendSweep_sameSeqPending_otherStale_unknownStale`.
  - `upgradeWithUnknownLastSent_failedBecomesStale_andCounts`: `staleStatusFor(FAILED, 7, 0)` gives STALE, and `isUndelivered(STALE)`.
  - `bannerTriggers`: `showsBanner()` is true exactly for POST_TRANSACTION, OPERATOR_RETRY and OPERATOR_PROCESS.

- [ ] **Step 2: Run them and confirm they fail.**

- [ ] **Step 3: Implement the policy, then wire `AtmHostService`.**
  - `pickNextDrainable` and `countReversals` use `eligible(...)`.
  - **Per-record attempt loop:**
    - Call `sendReversalDirectOutcome`.
    - Leave the loop at once when `stopAttemptsAfter(o)`.
    - On exit, persist `statusAfter(o)` (unless ACCEPTED) and `autoRoundsAfter(...)`.
  - **When the drain ends:**
    - It finishes when no eligible record remains, so a capped record is not retried again within the same tick.
    - After a STALE outcome, continue to the next record. Do not break as on exhaustion.
  - **Callers:**
    - `backgroundRetryTick` passes BACKGROUND.
    - `onNetworkAvailable` schedules a NETWORK drain.
    - The post-transaction listener passes POST_TRANSACTION.
  - **`sweepOrphanedPresend`:** for each PRESEND record, apply `presendSweepStatus(seq, guard.lastSent())` with reason `HyosungProtocol.REV_REASON_TIMEOUT`.
  - **POS gateway:** before installing the wrapper, if `hostService.isLastTransactionStale()`, return `callback.onError(PosWire.ERR_INVALID_REQUEST, "Reversal not sent: a newer transaction has completed")`.

- [ ] **Step 4: Run them and confirm they PASS.** Then run the whole suite and confirm it is green. Fix any test that called the removed boolean overloads.

---

### Task 6: The banner wiring (REV-03) and visible wording (G5)

**Files:**
- Create: `app/src/main/java/castech/emvtxn/atm/host/ReversalBannerPolicy.java`
- Modify: `AtmHostService.java`. Add a banner sink, separate from `listener`, so the temporary listeners in `sendReversalSync` and the POS wrapper cannot swallow it.
- Modify: `MainActivity.java`:
  - register the sink after `atmHostService` init;
  - show `ReversalBanner` on the UI thread;
  - fix `updateReversalBanner` to use the new strings.
- Modify: `res/values/strings.xml:19-20`.
- Modify: drain progress bodies in `AtmHostService` (they reach the receipt and its Detail line). Use:
  - `Reversal in progress`
  - `Reversal approved`
  - `Reversal pending. CALL SUPPORT.`
  - `Out of service. CALL SUPPORT.`
  - `Reversal complete (N sent)`
  - `applyReversalStatusToReceipt` must still match "in progress", "approved" and "complete".
- Modify: `Fragment_page_receipt.java:650` (customer receipt line `Please contact merchant.`, which is unchanged and fine). Then grep the receipt, the Admin page and the banners for U+2014, U+2013 and "TFI".
- Modify: `Fragment_page_admin_atm.java:1399-1470`:
  - a STALE row shows `Not sent: newer transaction` in red;
  - Retry is disabled for STALE;
  - Resolve is unchanged (Super only).
- Test: `app/src/test/java/castech/emvtxn/atm/host/ReversalBannerPolicyTest.java`, and extend `ReversalProgressTest`.

**Interfaces:**
- Consumes: Task 5 `DrainTrigger.showsBanner()`, and the existing `ReversalBanner.show(Activity, State, long amountCents, long whenMillis, Runnable onOk)`.
- Produces:
  - `interface AtmHostService.ReversalBannerSink { void onReversalBanner(ReversalBannerPolicy.Shown state, long amountCents, long createdMillis); void onReversalBannerHide(); }`.
  - `AtmHostService.setReversalBannerSink(ReversalBannerSink)`.
  - `enum ReversalBannerPolicy.Event { STARTED, CLEARED, FAILED_FIRST_TIME, FAILED_AGAIN, STALE }`.
  - `enum ReversalBannerPolicy.Shown { IN_PROGRESS, REVERSED, NOT_COMPLETED }` (keeps `atm.host` free of UI classes; MainActivity maps it to `ReversalBanner.State`); `static Shown stateFor(DrainTrigger t, Event e)`:
    - returns null when the banner is silent;
    - when `!t.showsBanner()`, returns null for every event;
    - otherwise STARTED gives IN_PROGRESS, CLEARED gives REVERSED, FAILED_FIRST_TIME gives NOT_COMPLETED, and FAILED_AGAIN and STALE give null.

- [ ] **Step 1: Write the failing tests.**
  - `postTransaction_started_showsInProgress`.
  - `cleared_showsReversed`.
  - `firstFailure_showsNotCompleted`.
  - `backgroundAndBoot_areSilent_forEveryEvent`.
  - `staleAndRepeatFailure_areSilent`.
  - `progressBodies_haveNoDashesNoTfi`: assert over every body string constant that you move into `ReversalProgress` as `BODY_*` constants.

- [ ] **Step 2: Run them and confirm they fail.**

- [ ] **Step 3: Implement.**
  - "First time" means the record's status before the attempt was not FAILED.
  - In MainActivity, NOT_COMPLETED and REVERSED keep the banner until OK. IN_PROGRESS is replaced by the next state.
  - Grep: `perl -ne 'print "$ARGV:$.: $_" if /\x{2013}|\x{2014}|TFI/; close ARGV if eof' -CSD app/src/main/res/values/strings.xml app/src/main/java/castech/emvtxn/atm/host/Reversal*.java`. Expected: no hits in on-screen strings.

- [ ] **Step 4: Run them and confirm they PASS.** Then run the whole suite and confirm it is green. Then `./gradlew assembleMkskDebug` and confirm the APK mtime is new.

---

### Task 7: Release notes and the bench pass

**Files:**
- Create: `docs/release-notes/6.2.28.md`. Use the folder that previous release notes use, if one exists (`ls docs | grep -i release`).

- [ ] **Step 1: Write the release notes.**
  - Lead with the reversal fix, in plain words:
    - the switch's acknowledgement was misread, so one reversal could be re-sent for days, and each re-send landed on the newest withdrawal;
    - now the reply is read correctly;
    - a reversal is never sent once a newer transaction or batch close has gone out;
    - automatic retries stop after 3 rounds;
    - a host rejection is not retried automatically;
    - two undelivered reversals stop the terminal;
    - the new centre banner;
    - the wording now says "CALL SUPPORT".
  - Then the Network Configuration items.
  - No em or en dashes.
- [ ] **Step 2: Install the debug APK on the bench S1F4** with the adb path in memory. Do not send KEYCODE_BACK.
- [ ] **Step 3: Bench check with the owner present** (the bench is live on EFX):
  - A forced reversal of a $10 withdrawal (`castech.emvtxn.DEBUG_FORCE_REVERSAL`) shows IN_PROGRESS and then TRANSACTION CANCELLED.
  - Logcat shows `Reversal reply: fields=5 F2="86" F3="0002" F4=""` and exactly one Type 86 written.
  - The processor shows one reversal.
  - The REV-03 NOT_COMPLETED state is checked through the preview broadcast.
- [ ] **Step 4: Hand back to the owner** for the version bump, commit, and release build.
