# Cashless ATM — Release Notes

Castle S1F4 PRO · package `castech.emvtxn` · production APK `S1FP-TFI-v<version>.apk` (mksk release flavor)

Newest release first. Every versioned PR adds an entry here **before** it is merged; the
entry is part of the PR. Readers: TFI engineering, operations/support, and partner teams
(Axium) who follow what changed and why — so entries say what an operator or a customer
will notice, not only what the code does. Ticket IDs (`HOST-04`, `ADM-05`, …) refer to
`docs/CODE-REVIEW-BACKLOG.md`, which carries the full failure scenario for each.

---

## How to write an entry (going forward)

1. **One entry per versioned PR**, added on the release branch as its last commit, so
   the notes ship with the code they describe. Version bump (`app/build.gradle`
   `versionName` / `versionCode`), release-notes entry, PR, merge, then tag `v<version>`
   on the merge commit (`git tag -a v6.2.6 -m "…" && git push origin v6.2.6`).
2. **Header line:** version · date · PR link · base version · `versionCode`.
3. **Sections, in this order, omitting any that are empty:**
   - **Highlights** — 2–4 sentences a non-engineer can act on.
   - **What operators and customers will notice** — visible behaviour changes, screen text,
     new prompts, anything support will get asked about.
   - **Fixes** — grouped by area (Host / Transaction / Admin / Security / POS / Other).
     One line each: the symptom first, the cause second, the ticket ID last.
   - **Security / PCI** — always call these out separately, even if also listed above.
   - **Known issues and deferred** — what is *not* in this release and where it is tracked.
   - **Verification** — what was tested, on what, and what was not.
   - **Upgrade notes** — install method (CasHUB plain-install push), config migration,
     anything that must be done on the terminal after the update.
4. **Write the symptom, not the diff.** "A single connect failure could take the terminal
   out of service" — not "moved `requestSentToHost` after `ensureConnected()`".
5. Never put card data, keys, PINs, credentials or customer identifiers in this file.

Template:

```markdown
## 6.2.X — YYYY-MM-DD · PR #N · base 6.2.(X-1) · versionCode NN

### Highlights
### What operators and customers will notice
### Fixes
**Host / network** · **Transaction** · **Admin** · **Security / PCI** · **POS** · **Other**
### Known issues and deferred
### Verification
### Upgrade notes
```

---

## 6.2.30 · 2026-12-15 · chip data presents a cash ATM (EMV-02/03), host settings live, key request limits, top message bar · base 6.2.29 · versionCode 92

### Highlights
The chip data now tells the card and the network that this terminal is a cash ATM (EMV-02). A
processor review found the EMV data sent to Pulse described an attended merchant terminal (Terminal
Type 22, no cash capability, a fixed sample serial) while the rest of the message said ATM cash
withdrawal. Plus five small fixes from the field. A CasHUB change to the host, port, terminal ID or processor now
takes effect without restarting the app (HOST-16). A terminal that cannot get a working key no longer
floods the MUX with key requests: one request per customer, then at most one every 5 minutes (HOST-17).
Short messages now show in a bar at the top of the screen instead of at the bottom over Exit Admin
(UI-01). The Wi-Fi icon shows the right bars when Location is switched off (NET-02).

### What operators and customers will notice
- **Chip and tap cards.** Nothing changes on screen. The card is now told it is at an unattended
  bank ATM, so a card whose issuer blocks ATM use is refused by the card itself instead of reaching
  the host. Watch for any rise in declines or tap read errors after the update.
- **Messages at the top.** "Printer test successful", "Invalid PIN", "Duplicate receipt printed" and
  the other short messages appear in a dark bar under the title bar for 3 seconds (5 for longer
  ones). Tap it to hide it sooner. Nothing covers the bottom buttons any more.
- **No-key wait.** A customer who starts a transaction while the terminal has no working key sees
  "Terminal starting up. Please wait..." for up to a minute (longer only while a key download is
  actually running, 3 minutes at most), then "Terminal not ready. CALL SUPPORT." Before, the wait
  could run well over 2.5 minutes and ended with "please try again shortly".
- **Wi-Fi icon.** Shows bars on a connected terminal even with Location off (it showed an empty icon).
- **Wording.** No dashes in on-screen messages, the paper-out banner or the receipt print button.
  Raw error text ("Printer error: <exception>") is replaced by plain wording; the detail stays in
  the log.

### Fixes
**Transaction / EMV**
- The EMV data (DE55 at Pulse) described an attended merchant terminal: Terminal Type 9F35 = 22 on
  chip and most tap brands (Visa tap sent 00, Discover none), Additional Terminal Capabilities 9F40
  without the cash bit, and Interface Device Serial 9F1E fixed at the sample values 12345678 or
  S1F4PRO1 on every terminal. Now 9F35 = 14 (financial institution, unattended, online only) and
  9F40 = 8800F0F001 (cash and inquiry) in the chip config and every tap entry (Interac and MyDebit
  entries unchanged), and 9F1E = the last 8 characters of the terminal's factory serial, filled in
  when the kernel configs load so the card and the host see the same value. A kernel default 9F1E
  (zeros, 12345678, S1F4PRO1) is also replaced. Transaction Type 9C was already 01 (cash) or 31
  (balance inquiry) on chip. EMV-02.
- A tap balance inquiry sent Transaction Type 9C = 01 (cash) while the request said balance inquiry
  (DE3 31). It now sends 31, as chip does, and the tap config has a 31 entry for Visa, Mastercard,
  US Common Debit and Discover (copies of each brand's cash entry). EMV-03.

**Host / network**
- A CasHUB push that changed `host_address`, `host_port`, `terminal_id`, `processor` (or TLS or
  protocol) was saved but the running host service kept the old values until an app restart or
  Admin's Request New Working Key; the 2026-10-19 TID incident needed a restart per terminal. The
  push now rebuilds the host service when the host block changed, after any customer, register,
  host transaction, batch close, key download or reversal drain has finished and the terminal is
  back on the idle screen. The rebuild clears the old key and asks for a new one under the new
  terminal ID. A key reply that reaches the replaced service is never loaded, and its download
  stops retrying. HOST-16.
- A terminal without a key sent a new Type 88 on every 1.5 s check of the customer's wait screen
  (44 in 41 minutes on the bench); each one makes the MUX rotate the key. One shared back-off now
  holds every automatic key request: 15 s after a failure, doubling to 5 minutes, and 5 minutes at
  once when the host's reply carries no key at all (an unknown terminal ID), with a log line saying
  so. A key that arrives but fails to load on the terminal (TMK, decrypt) uses the normal wait. The wait screen asks once per customer; register refusals respect the same back-off; the
  start-up retry chain keeps retrying every 5 minutes at most, so a terminal still recovers on its
  own. Admin's Request New Working Key is not held back. A host settings change clears the wait.
  HOST-17.
- Wi-Fi bars come from the network's own signal strength, which needs no Location; Android 13
  hides the Wi-Fi details the icon used from apps when Location is off. NET-02.

**Admin / Other**
- Toasts replaced by the top message bar (38 messages). UI-01.
- An NPE on every card-detection start ("Error stopping LED") when the contactless idle pattern
  had never started, and two healthy-status lines logged at error level ("Thread is alive after
  500ms", "threadTxn.start() returned"), cleaned up.

### Known issues and deferred
- The transaction-start check still sleeps 500 ms on the screen thread (unchanged).
- Review minor, deferred: one CasHUB push that changes both the POS and the host settings while a
  register sale is in flight can, in a narrow window, start the POS connection twice (POS restart on
  the screen thread, host rebuild on its own thread).
- EMV-02: 9F40 bytes 2 to 5 (input, output, code table) are unchanged from the old chip value; if
  the processor supplies the exact profile of a correctly coded ATM, match it in a later release.
  Card brand certification impact of the terminal type change is to be confirmed with Castles.
- Other backlog items (POS-16, ACCT-01, TAP-04, TAP-06, SEC-02, LOG-01) are unchanged.

### Verification
- Unit tests (new): `AtmTerminalProfileTest` 8 and `ContactlessConfigAtmProfileTest` 1 (pin the
  shipped chip and tap configs and the 9F1E fill-in), `KeyRequestBackoffTest` 11, `ReadinessGatePolicyTest` 8, `HostReinitPolicyTest` 11,
  `SignalLevelsTest` 6. Full suite 892, 889 pass; the 3 failures are the known pre-existing ones
  (EmvTagEnhancerTest ×2, testProcessorConfigDns), unchanged from main.
- Independent code review: two important findings (rebuild during a key download, rebuild during a
  reversal drain) and three minors fixed with tests; one minor deferred (above).
- EMV-02 independent review: no high findings; one medium (kernel default 9F1E on Visa-family taps
  would not be replaced) and three minors (debug AID button wrote the old profile, serial
  characters unsafe in XML, repeated serial reads after a failure) fixed with tests. EMV-03 tests:
  `AtmTerminalProfileTest` (9C by type) and `ContactlessConfigAtmProfileTest` (every cash tap entry
  has an identical 31 entry). Full suite 896, 893 pass; the same 3 pre-existing failures.
- Bench EMV-02 (2026-12-15, debug build): chip balance inquiry, Visa tap balance inquiry and chip
  withdrawal APPROVED at the processor; all three sent 9F35 14, 9F40 8800F0F001, 9F1E = this
  terminal's serial, 9F39 05/07. The Visa tap balance inquiry sent 9C 01, which led to EMV-03.
- Bench EMV-03 (same day, rebuilt debug build): Visa tap balance inquiry 9C 31 APPROVED; Mastercard
  tap balance inquiry 9C 31 answered by the processor (issuer Do not honor, credit card); Visa tap
  withdrawal 9C 01 APPROVED after one incorrect-PIN (55) retry. All sent 9F35 14, 9F40 8800F0F001 and
  the real 9F1E. Scheduled batch close ran cleanly during the session.
- Not exercised on a terminal before release: CasHUB host or TID change without a restart (HOST-16),
  the no-key wait and request limits (HOST-17), the Wi-Fi icon with Location off (NET-02), the message
  bar on Admin (UI-01), Mastercard on chip, and the release-signed APK itself.
- Released from the working tree before it was committed. The commit has the same app code as the
  signed APK (SHA-256 33fd241d30d3c7edf1afe70b9b7c8f07ba83bd75df98ecd5f89c5c5a5bc0353f).

### Upgrade notes
- CasHUB plain-install push. No new CasHUB parameter.

---

## 6.2.29 · 2026-11-29 · no periodic Type 89 health check (HC-01) · base 6.2.28 · versionCode 91

### Highlights
The terminal no longer sends a Type 89 health check every 6 minutes. The EFX mux has no handler
for Type 89: it threw an exception on every one and closed the connection without a reply (about
240 a day per terminal, about 8,700 exceptions in 9.7 hours on the OR1 mux on 2026-11-28). Nothing
on the terminal used the result. Each one cost a fresh TLS connection, which matters on cellular
data. Everything else is exactly 6.2.28.

### What operators and customers will notice
- Nothing on screen. Withdrawals, balance inquiries, reversals, key downloads, batch close and the
  register path are unchanged.
- On the mux: the `ClientTask:247` "StringIndexOutOfBoundsException ... length 0" errors from these
  terminals stop once they run 6.2.29.

### Fixes
- **Host:** periodic Type 89 removed (HC-01). The mux answered none of them; the terminal only logged
  the result. Real ATMs on the same mux send an H0 status message instead, and our Type 85 already
  carries the status block in field 12. The background reversal retry schedule, which was started by
  the same setting, still starts.

### Verification
- See the 6.2.29 hand-off folder BUILD-INFO.txt.

### Upgrade notes
- CasHUB plain-install push, no new CasHUB parameter. The 6.2.28 notes (reversal records check
  before the push) apply if a terminal moves straight from 6.2.27 or older.

---

## 6.2.28 · 2026-11-25 · reversal safety (REV-03 to REV-08) and Network Configuration · base 6.2.27 · versionCode 90

### Highlights
**Reversal fix (read this first).** From 11/22 to 11/24 one field terminal re-sent a single reversal
every 15 minutes for 51 hours, and 15 other customers' withdrawals were reversed. Two things combined:

- The EFX switch acknowledges a reversal by echoing it with a blank response code. The app only
  accepted "00", so it read every acknowledgement as a failure and kept re-sending.
- The switch does not match a reversal to the original by the reference the terminal sends. It applies
  each one to the terminal's newest withdrawal, so every late re-send reversed whoever had just used it.

6.2.28 reads the acknowledgement correctly. It never sends a reversal once a newer transaction or a
batch close has gone out, and it stops retrying on its own after 3 rounds. Staff now see a large
banner in the middle of the screen while a transaction is being cancelled.

Also in this release: the Network Configuration screen (Ethernet status, one card for Wi-Fi and
Ethernet, buttons to the Android network settings).

### What operators and customers will notice
- **A centre banner during a cancellation, after a customer's transaction:**
  - Amber, "CANCELLING TRANSACTION / Please wait".
  - Then red, "TRANSACTION CANCELLED / This transaction did not go through / The customer was not
    charged."
  - Or red, "CANCELLATION NOT COMPLETED / CALL SUPPORT / The customer may have been charged."
  - Every banner shows the original amount and time. The red ones beep and stay until OK is pressed.
  - The banner also shows for Admin Retry or Process Reversals and for a register-initiated reversal.
  - Background retries and the start-up check stay silent.
- **New wording,** with no "TFI" and no phone number on screen:
  - The top banner says "A previous transaction could not be cancelled. CALL SUPPORT."
  - Or, at the safety stop, "OUT OF SERVICE. CALL SUPPORT."
  - The customer wait message is "Please wait. Processing a previous transaction."
- **Admin reversal list:** a record that can no longer be sent shows "Not sent: newer transaction" in
  red. Its Retry button is disabled; a Super Admin resolves it as before.
- **Safety stop:** two undelivered reversals (failed or not sent) still put the terminal out of service
  until resolved. One alone does not.
- **Register (POS):** a reversal request for a transaction that is no longer the last one sent is
  answered with `invalid_request`, "Reversal not sent: a newer transaction has completed".
- **Network Configuration:**
  - Ethernet icon in the status bar.
  - One Network Configuration card with live IP, DNS and MAC.
  - Buttons open the Android Wi-Fi and Ethernet settings.

### Fixes
**Host / reversal**
- **Acknowledgement misread.** Every reversal acknowledgement from the EFX switch was treated as a
  failure and the reversal was re-sent. A reply with the reversal echoed and a blank or "00" code is now
  accepted; any other code is a rejection. REV-08.
- **Late reversals.** A reversal could be sent after newer transactions and land on another customer's
  withdrawal. Now a reversal goes out only while its own transaction is the last one sent to the host
  (remembered across restarts). Older records become "not sent" the moment a newer transaction or a
  batch close goes out. If nothing is remembered yet (first start after the update), old records are
  not sent. REV-04.
- **No retry limit.** Retrying had no limit. The 15-minute tick, network recovery and start-up now get
  3 rounds in total per reversal, then stop; Admin Retry still works. A clear rejection from the host is
  not retried on its own. REV-05.
- **Safety stop.** It now counts failed and not-sent reversals together, so the new rule cannot
  silently switch it off. REV-06.
- **A reversal could break a withdrawal in flight.** The withdrawal's connection was opened before
  the reversal lock was taken, so a reversal sent at the same instant on the shared connection could
  break the withdrawal after it was marked sent. The terminal would then reverse a withdrawal the switch
  never received, and the switch applies that to the previous customer. Connect, mark and send now
  happen under one lock. REV-04.
- **Crash during a transaction.** A crash between sending a withdrawal and its reply left a record that
  was never handled. At start-up it is now sent as a timeout reversal if it was the last transaction
  sent, otherwise marked not sent. REV-04.

**Admin / Other**
- The Network Configuration card (see above).

### Security / PCI
- The reversal request log no longer includes the EMV field (F9). The reply's fields (no card data)
  are logged at INFO so the next problem is visible. REV-07.

### Known issues and deferred
- **The "+1" case.** A withdrawal lost on the way to the host is still reversed by the terminal, which
  cannot tell "never arrived" from "reply lost". The processor's MUX then applies that reversal to the
  previous withdrawal. Only the MUX can refuse it; a guard there is being designed with the MUX team.
- **Matching reference.** Putting the host's own reference in the reversal, so the switch can match it
  exactly, waits for EFX (6.2.29 candidate).
- **Paper-out wording.** The paper-out notices still contain dashes (outside this release's reversal
  wording scope).

### Verification
- **Unit tests (new):**
  - `ReversalReplyAcceptanceTest` 10, including the exact 29-byte switch reply from the 11/25 bench test.
  - `ReversalSendGuardTest` 9.
  - `AtmTransactionManagerReversalGuardTest` 8, including an incident replay: a reversal for seq 70
    after seq 71 went out writes nothing.
  - `ReversalStaleRecordTest` 3, `ReversalRetryPolicyTest` 13, `ReversalBannerPolicyTest` 7.
  - Plus `ReversalGatePolicyTest` and `ReversalProgressTest` additions.
- **Full suite:** passes apart from the 3 failures already on main (`EmvTagEnhancerTest` ×2,
  `testProcessorConfigDns`).
- **Bench, 11/25, before the fix:** a forced reversal on the live EFX bench confirmed the switch's
  blank-code acknowledgement and that the processor applied it once.
- **Bench, 11/25, the 6.2.28 build:** a forced reversal of an approved $10 withdrawal, live on EFX.
  - The banner went amber, then "TRANSACTION CANCELLED".
  - One Type 86 was sent. The reply `F2="86" F3="0004" F4=""` named our sequence and was accepted at
    the first attempt; the record cleared.
  - The processor shows exactly one reversal.
  - The request log no longer contains the EMV field.

### Upgrade notes
- Plain-install CasHUB push, as usual. No new CasHUB parameter.
- **Reversals stored before the update. Check the fleet before the push.**
  - On first start, 6.2.28 has no record of the last transaction sent, so every reversal already
    stored becomes "Not sent: newer transaction" and is never sent.
  - One such record keeps the terminal in service, with the top banner.
  - **Two or more records put the terminal OUT OF SERVICE at first start**, until a Super Admin
    resolves them after checking with the processor. This also covers one failed record plus one
    still waiting.
  - Before pushing, list the terminals that hold reversal records (Admin, or the MyView reversal
    alert) and resolve or plan for them, so no merchant is surprised by an outage.

---

## 6.2.27 · 2026-11-10 · automatic batch close at a set time (BATCH-01) · base 6.2.26 · versionCode 89

### Highlights
Vendors asked to have the terminal close its batch on its own at a time they choose. 6.2.27 adds the
CasHUB parameter `auto_batch_time` (`HH:mm` in the terminal's local time, or `off`). Once a day at that
time, when the terminal is free, it sends Host Totals with reset to the processor, closes its own batch
and always prints an AUTO BATCH CLOSE REPORT. Terminals without the parameter behave exactly as 6.2.26.

### What operators and customers will notice
- With `auto_batch_time` set, a slip headed "AUTO BATCH CLOSE REPORT" prints at the set time, ending
  "BATCH CLOSED (AUTOMATIC)". It prints even when `receipt_printing` is off.
- If the processor cannot be reached after 3 tries 5 minutes apart, the batch is still closed on the
  terminal and the slip says "HOST TOTALS NOT RESET": run Host Totals to check the processor side.
- An empty batch (no approved or declined transaction) is skipped: no slip, nothing sent.
- A customer who arrives during the close (a few seconds) sees "Terminal starting up, please wait";
  a register sale in that moment gets `host_unreachable` and can retry.
- Detail Report now asks "Current batch" or "Last closed batch", and a closed batch shows whether it
  was auto-closed and the processor totals at close.
- The Admin fee card shows the auto-close setting and the last result (for example
  "11/10 20:40 closed batch 001, printed").

### Fixes and features
- **Admin / Host:** new `auto_batch_time` parameter and automatic close. Once per scheduled day; a close
  missed because the terminal was busy or off happens at the next free moment and counts for that day;
  several missed days close once. The first time a time is set it never closes straight away: it waits
  for the next scheduled time. It never fires while the terminal's time zone is GMT/UTC. BATCH-01.
- **Host:** during the close no transaction, reversal or key download uses the processor connection.
- **Other:** the manual Close Batch slip is unchanged (now built by the same slip code, checked
  byte-for-byte by a test).

### Known issues and deferred
- A register `settlement` with reset still does not close the terminal's own batch (BATCH-02).
- The portal does not receive a batch-close summary; a nightly cut in MyView is portal work.
- Review minors deferred: a second Host Totals if the host service is rebuilt mid-close; manual Close
  Batch and register settlement do not check the auto-close claim; concurrent slip printing.

### Verification
- Unit: `AutoBatchTimeTest` 7, `KmsConfigStoreAutoBatchTest` 5, `AutoBatchPolicyTest` 16,
  `BatchCloseTest` 5, `BatchCloseSlipTest` 5, `AutoBatchResultTest` 6, `KeyDownloadYieldTest` 3,
  `DetailReportTest` +5, `PosReadinessTest` +2. Suite: see the build info.
- Bench S1F4 PRO (release-signed build of this code as versionCode 88, Wi-Fi, EFX), 2026-11-10: batches
  database upgraded 3 to 4 with existing data; `auto_batch_time=20:40` set through the provisioning app,
  applied 20:36:56, armed for that day; at 20:40:46 Host Totals with reset answered on the first try,
  batch 1 closed and batch 2 opened, slip printed 20:40:50; slip, Detail Report and Admin card checked
  by the owner.
- Not exercised on a terminal: the processor-unreachable path, an empty-batch skip, a close held off by
  a customer or register sale, a missed day.

### Upgrade notes
- CasHUB plain-install push. The batches table upgrades in place on first start (no data lost).
- New parameter `auto_batch_time`, handed off to the provisioning app (`CHANGES-6.2.26-6.2.27.md`).
  Set it at terminal or merchant scope with the terminal's `time_zone`; the provisioning app refuses it
  with a UTC zone. The install completes at the terminal's next reboot.

---

## 6.2.26 · 2026-11-04 · the working key is renewed before it runs out (KEY-01, KEY-02, KEY-03, HOST-05) · base 6.2.25 · versionCode 88

### Highlights
Terminals were refusing register sales with `key_not_loaded`, and walk-up customers were getting a 76
(key sync) decline. The cause was the same in both: the terminal treats a working key as good for
4 hours, and nothing renewed it in that time. 6.2.26 renews the key on its own while the terminal is
idle, in the last 15 minutes before it runs out. A register sale that does find no key now starts the
download itself and tells the register to retry in a few minutes. No parameter changes, no proxy change.

### What operators and customers will notice
- Fewer 76 declines and `key_not_loaded` refusals; a terminal left idle overnight has a good key in the
  morning.
- A customer who arrives while a key download is running sees "Terminal starting up, please wait" until it
  finishes (usually seconds; a minute or two on a busy processor link) instead of being declined.
- The register's `key_not_loaded` message now reads "...; key download started, retry in a few minutes".

### Fixes
- **Host:** the 4-hour working key was never renewed while the terminal was up, so after 4 hours the
  next transaction needed a fresh key and a walk-up could decline with 76. An idle key watch (checked
  every minute) now renews the key in its last 15 minutes, only when the terminal is on the idle or main
  menu screen with no transaction, reversal or download running, and at most every 5 minutes after a
  try. KEY-02.
- **POS:** a register sale was refused with `key_not_loaded` once the 4-hour clock ran out, and nothing
  fetched a new key, so a register-only terminal refused every sale until a walk-up or a restart. The
  register now uses the same key test as a walk-up, and a refusal for the key starts a download. KEY-01.
- **Host:** a transaction could be sent while a key download was using the processor connection.
  Walk-up and register both wait for any key download (startup, key watch, 76 re-key), and the
  reversal sender holds off until it finishes. KEY-03.
- **Host:** the re-key after a 76 decline ran outside the key-download lock and could end the
  customer's transaction screen early. It now goes through the normal locked download. HOST-05.

### Known issues and deferred
- A key download still changes the key on the processor side every time; the MUX key-exchange redesign
  stays deferred.
- No new log line or counter for renewals in MyView; the terminal's own log shows each one.

### Verification
- Unit: `PosReadinessTest` 8, `KeyRenewalPolicyTest` 9, `GlobalDefRestingPageTest` 2,
  `PosTransactionExecutorTest` +2. Suite: see the build info.
- Bench S1F4 PRO (release-signed build of this code as versionCode 87, Wi-Fi, EFX), 2026-11-03 11:14 to
  2026-11-04 08:05: startup key download; tap balance inquiry approved with no 76; the key watch renewed
  the key five times (14:59, 18:44, 22:29, 02:14, 05:59), each loaded on the first try in about 1.5 s;
  after Castles' 03:36 daily reboot the app kept its still-valid key and skipped a download; no app crash.
- Not exercised on a terminal: a register sale refused for the key (POS mode off on the bench), a
  renewal on a busy processor link, a renewal held off while a customer is mid-transaction.

### Upgrade notes
- CasHUB plain-install push. No new parameter, so no provisioning hand-off. The install completes at
  the terminal's next reboot.

---

## 6.2.25 · 2026-11-03 · results sent into a silently cut connection are sent again (POS-20) · base 6.2.24 · versionCode 87

### Highlights
The proxy's new connection logging showed how the store unit drops: its network cuts the connection
silently every 2 minutes, with no close message to either side. A result the terminal sent into a
connection that was already cut counted as delivered in 6.2.24, so it was not sent again and the clerk
was not warned. 6.2.25 keeps every result for 60 s after it goes out and sends it again if the
connection drops in that time. No parameter changes, no proxy change.

Includes everything in 6.2.24 (POS-17, POS-18, POS-19, ADM-11), which was in the field for only a
few minutes; 6.2.25 replaces it. Combined notes: RELEASE-NOTES-6.2.25.txt in the hand-off folder.

### What operators and customers will notice
- Nothing new on screen. The amber "The register may not have received this result" notice now also
  appears when a result that had gone out is sent again more than 10 s after a drop.

### Fixes
- **POS:** a result sent just before a silent cut was lost. Every final sale and balance-inquiry result
  is now watched for 60 s (kept in a file, so an app restart counts as a drop); a drop in that window
  sends it again after the reconnect, the same way as a result that could not be sent (6.2.24). The
  proxy ignores a duplicate for a finished transaction and records a late one. POS-20.

### Known issues and deferred
- The store unit's 2-minute cuts are still being investigated on site (placement and Wi-Fi network).
- Drop counts are not in the journal or the MyView push yet.

### Verification
- Unit: `PosResultOutboxTest` 21 (10 new), `PosRegisterDeliveryTest` 14 (3 new),
  `PosTransactionExecutorDeliveryTest` 11 (2 new). Suite: see the build info.
- Proxy side: the proxy team confirmed against live prod-34 that a duplicate response for a finalized
  flow is a no-op and a late one is recorded with no time limit.
- Not exercised on a terminal.

### Upgrade notes
- CasHUB plain-install push. No new parameter, so no provisioning hand-off.

---

## 6.2.24 — 2026-11-02 · register results survive a dropped connection (POS-17, POS-18, POS-19, ADM-11) · base 6.2.23 · versionCode 86

### Highlights
On 2026-11-02 a register sale was approved while the terminal's connection to the POS proxy dropped
and came back. The approval reached the proxy a few seconds after it had already told the register
"terminal disconnected", so the clerk saw an error and the customer was charged. 6.2.24 is the
terminal half of the fix; the proxy release that waits 15 s across a reconnect is the other half and
must be live first. No parameter changes.

### What operators and customers will notice
- When the register may not have received a result, the approval or decline screen shows an amber
  notice: "The register may not have received this result. This sale is APPROVED (Ref # ...). Do not
  run it again. Record it on the register as approved." (or "NOT approved. The card was not charged.")
  The screen then stays 60 s. It shows when the result could not be sent, or was sent more than 10 s
  after a drop. Walk-up transactions never show it.
- Admin > POS: a second line, "Drops: N today, M since start · last MM/dd HH:mm:ss after S s (reason)".
  Counts restart with the app.
- Admin > Network: "Wi-Fi signal: -70 dBm (fair) · 5 GHz · channel 36" under "In use: WiFi".

### Fixes
- **POS:** a result produced while the proxy link was down was sent once, failed, and was lost; the
  register timed out. It is now kept (in a file, so an app restart does not lose it) and sent again
  after each reconnect, same `flow_id`, marked `"redelivery": true` with `original_timestamp`; at
  most 3 sends within 10 minutes. POS-19.
- **POS:** nothing on the terminal showed that its proxy link kept dropping (the incident unit dropped
  about 1000 times a day). The terminal now counts drops and records the close code; deliberate
  closes tell the proxy why (code 1000 with a reason). POS-18.
- **POS:** the clerk could not tell that the register had the wrong answer. POS-17 (notice above).
- **Admin:** no Wi-Fi signal or band on the Network card. ADM-11.

### Known issues and deferred
- Depends on the proxy release with reconnect grace (built and replayed by the proxy team
  2026-11-02, deploy in the owner's next off-hours window). Before it, the proxy discards a late
  reply and the 10 s rule under-warns: install 6.2.24 after the proxy release.
- The proxy does not acknowledge responses, so a redelivered result is sent once per reconnect
  rather than until confirmed. A response ack is a candidate for a later proxy release; the terminal
  already clears its outbox on an `event_ack` for the flow.
- Drop counts are not in the journal or the MyView push yet (needs a journal schema change).
- The field unit whose Wi-Fi link drops on 60 s multiples is still being investigated on site.

### Verification
- Unit: `PosLinkStatsTest` 8, `PosRegisterDeliveryTest` 11, `PosResultOutboxTest` 11,
  `PosTransactionExecutorDeliveryTest` 9, `WifiDetailsTest` 4. Suite: see the build info.
- Proxy side: the proxy team replayed the incident against their built image with this release's
  redelivery envelope (12/12 checks; a response on the next connection inside the grace returned 200
  approved to the POS caller).
- Bench (2026-11-02): the release-signed APK installed over 6.2.23 as an update (journal, keys,
  settings kept); the app starts and shows Ver.6.2.24, no crash. The bench unit has POS mode off and
  runs on LTE, so none of the new screens or the outbox were exercised there.
- Not exercised yet: the notice on screen, the Admin POS and Wi-Fi lines, and the outbox across a
  real drop and an app restart.

### Upgrade notes
- CasHUB plain-install push, after the proxy release is deployed. No new parameter, so no
  provisioning hand-off.

---

## 6.2.23 — 2026-10-30 · the amount screen starts empty for every customer (AMT-05) · base 6.2.22 · versionCode 85

### Highlights
Since 6.2.20, after a transaction reached the receipt screen (approved or declined), the next customer
found the previous customer's amount already typed on the Enter Amount screen. They could press
Continue on it without typing. 6.2.23 clears the amount every time the screen opens. No parameter
changes.

### What operators and customers will notice
- Enter Amount always opens at $0.00, after Done, after New Transaction and after a cancel.

### Fixes
- **Transaction:** last customer's amount shown on the next Enter Amount screen. The screen's reset
  ran while the screen was detached by the page swiper, so it was skipped, and the screen rebuilt
  itself from the stored amount. The typed amount and its preset flag now live in
  `AmountEntrySession`, which `MainActivity.navigateToPage` starts fresh on every showing; a rebuilt
  screen also starts empty. Exposure: 6.2.20 to 6.2.22 (AMT-04 made the stored amount visible).
  AMT-05.

### Verification
- Unit: `AmountEntrySessionTest` 6 (a showing clears the amount and the preset flag; typing after a
  preset starts from the cents). Suite 643 run, 640 pass; the 3 failures are the pre-existing ones
  (EmvTagEnhancerTest x2, HyosungProtocolTest testProcessorConfigDns).
- Bench 2026-10-30 (debug 6.2.23): bug first reproduced on 6.2.22 ($10.00 left after a declined tap,
  Done). On 6.2.23, with the debug receipt preview: typed $12.34, receipt, Done, Withdrawal: $0.00;
  preset $20, receipt, New Transaction: $0.00. Not exercised: a real card transaction on 6.2.23.

### Upgrade notes
- CasHUB plain-install push. No configuration change; no new parameter, so no provisioning hand-off.

---

## 6.2.22 — 2026-10-29 · tips round to the nickel or the dollar so the Tender Amount has no pennies (TIP-03) · base 6.2.21 · versionCode 84

### Highlights
Pennies are no longer made. On the approval screen the clerk keys the Tender Amount into the POS, and
the tender is the withdrawal (whole tens) minus the tip, so a 15% tip of $8.03 gave a $61.97 tender. A
new CasHUB parameter, `tip_rounding`, rounds every tip to the nickel or the dollar, so the tender never
has pennies. Absent or `none` keeps the old behaviour.

### What operators and customers will notice
- With `tip_rounding = nickel` the tip buttons show tips rounded half-up to 5¢ (15% of $53.50 = $8.05);
  with `dollar` to whole dollars ($8.00). A tip that would round to nothing becomes 5¢ or $1.
- The custom-tip box says "rounds to nearest 5¢" (or $1). A typed tip the rounding changed is shown
  before the customer goes on: "Your tip of $3.03 rounds to $3.05 (nearest 5¢). Continue?"
- A dollar tip preset the rounding moves shows the amount charged on its button (`$2.50` reads `$3`
  under dollar rounding).
- The sale is used as typed. If staff key $53.47, the tender is still on a nickel and Change Due keeps
  the odd pennies (partner confirmed 2026-10-29: staff are expected to key sales in nickels).
- Admin fee card: `Tips: on (10%, 15%, 20%; nearest 5¢)`.

Worked example (partner's): sale $53.50, 15% tip, $70 withdrawal.

| `tip_rounding` | Tip | Change Due | Tender |
|---|---|---|---|
| `none` | $8.03 | $8.47 | $61.97 |
| `nickel` | $8.05 | $8.45 | $61.95 |
| `dollar` | $8.00 | $8.50 | $62.00 |

### Fixes
**Transaction** · Tender Amount could carry pennies the customer cannot be paid; tips now round by
`tip_rounding` (TIP-03).

### Known issues and deferred
- Withdrawal rounding is unchanged: a typed amount rounds up to the configured minimum (AMT-01, since
  6.2.8), so set `min_amount` in whole $10s ($10 gives $10 steps, $20 gives $20 steps). A field report
  on 2026-10-28 ($37 / $54 / $32 dispensed as typed) cleared after the terminal rebooted onto the
  current version; no code change.
- TAP-04 (remaining Castles sample values in the contactless configuration) and TAP-06 (reader-error
  retry on the card screen) are still open.

### Verification
- Unit suite (`testMkskDebugUnitTest`): 637 tests, 634 pass; the 3 failures (EmvTagEnhancerTest x2,
  HyosungProtocolTest.testProcessorConfigDns) are pre-existing. New: `TipRoundingTest` 7,
  `TipQuoteRoundingTest` 10, `KmsConfigStoreTipRoundingTest` 4.
- Bench S1F4 PRO, 2026-10-29, debug build of this tree, EFX: `tip_rounding = nickel` delivered by the
  provisioning app's CasHUB sync (log `tipRounding=nickel`); tapped $1.11 sale, 10% tip shown and
  charged as $0.10 (unrounded would be $0.11), withdrawal $10.00, fee $1.00, kernel "go online", EFX
  approved 00, journaled and pushed.
- Not exercised on the bench: the custom-tip rounding dialog, `dollar` mode, a register (POS) sale with
  a tip, the release-signed APK itself.

### Upgrade notes
CasHUB plain-install push. Nothing needs to be set: `tip_rounding` is optional and absent means `none`.
To turn it on, set it in the provisioning app (catalogue entry from the hand-off
`reference/terminal-app/CHANGES-6.2.21-6.2.22.md`) on the terminal or merchant and Sync. Clearing the
value does not switch a terminal back: push `none`. Terminals on 6.2.21 or older ignore the key.

---

## 6.2.21 — 2026-10-27 · a tap the card settled offline printed an APPROVED slip the processor never saw (TAP-03) · every contactless brand forced online in the kernel configuration · reader errors in plain words (TAP-05) · `receipt_printing` CasHUB parameter (RCPT-04) · base 6.2.20 · versionCode 83

Field report 2026-10-27: "when tap is declined the receipt says approved." A contactless kernel can
end a tap three ways: the card approves it offline, the card declines it offline, or go online. The
app only contacted the processor for "go online"; the other two fell through, and the receipt counted
any EMV approval as success. So a small tap that the card settled offline (under the brand's floor
limit in the Castles sample configuration we shipped: Visa $27, Discover $150, Amex $20, JCB $27,
UnionPay $20) printed STATUS: APPROVED with no auth code and no reference number, the merchant handed
out the cash, and the cardholder was never charged. The journal filed the row as CANCELLED because
there was no host code, so it never reached the Reprint picker or MyView. Inserted chip cards were
never affected (the contact floor limit is forced to zero in ATM mode); Mastercard and US Common
Debit taps were not either (their contactless floors were already zero, Mastercard since 6.2.17).
Exposed since 6.2.12, when taps first reached the host.

### Highlights

Three independent fixes so that no single one has to hold: the kernel configuration now asks every
brand for an online cryptogram with a zero floor limit; a tap the kernel does not send online ends at
the terminal as a DECLINE with a reason, never as an approval; and "approved" on the slip, the screen
and the journal row now means one thing only, that the host said so. New optional parameter
`receipt_printing` turns the automatic slip off for merchants who do not want paper receipts.

### What operators and customers will notice

- A tap the card tries to settle offline ends with **"Tap not sent to bank - please insert card"**
  on the screen and on the slip (STATUS: DECLINED, code `CL_OFFLINE`); a card that declines the tap
  itself shows "Card declined the tap - please insert card" (`CL_DECLINED`). The inserted chip always
  goes online. With the configuration change this should no longer happen on US cards; if it does,
  the card refused the online request and the customer should insert it.
- Taps of $30 and over on Visa, $40 on Amex and $300 on Discover no longer get the "no card"
  `A00000E8` refusal: the contactless transaction limits are raised to the value the Mastercard group
  already had (999999.99), so the withdrawal limits in CasHUB are the only limits.
- Transaction History and MyView show these taps as DECLINED rows with the card's last four, where
  they used to be invisible CANCELLED rows. **To tell whether a field terminal was hit before this
  release:** Admin ▸ Transaction History ▸ CANCELLED rows that carry a card last four and an amount
  (a real cancel never has a card).
- A tap the reader could not complete now says why in plain words on the screen and the slip, with
  the kernel code kept in the journal and MyView: "More than one card detected - present one card"
  (a wallet with two tap cards, seen on the bench 2026-10-27), "No card read - try again or insert
  card", "Card not read - try again or insert card", "Amount over the tap limit - please insert card",
  "See your phone, then tap again". Before this the slip read "Contactless read error - 0xA00000F3",
  which stores took for a bank decline. The transaction still ends; a retry on the card screen is
  TAP-06, planned for 6.2.22.
- `receipt_printing=false`: nothing prints after a transaction and the Print Receipt button is
  hidden; the receipt screen is the record (30 s, 60 s with a tender). Reprint Receipt (ellipsis and
  Admin), the Detail Report and Host Totals still print on request. The out-of-paper banner and the
  paper status sent to the host are unchanged on purpose (owner, 2026-10-27: merchants still need
  paper for the reports). Admin card shows `Receipt: on/off` next to Tips and Swipe.

### Fixes

**Transaction**
- A contactless tap that the kernel settled offline (approved or declined) was never sent to the
  processor and still printed STATUS: APPROVED; the journal row was CANCELLED. Now decided before the
  PIN prompt: only the kernel's "online" verdict reaches the host, anything else is a terminal decline
  with a reason, journaled as DECLINED and pushed. `TapOutcome` (pure Java), `MainActivity`
  contactless path. `TAP-03`
- The receipt's success test accepted the EMV result code (0x0002, and 0x0004 "go online" commented
  as "approved, alternative code") as an approval. The slip, the screen and the tender summary now use
  the journal's rule: approved means the host answered approved. `Fragment_page_receipt`,
  `JournalOutcome.approved()`. `TAP-03`

- A contactless reader error (`performTransactionEx` or `analyzeTransactionEx` failing) printed the
  kernel's hex code as the reason. `TapReadError` (pure Java) maps the CtEMVCL return codes to
  customer wording; the code stays in `atmResponseCode` for the journal, the history card, the
  reprint and the MyView push. `TAP-05`

**Contactless kernel configuration** (`app/src/main/assets/emvcl_config.xml`, certification-sensitive,
tell EFX and Castles) · every transaction-type group of each brand, Mastercard already correct:

| Brand (kernel) | Online cryptogram required (TTQ byte 2 bit 8) | Reader floor limit | Contactless transaction limit |
|---|---|---|---|
| Visa, A00000037900 (K03) | was clear, now set | DF02 $27.00 and program floors $10.01 to $30.01, 9F1B $20.04 → 0 | DF00 $30.00 → 999999.99 |
| US Common Debit (K03) | was clear, now set | DF02 already 0; 9F1B $10.00 → 0 | already 999999.99 |
| JCB (K05) | was clear, now set | DF02 $27.00, program floors, 9F1B $20.04 → 0 | DF00 $30.00 → 999999.99 |
| Discover, Discover US Debit (K06) | was clear, now set | DFAF35 $150.00 → 0 | DFAF34 $300.00 → 999999.99 |
| UnionPay (K07) | was clear, now set | DF02 $20.00, 9F1B $50.00 → 0 | DF00 $30.00 → 999999.99 |
| Amex (K04) | no TTQ | DF52 $20.00 → 0 | DF50 $40.00 → 999999.99 |
| Mastercard (K02) | no TTQ; terminal type 14 online-only, TAC-Online floor bit | DF8123 already 0 | already 999999.99 |

Pinned by `ContactlessConfigOnlineOnlyTest`, which parses the shipped file and fails if any brand's
floor is not zero, its online-cryptogram bit is clear or its limit is below $5,000. The Interac and
MyDebit groups (kernel 00, not accepted by US networks) are left as Castles shipped them.

**Admin**
- New CasHUB key `receipt_printing` (default on), applied like `swipe_enabled`: `GlobalPara`,
  `AtmSettingsManager`, `KmsConfigStore` backup and restore, `CasHubParams`, Admin card. `RCPT-04`

### Security / PCI

- An ATM never approves without the processor. Before this release a tap could put cash in a
  customer's hand on the card's own say-so, with no authorisation and no charge: a loss for the
  merchant on every such tap, and an opening for anyone with a card that approves offline. Closed
  three ways (configuration, terminal guard, host-only approval rule).
- The kernel configuration is part of the certified EMV setup. The changes are limited to the online
  decision and the contactless limits; nothing else in the file moved. See TAP-04 for the sample
  values that remain.

### Known issues and deferred

- `TAP-04`: other Castles sample values still in the contactless configuration, not changed here to
  keep the certified change to what the bug needed: Amex group country 0620 and currency 0978 (EUR),
  UnionPay 0156/0156, Visa terminal type 9F35 = 00, US Common Debit TTQ without online PIN support.
  Raise with EFX and Castles together with the TAP-03 change.
- `TAP-06`: a reader error (two cards, no card, phone wallet) still ends the transaction; the customer
  re-enters the amount. A bounded retry on the card screen, steering to insert after the second
  failure, follows the swipe retry pattern and needs its own bench pass with a wallet, a phone and a
  bare card. Planned for 6.2.22.
- BATCH-01 automatic batch close, HOST-16/17 host re-init after a CasHUB host change, Super PIN
  always-on decision: unchanged.

### Verification

- Unit: 616 tests, 613 pass, 3 pre-existing failures (`EmvTagEnhancerTest` ×2,
  `HyosungProtocolTest.testProcessorConfigDns`). New: `TapOutcomeTest` (7), `TapReadErrorTest` (8),
  `ContactlessConfigOnlineOnlyTest` (4, fails on the 6.2.20 file), `KmsConfigStoreReceiptPrintingTest`
  (5), `JournalOutcomeTest` +1.
- Bench (S1F4 PRO, MKSK debug build of this tree over 6.2.20, EFX, 2026-10-27): the new kernel
  configuration loaded at app start; a tapped balance inquiry and a tapped $10 withdrawal (owner's
  card) both came back from the kernel as "go online", reached EFX and were approved, journaled and
  shown on the receipt screen; with `receipt_printing` off (debug hook) the approved withdrawal showed
  the receipt screen with no Print button and printed nothing, then Reprint Receipt printed a duplicate;
  with it back on the Print button returned. A wallet with two tap cards ended the tap at the reader
  with code A00000F3, journaled as DECLINED (this build adds the wording). Staged approved and declined
  screens (adb preview) confirmed the host-only rule: approved shows auth and reference, declined shows
  the reason box. Not exercised: an offline-approving card (none on the bench; the configuration and the
  guard are unit-tested), Mastercard tap on this build, the release-signed APK itself on a terminal.
- Driving the bench over adb: do not send the Back key; it finishes the kiosk activity and the terminal's
  renderer deadlocked twice (ANR, bugreport kept), which needed a reboot. Not a customer path.

### Upgrade notes

CasHUB plain-install push. The kernel configuration is loaded when the app starts, which the install
does. No database change. One new optional CasHUB parameter:

| Key | Default | Effect |
|---|---|---|
| `receipt_printing` | `true` | `true`/`false`/`1`/`0`. Off: no slip is printed after a transaction and the Print Receipt button is hidden; the screen is the record. Reprint Receipt, the Detail Report and Host Totals still print. Out-of-paper detection unchanged. Shown as `Receipt: on/off` on the Admin card. |

---

## 6.2.20 — 2026-10-22 · Tender Amount and Change Due on the approval screen for unintegrated stores (TNDR-01) · amount typed from the cents, presets as shortcuts (AMT-04) · suggested tips set from CasHUB (TIP-02) · a decline always prints its reason (RCPT-03, HOST-15) · IMEI on the Admin Network card (ADM-10) · base 6.2.19 · versionCode 82

Partner feedback after the Jushi go-live call (2026-10-21). A store that is not integrated with its
POS and has tips on keys a "tender" into the register after each sale: the original sale plus the
change the customer takes away, the tip excluded. The register expected the sale, sees the tender,
and asks for exactly that change; the tip stays with the staff instead of going back to the customer
as change. Until now the approval screen showed only the ATM figures, so the clerk had to work the
tender out by hand. Their staff also type exact, unrounded amounts for every sale, and typing the
decimal point on the custom-amount dialog, or picking a preset by mistake, caused errors.

Three changes, all on screens that already existed. Nothing printed changes: the customer's slip is
still the ATM receipt (owner decision 2026-10-22). One amount screen serves every merchant; a merchant
without tips simply never sees the tip screen.

### What operators and customers will notice

- **The amount screen opens on entry.** A large $0.00 with a keypad under it; digits fill from the
  cents, the way the Ingenico terminals the partner's merchants know do it, so 2, 1, 3, 5, 2 reads
  $0.02, $0.21, $2.13, $21.35, $213.52 and no decimal point is ever typed. Backspace drops the last
  digit, Clear starts over. The presets ($10 to $200) are a row of small chips under the keypad that
  drop their amount into the same field; a mis-tapped chip followed by typing starts a fresh amount.
  Continue works the same from either path. Check Balance, Cancel and Continue are where they were.
  The custom-amount dialog is gone.
- **Nothing rounds on that screen.** The field holds what was typed, the sale. With tips off a line
  under the amount shows live what it becomes: `Withdrawal $60.00  ·  Fee $3.50  ·  Total $63.50`,
  so the step rounding is visible before Continue without a toast. With tips on that line stays
  blank: the tip screen shows the sale, and the card screen shows the withdrawal, fee and total after
  the tip, as before. A preset untouched is still charged exactly as its chip says.
- **The approval screen shows the merchant block** for an approved walk-up whose amount came with a
  tip or produced change: Sale, Tip and Sale + Tip above the ATM rows, then Withdrawal Amount, Service
  Fee and Total Charged as before, then **Tender Amount** and **Change Due**. The partner's example:
  sale $53.50, tip $5.00, withdrawal $60.00, fee $3.50, total $63.50, change due $1.50, tender $55.00.
  With no tip the Tip and Sale + Tip rows are left out. The screen stays 60 seconds instead of 30
  while the block is shown; Done still ends it at once. A plain preset withdrawal, a declined
  transaction, a balance inquiry and a POS-integrated sale show the same rows as before. The screen's
  header is more compact (smaller check mark and title, shorter buttons) so the whole card fits
  above the buttons with the new rows; should it ever not fit, the card scrolls instead of sliding
  under them (the first bench approval on 2026-10-22 had the buttons covering the card's last rows).
- **Reprint Receipt's picker** shows the same two figures on its second line for those rows
  (`APPROVED · Tender $55.00 · Change $1.50`), so a clerk who turned to the register and lost the
  number can look it up from the ellipsis without a PIN. The duplicate slip itself is unchanged.
- **A declined slip always says why.** When the processor sends a decline with no message, the
  slip and the screen now show the code's description instead of a blank `Reason:` line (found on
  the bench with a 76 on 2026-10-22). A 76 reads `PIN key sync`, which is what it is: the first PIN
  after the session key has aged out, re-synced by the app at once; it used to read "Invalid
  account". Unknown codes read `Declined (code NN)`.
- **Admin ▸ Network shows the terminal's IMEI** (`IMEI: 490154203237518` style, 15 digits as on the
  device label), with or without a SIM, so SIM orders and carrier tickets no longer need a cable or the
  box. A unit without a modem reads `IMEI: not available`.
- **The three suggested tips come from CasHUB.** New key `tip_presets`: three percentages
  (`10,15,20`, the default, or `5,10,20`, `15,18,20`) or three dollar amounts (`$1,$5,$10`, cents
  allowed as `$2.50`). The tip screen labels the buttons accordingly, No Tip and Custom Amount stay,
  and the withdrawal-limit greying works per option as before. Admin ▸ fee card reads
  `Tips: on (10%, 15%, 20%)` so support can see what is live without a cable.

### Fixes

**Amount screen** · Exact amounts needed a dialog and a typed decimal point; presets led the screen
(`AMT-04`). `CentsEntry` (pure Java: the digit-shift entry, backspace, clear, preset fill, six-digit
cap) and `EntryPreview` (the live line, blank with tips on, never throws) drive the rewritten
`Fragment_page_amount_selection` and its layout; two button styles in `styles.xml`. Physical digit,
backspace and enter keys are accepted when the terminal delivers them as key events.

**Approval screen** · No tender figure for unintegrated stores (`TNDR-01`). `TenderSummary` (pure
Java: sale + tip, change due, tender, and the rule for when the block shows, from a breakdown or a
journal row) feeds `Fragment_page_receipt` and its layout (rows hidden unless they apply) and
`ReceiptReprint.pickerLine2`. `GlobalPara.atmRegisterSale`, set by `pos/PosTransactionExecutor` and
cleared with the transaction state, tells a register sale from a walk-up; the clerk id alone is
optional on the wire.

**Tips** · Suggested percentages were fixed at 10, 15, 20 (`TIP-02`). `TipPresets` (pure Java:
parse, labels, tip per option, Admin and parameter forms); `TipQuote` builds its options from the
presets and each option carries its `label`; `KmsConfigStore` applies `tip_presets` like the other
keys (invalid value logged with the reason, previous value kept) and carries it in the KMS-II
backup; `GlobalPara.atmTipPresets`; the tip screen, the amount screen and the POS gateway pass the
configured presets.

**Receipt** · A decline with a blank host message printed `Reason:` and nothing after it, on the slip
and in the decline box, and the journal kept the blank (`RCPT-03`). `DeclineReason` (pure Java: the
host's message only when it says something, else the code's description) is applied once in
`MainActivity.onTransactionDeclined`, so the screen, the slip, the journal row, the reprint and the push
all carry the same text; the receipt fragment's private code table now delegates to it. The 76 label
in both tables is `PIN key sync` (`HOST-15`).

**Admin** · No way to read the IMEI on the terminal (`ADM-10`, owner request 2026-10-22). Android 10+
denies the IMEI to apps, but Castles' telephony service (`CTOS.CtTelephony`, in the SDK, unused until now)
returns it. `TerminalImei` reads it once, off the UI thread, never throws, caches it; `Imei` (pure Java)
appends the Luhn check digit because this modem reports the 14-digit form, and the card shows the
15-digit form the label carries. A warm-up read runs at app start on a worker thread.

### Security / PCI

- The merchant block puts the sale, tip, tender and change on the approval screen for up to 60
  seconds. It carries no card data beyond the last four digits the screen already showed, and nothing
  new is printed or journaled.
- The IMEI is a device identifier, not cardholder data; it is shown only behind the Admin PIN and is
  logged masked (type allocation code and stars). Owner's call 2026-10-22: not a security concern.

### Known issues and deferred

- The journal has no register-sale column; the Reprint picker decides by the clerk id, so a register
  sale pushed without a clerk id would show a tender line in the picker. The approval screen uses the
  new in-memory flag and is exact. A journal column can follow if it matters.
- Not exercised on the bench: the merchant block and the 60-second timeout (both need a card
  transaction), dollar presets on the tip screen (no CasHUB push to the bench), the physical keypad
  (the bench was driven by touch).
- Opened for 6.2.21: `BATCH-01`, an optional automatic batch close at a configured local time
  (partner request; design in the backlog). Still open: `HOST-16`, `HOST-17`, `ACCT-01`, `RPT-03`,
  `MSR-02`, `MSR-03`, `POS-16`; View Transaction History spacing.
- Seen twice on the bench (2026-10-21 and 2026-10-22): the first transaction after the MKSK session
  key's four-hour validity has lapsed is declined 76 and the app re-syncs the key afterwards, so the
  retry approves. A proactive refresh before the first PIN would spare that customer; candidate
  `HOST-18`, not in this release.

### Verification

- `CentsEntryTest` (12: the partner's 2-1-3-5-2 example, grouping, leading zeros, backspace, clear,
  six-digit cap, bad digits, preset fill, typing after a preset starts over, backspace after a preset
  edits it, clamping); `TipPresetsTest` (7: default, percentages with and without the sign, dollar
  amounts with cents, tip per option, round trip, thirteen refused forms, null); `TenderSummaryTest`
  (6: the email example, the Ingenico screen, no tip, when the block applies, from a journal row,
  when not); `TipQuotePresetsTest` (5: dollar presets, custom percentages, a dollar preset over the
  limit disabled, the old overload means the defaults, offer uses the presets);
  `KmsConfigStoreTipPresetsTest` (4); `EntryPreviewTest` (5: tips off, preset not rounded, percentage
  fee, tips on or nothing typed, bad fee); `ReceiptReprintTenderTest` (2); `ImeiTest` (6: the check digit on two 14-digit
  forms, 15 digits untouched, separators ignored, non-IMEI text untouched, masking); `DeclineReasonTest` (5:
  blank, empty and null host messages fall back to the code, a real message is used trimmed, unknown
  codes, nothing at all, the table in sentence case). Full unit suite (`testMkskDebugUnitTest`,
  JDK 17): 591 tests, 588 pass; the 3 failures are the pre-existing ones (`EmvTagEnhancerTest` ×2,
  `HyosungProtocolTest.testProcessorConfigDns`).
- **Bench (2026-10-22, debug build on the bench terminal, tips on, min $10, max $500):** the amount
  screen fits the 720x1600 display with room to spare; typing 2, 1, 3, 5, 2 showed $213.52 and
  enabled Continue; backspace gave $21.35; the $20 chip gave $20.00 and typing 5 after it gave $0.05;
  Clear gave $0.00 and disabled Continue; the preview line stayed blank with tips on; typing 53.50
  and Continue reached the tip screen reading `Sale  $53.50` with 10% $5.35, 15% $8.03, 20% $10.70;
  Cancel returned to the menu. The keypad's bottom row was found misaligned by text baseline and
  fixed before this build. The owner's first live transaction (contactless, sale $5.50 typed, 10% tip)
  was declined 76 by the processor and showed the plain decline screen, as designed; its journal row
  carried sale $5.50, tip $0.55, withdrawal $10.00, cash back $3.95, fee $1.00, total $11.00, the
  figures the merchant block will show on an approval. That slip exposed `RCPT-03`. The owner's second
  transaction approved: the approval screen showed the block and held 60 s, but the 80sp check mark and
  70dp buttons pushed the card's last rows under the buttons; the header and paddings were tightened
  and the card made to scroll in its frame if it ever overflows.
- **Bench, staged previews (2026-10-22):** debug builds now accept an adb broadcast
  (`DebugReceiptPreview`, `castech.emvtxn.DEBUG_PREVIEW_RECEIPT`, extras `sale`, `tip` (0 unless given,
  ignored when tips are off on the terminal), `approved`, `code`, `msg`, `register`, `preset`) that opens the approval screen with a staged result, auto-print
  suppressed, nothing journaled or pushed, so the layout can be checked without a paid transaction.
  The release APK does not register it. Checked this way on the bench: the approval with the tender
  block plus auth and reference rows ends about 85dp above the Print button; the declined 76 with a
  whitespace host message shows `PIN KEY SYNC` and `Response Code: 76` in the decline box and no tender
  rows; the journal row count did not move across either preview. The hook's first version staged
  the result through `applyAmounts`, which put the card page (the pager's neighbour) in ATM mode and
  its auto-start armed the reader: one stray poll on the bench ended in a journaled, pushed
  `Contactless read error` decline (row 49, 08:53). The preview now sets the breakdown without the
  ATM-mode mirrors and the card page's auto-start is also guarded by `atmPreview`; re-verified: previews
  from idle and from the menu start no transaction thread, a real withdrawal still does.
- **Bench, IMEI (2026-10-22):** the startup read through Castles' telephony service returned the
  bench unit's IMEI at once (logged masked); the same value the shell's telephony query gives, 14 digits
  from the modem, shown as 15 on the card. The Admin card itself is behind the PIN, so the owner sees
  the line; the read path is what was verified.

### Upgrade notes

CasHUB plain-install push. No database change; nothing needs to be set. The amount screen changes for
every merchant: staff type the exact amount in cents (no decimal point) or tap a chip; there is no
Custom Amount button any more. One new optional CasHUB parameter.

| Key | Default | Effect |
|---|---|---|
| `tip_presets` | `10,15,20` | The three suggested tips on the tip screen, left to right. Bare whole numbers are percentages of the sale (`5,10,20`); a leading `$` makes them fixed amounts (`$1,$5,$10`, `$2.50` allowed). Exactly three of one kind; anything else is logged and the previous value kept. Only matters with `tips_enabled=true`. |

---

## 6.2.19 — 2026-10-20 · Reprint Receipt on the ellipsis menu and the Admin history card (RCPT-02) · Android app name and icon are now Castle (BRAND-01) · the CasHUB update chime is silenced (SND-01) · built-in Super Admin PIN (SEC-05, built as 6.2.18, first shipped here) · base 6.2.18 · versionCode 81

Until now a customer's receipt could only be printed while the receipt screen was still up. Once
Done or New Transaction was tapped, or the screen timed out, the slip could not be produced again,
and the only Reprint button in the app was on Host Totals (operator question 2026-10-20). This
release adds Reprint Receipt to the ellipsis menu, next to Host Totals and the Detail Report, and to
the Admin Transaction History card: pick one of the newest 20 transactions that ended with a slip,
confirm, and the terminal prints that receipt again from its journal row, marked DUPLICATE. No PIN
is needed, so a frontline employee can hand a customer a duplicate without opening Admin.

Also in this release: the chime a terminal plays whenever CasHUB restarts its agent after an update
is silenced (customer complaint 2026-10-20), with a CasHUB parameter to turn it back on.

6.2.18 was built but never released on its own. Its change, TFI's built-in Super Admin PIN (SEC-05),
ships for the first time in this release; the 6.2.18 entry below describes it and its rollout notes
apply here.

### What operators and customers will notice

- Ellipsis (⋮) ▸ Reprint Receipt, on the idle screen, with no PIN, exactly like Host Totals and the
  Detail Report. The same button also sits on Admin ▸ Transaction History between View Transaction
  History and Clear Transaction History, for both tiers.
- The picker lists the newest 20 transactions that ended with a slip, two lines per row with a divider
  between rows: date and time, WD or BI, card last four and amount on the first line (a balance
  inquiry shows no amount), the outcome on the second (`10/20 14:12   WD   ****1234   $100.00` over
  `APPROVED`). Tapping a row asks "Print
  duplicate receipt?" with those two lines before any paper comes out.
- Cancelled transactions are not offered (owner decision 2026-10-20): they never showed a receipt.
  Approved and declined ones are; a timeout or error is offered too and prints as DECLINED, as its
  original slip did.
- The duplicate reads like the original slip: same header, Withdrawal Amount / Service Fee / Total
  Charged (or the two balances on a balance inquiry), card last four, the original date and time,
  TransID, auth code and reference, the reversal block when that withdrawal was reversed, same
  footer. Two lines under the header mark it: `*** DUPLICATE ***` and `Reprinted:` with the time of
  the reprint.
- Differences from the original, by design: the card brand is not on the duplicate because the
  journal keeps only the last four digits; a declined slip shows the decline reason the journal kept,
  or the response code when there was none.
- Android now shows the app as **Castle** with the castle-tower icon, in the app list, Settings ▸ Apps
  and recents. Nothing on the terminal's own screens changes: the title bar, the idle screen and the
  receipts still read MyView (owner decision 2026-10-20: the Android label and icon only).
- The terminal no longer chimes when CasHUB updates it. The sound was Android's default notification
  tone, played because Castles' CasHUB agent posts its service notifications on normal-priority
  channels every time it restarts them. The app now sets the terminal's notification volume to zero
  when it starts and whenever parameters are applied; the volume is the terminal's own setting and
  survives reboots. Transaction tones (approved, declined, cancel) and the printer are unaffected:
  they do not use the notification volume. A new CasHUB parameter `notification_sounds=true` turns
  the sounds back on fleet-wide (the app lifts a silenced terminal to 5 of 7); absent or `false`
  keeps them silenced. Admin ▸ Network shows `Notification sounds: silenced (0/7)`.
- Reprint waits while a transaction is running ("Transaction in progress"), checks paper first
  ("Out of paper, nothing printed") and reports "Duplicate receipt printed" or the printer error.
  Nothing is written to the journal, the MyView push or the Detail Report; a reprint changes no count.

### Fixes

**Admin / Main menu** · No way to print a receipt again once the receipt screen is gone (`RCPT-02`).
`atm/report/ReceiptReprint` rebuilds the slip from the journal row and formats the picker rows;
`MainActivity.showReprintReceiptPicker` drives the list, the confirm and the print for both entry
points; `ReceiptMoneyBlock` gained a cents overload so the money block is the same code the live
receipt uses.

**Other** · App label "ATM" and the sample-code icon (`BRAND-01`). `app_name` is Castle; the launcher
icon is a full set built from the supplied artwork: legacy square and round mipmaps at every density
plus an adaptive icon (full-bleed foreground, solid background) for Android 8 and later. The old
`drawable/casher` is removed; nothing else referenced it.

**Other** · Terminal chimes on every CasHUB update (`SND-01`). `NotificationSoundsParam` (pure Java:
the parameter, its default and the "only when it differs" volume rule) and `NotificationSoundsApplier`
(AudioManager, never throws, outcome kept for the Admin card). `CasHubParams.applyToConfigDetailed`
applies it before anything else, parameters or not, and keeps the key out of the host payload and the
KMS-II backup. No app can change another app's notification channels and the device owner on these
terminals is Castles' own service, so the volume is the only lever an app has.

### Security / PCI

- Reprint Receipt is reachable without a PIN, like the Detail Report has been since 6.2.11: anyone at
  the terminal can open the list (date, type, card last four, amount, outcome of the newest 20
  transactions) and print a slip marked DUPLICATE. Accepted by the owner 2026-10-20 as the same
  exposure the Detail Report carries; the duplicate shows nothing the original receipt did not, and
  the journal holds no PAN beyond the last four digits.

### Known issues and deferred

- Reprint offers the newest 20 qualifying journal rows; older ones are visible in View Transaction
  History but not offered. Reversal bookkeeping rows (the RWT rows pushed to MyView) are skipped; a
  reversed withdrawal is offered as the withdrawal itself and prints the reversal block.
- View Transaction History still runs its transactions together with nothing between them; spacing
  them out was noticed on the bench 2026-10-20 and left for the owner's call.
- Opened in the backlog from the 2026-10-19 bench and fleet incident, not in this release:
  `HOST-16` (a CasHUB host or `terminal_id` change is not picked up by the running host service until
  a restart or Request New Working Key) and `HOST-17` (Type 88 key downloads retried every few
  seconds for as long as they keep failing).
- Still open from 6.2.17: `HOST-15` (76 label), `ACCT-01` (credit card sent as checking).
- `SND-01` silences the terminal's notification volume, which on this hardware is also the ring and
  system-sound volume. Anything else Android plays on it is silent too; the app's own tones are not
  on it. Whether the Castles PIN pad's key clicks use it was not heard either way on the bench (no
  card transaction was run after the change): listen on the first bench transaction. The proper fix
  is Castles' (service notifications on a low-priority channel); the parameter is the way back if a
  site needs the sounds.

### Verification

- `ReceiptReprintTest` (17: the approved withdrawal slip pinned line for line against the original
  receipt, 32-column fit, decline reason / code / neither, balance inquiry, reversal block, no-card
  and missing-auth cases, both picker lines, and the picker's filter: cancelled and reversal rows
  skipped, timeouts kept, 20-row cap, order preserved); `ReceiptMoneyBlockTest` +1 (the cents
  overload prints the same block); `NotificationSoundsParamTest` (10: absent means silenced, true/1
  and false/0, blank and non-boolean fall back to silenced with a logged problem, zero only when
  audible, lift to 5 of 7 only when silent, describe). Full unit suite (`testMkskDebugUnitTest`,
  JDK 17): 539 tests, 536 pass; the 3 failures are the pre-existing ones (`EmvTagEnhancerTest` ×2,
  `HyosungProtocolTest.testProcessorConfigDns`).
- **Bench (2026-10-20, debug build on the bench terminal):** ellipsis ▸ Reprint Receipt opened the
  picker from the idle screen with no PIN; rows came up two lines each with dividers and no cancelled
  rows; tapping an approved $10 withdrawal showed the confirm with its two lines; Print produced the
  duplicate (printer service reported success, journal id logged). Not exercised: the Admin-card
  button (same code path), the out-of-paper refusal, a balance-inquiry and a declined duplicate.
- **Bench, SND-01 (2026-10-20):** the chime was traced first: the terminal's record of the last
  notification that played a sound was the CasHUB agent's "Mqtt Service" notification, on a channel
  using the system default tone. After installing this build the app logged `notification volume
  3 → 0 of 7`; the index is persisted by Android (`volume_ring_speaker=0`), the ringer stayed in
  normal mode (so no vibration fallback), the media volume the app's tones use was untouched, and an
  app restart took the unchanged path. Not heard: the chime itself (no CasHUB update was pushed to
  the bench) and the PIN pad.

### Upgrade notes

CasHUB plain-install push. No database change; the duplicate is built from rows the journal already
keeps (6.2.11 onward), so transactions made before this update can be reprinted too. One new optional
CasHUB parameter; nothing needs to be set for the chime to stop. The 6.2.18 upgrade notes apply as
well, since this is the first release carrying SEC-05: `super_admin_pin` becomes optional (it overrides
the built-in PIN when pushed) and build machines need `admin-pins.properties` for a release build.

| Key | Default | Effect |
|---|---|---|
| `notification_sounds` | `false` (silenced) | `true`/`1` keeps the terminal's notification sounds on; `false`/`0` or absent silences them (the CasHUB update chime). Applied at every app start and parameter apply; `true` lifts a silenced terminal to 5 of 7. Blank or anything else is logged and treated as absent. `SND-01` |

---

## 6.2.18 — 2026-10-17 · Built-in Super Admin PIN until CasHUB pushes one (SEC-05) · base 6.2.17 · versionCode 80 · not released on its own: first shipped in 6.2.19

Since 6.2.15 a terminal refused Admin until CasHUB had pushed `admin_pin` or `super_admin_pin`.
With terminals now provisioned in volume, that dependency on a parameter push became a blocker:
a fresh or re-imaged terminal could not be opened by a TFI technician until its parameters had
landed. This release builds TFI's Super Admin PIN into the APK again, as a salted slow hash made at
build time from a git-ignored file, so a terminal straight out of the box opens full Admin for TFI.
A pushed `super_admin_pin` replaces the built-in one. The merchant tier (`admin_pin`) keeps no
built-in PIN by decision: it opens reversals, history and the Wi-Fi panel, and stays per merchant.

### What operators and customers will notice

- A terminal that has had nothing pushed accepts TFI's Super Admin PIN on the Admin prompt. The
  "Admin PIN not configured" refusal is gone.
- Merchant staff still need their `admin_pin` pushed from CasHUB; nothing changes for them.
- The Admin card reads `Merchant Admin PIN: from CasHUB` or `NOT pushed`, and `Super PIN: built-in
  default` or `from CasHUB`, so a glance shows what a terminal is running on.
- On a terminal where CasHUB has already pushed `super_admin_pin`, the built-in PIN does not work:
  the pushed PIN is in force and is re-applied at every boot.

### Fixes

**Admin** · Admin locked until a parameter push (`SEC-05`). `AdminPins.tier` takes the build's super
hash and salt; the pushed super hash wins when present, otherwise the built-in one; the merchant hash
is unchanged. `AdminPinStore.superSource()` reports which is in force.

### Security / PCI

- The PIN is hashed at build time (PBKDF2-SHA256, 50 000 rounds, a fresh random salt per build) from
  `admin-pins.properties` in the project root, git-ignored next to `keystore.properties`. The APK
  carries hash and salt only; the clear PIN never enters the repo, the APK or the logs. A release
  build refuses to run without the file; a debug build warns and carries no built-in PIN.
- Trade-off, recorded in the backlog as `SEC-05`: one shared secret is back across the fleet for the
  Super tier. CasHUB's top-level `super_admin_pin` was already one fleet-wide value, so nothing new is
  distributed, but a 6 to 8 digit PIN hash can be searched offline from an APK by someone determined.
  Treat the built-in PIN as the day-one PIN, rotate it on a release, and keep `super_admin_pin` pushed
  where it matters; a pushed PIN revokes the built-in one on that terminal.
- The 3-attempt / 5-minute lockout, the constant-time compare and the per-terminal salt for pushed
  PINs are unchanged.

### Known issues and deferred

- Removing `super_admin_pin` from CasHUB does not bring the built-in PIN back on a terminal that
  already received it: absent keys leave the stored hash alone (the 6.2.15 rule). Clearing the app
  data or pushing a new value does.
- Still open from 6.2.17: `HOST-15` (76 label), `ACCT-01` (credit card sent as checking), and an
  approved Mastercard tap has not yet been observed.

### Verification

- `AdminPinsTest` (10, six new: built-in applies when nothing pushed, still applies when only the
  merchant PIN is pushed, pushed super replaces it, built-in checked under the build salt not the
  terminal salt, no built-in and nothing pushed is refused, and a PBKDF2 known-answer vector computed
  independently). Full unit suite (`testMkskDebugUnitTest`, JDK 17): 511 tests, 508 pass; the 3
  failures are the pre-existing ones (`EmvTagEnhancerTest` ×2, `HyosungProtocolTest.testProcessorConfigDns`).
- Build script checked both ways: `assembleMkskRelease` without `admin-pins.properties` stops with
  "Release build refused"; a synthetic PIN with a fixed salt produced the same hash in `BuildConfig`
  as the Java routine (then the synthetic file was deleted).
- **Bench:** see the entry's PR. The bench terminal has `super_admin_pin` pushed, so it can only show
  the regression side (pushed PINs still work, card reads `from CasHUB`). The built-in path needs a
  terminal with nothing pushed: a fresh unit with this APK and no parameters.

### Upgrade notes

CasHUB plain-install push. No new parameters. `super_admin_pin` becomes optional (it overrides the
built-in PIN when pushed); `admin_pin` is still required for merchant access. Build machines need
`admin-pins.properties` (template `admin-pins.properties.example`) before a release build.

---

## 6.2.17 — 2026-10-14 · Mastercard taps declined for malformed EMV data (TAP-02) · PIN-pad Cancel showed a placeholder receipt (PIN-02) · base 6.2.16 · versionCode 79

A field terminal declined every tap of one Mastercard. The switch rejected the request as BAD TLV
FORMAT (006) and the switch team read it as a card personalisation defect. It was the terminal.
Mastercard taps run Kernel 2, whose data record carries three-byte tags (Castles' `DF8F4F`, then the
kernel's `DF81xx` working objects). The Field 13 builder only understood one- and two-byte tags, read
`DF8F` as the tag and the next byte as a 79-byte length, swallowed the rest of the record and cut the
last bytes of 9F6E, so the processor saw a bare track 2 after 9F6E. Visa (Kernel 3) never emits such
tags, which is why only Mastercard taps failed, and only cards whose additional data ran to 82 bytes
or more, which is why other Mastercards passed. Reproduced on the bench with a real Mastercard (EFX
answered 05 to the corrupted record), then fixed.

While there, the Mastercard contactless configuration turned out to be Castles' sample rather than a
US ATM setup, and both EMV configurations carried only Mastercard test keys. Also fixed: Cancel on
the PIN pad after a card read showed the receipt page with its layout placeholders under a green check.

### What operators and customers will notice

- Mastercard taps behave like Visa taps: the request reaches the processor intact. A Mastercard tap
  for a withdrawal is now an online-PIN transaction in the EMV data (CVM Results `42`), with terminal
  country and currency 0840.
- Cancel on the PIN pad (chip, swipe or tap) returns to the main menu. Before, it showed a receipt
  screen reading $0.00, card 1234 and a 2025 date under a green check for up to 30 seconds. Nothing
  was sent or charged in that case; only the screen was wrong.
- No reader-side limit on a Mastercard tap amount. It was $300 for cards and $500 for phone wallets,
  refused by the reader before any host contact.

### Fixes

**Transaction** · Mastercard taps declined by the processor with a format error because Field 13 was
corrupted after the first three-byte tag (`TAP-02`). The parser reads tags of one to three bytes;
kernel-internal `DF81xx` and Castles `DF8Fxx` tags are dropped from Field 13; the remaining tags keep
the kernel's order.

**Transaction** · Mastercard contactless block was Castles' sample: terminal country Belgium (0056),
no transaction currency, $300 / $500 tap limits, $200 CVM-required limit, $100 floor, mag-stripe mode
allowed, zero TACs, MCC 0101. Now 0840 / 0840, online PIN as the CVM, no limits, floor 0, EMV mode
only, Mastercard TACs, MCC 6011, terminal type 14 (`TAP-02`).

**Admin / UI** · Cancel on the PIN pad landed on the receipt page with placeholder data (`PIN-02`).
One routing decision for both cancel sources (`TransactionEndRoute`); a cancelled balance inquiry is
journaled as a balance inquiry instead of a withdrawal.

### Security / PCI

- Mastercard production CA public keys 04, 05 and 06 were missing from both the contactless and the
  chip configuration (test keys only), so CDA failed on every real Mastercard (TVR byte 1, CDA failed)
  and the issuer could decline on that alone. The three keys are copied from Castles' US configuration
  and verified against their stored SHA-1 (`TAP-02`). Nothing in the PIN or key paths changes.

### Known issues and deferred

- The app's response-code table labels 76 "Invalid account" while the protocol spec and the key-sync
  logic treat it as a PIN key sync error. The logic is right, the label is wrong (`HOST-15`).
- A credit card at the ATM is always sent with account type checking (CA). A credit-card cash advance
  is therefore declined by the issuer as an invalid account or a restricted card (`ACCT-01`).
- An approved Mastercard transaction has not yet been observed (needs a debit Mastercard with a known
  PIN). See Verification.

### Verification

- `EmvTagEnhancerThreeByteTagTest` (6, including the exact shape of the bench record) and
  `TransactionEndRouteTest` (6). Full unit suite (`testMkskDebugUnitTest`, JDK 17): 505 tests, 502
  pass; the 3 failures (`EmvTagEnhancerTest` ×2, `HyosungProtocolTest.testProcessorConfigDns`) are the
  pre-existing ones and fail identically on `main`.
- **Bench 2026-10-14 on the S1F4 PRO** with the owner's Mastercard (credit card, PIN unknown), debug
  build over 6.2.16 via adb. Before the fix: the kernel record carried 9F1A 0056, no 5F2A and a TVR
  with CDA failed; Field 13 was 602 characters of invalid TLV (bare track 2 after 9F6E); EFX answered
  05. After: 9F1A 0840, 5F2A 0840, TVR clean, 9F33 604008, withdrawal CVM online PIN (9F34 420300);
  Field 13 31 tags / 234 bytes, valid TLV; EFX answered 76 (stale bench PIN key; the app re-keyed
  itself with a Type 88 as designed) and then 62 restricted card from the issuer (credit card, wrong
  PIN). No format rejection. PIN-pad Cancel returned to the menu on two taps.
- **Not exercised:** an approved Mastercard transaction; a Visa tap on this build (the Visa groups are
  untouched and the one- and two-byte parsing path is covered by the existing enhancer tests, but run
  one Visa tap before rollout).

### Upgrade notes

CasHUB plain-install push. No new parameters, no migration. Terminals keep journal, keys, Wi-Fi
and PINs. The new kernel configuration and CA keys load on the first transaction after the update.

---

## 6.2.16 — 2026-10-12 · Transaction history in Admin (HIST-01) · Receipt holds only the ATM transaction (RCPT-01) · base 6.2.15 · versionCode 78

The Admin screen's **Transaction History** card now works. Since the baseline its **View Transaction
History** button had no handler and its count line was fixed layout text ("Total Transactions: 0"), so
an operator looking for past transactions in Admin saw nothing even when the journal was full. The
journal itself was never the problem: it is the same store the Detail Report prints and the MyView push
drains. Both Admin tiers can use the card; Clear stays Super Admin only.

Second, by the owner's decision of 2026-10-12, **the customer receipt holds only the ATM transaction.**
6.2.14 printed a `Sale / Tip / Cash Back / Withdrawal` split whenever a tip or rounding was involved; from
this release the money block is always `Withdrawal Amount / Service Fee / Total Charged`, on paper and on
the on-screen receipt, whatever the customer chose. Nothing else moves: the tip and cash back are still
collected, charged, journaled, pushed to MyView, returned to the register and shown on the Detail Report.

### What operators and customers will notice

- The card's count line reads **Total Transactions: N   (open batch 00X)**, counted across every
  batch still on the terminal, refreshed when Admin opens and after Clear.
- **View Transaction History** opens a scrolling list, newest first, every batch still on the
  terminal (closed batches stay until a Super Admin clears them), grouped under `BATCH 004 (OPEN)`,
  `BATCH 003`, … and `BATCH ---` for rows journaled before 6.2.11 had batch numbers. It shows the
  newest 200 rows and says so ("Showing newest 200") when the journal holds more.
- Each row is two or three lines: date and time, type (`WD` withdrawal, `BI` balance inquiry, `RV`
  accepted reversal), last four card digits, entry (`C` chip, `T` tap, `S` swipe); then amount and
  fee with the outcome (`APPROVED`, `DECLINED 51`, `CANCELLED`, `TIMEOUT`, `ERROR`, or `REVERSED`
  for a withdrawal the processor reversed; a terminal-made code such as `MSR_NA` or `APP_SEL` goes on
  its own `code` line); then sequence and auth code on approved rows, and clerk and invoice on register
  sales. A row that never got card data reads `no card` in place of the digits.
- Read-only and offline: no printer, no host contact. The Detail Report (⋮ menu) is unchanged and
  remains the printable, per-batch view with totals.
- **Receipts no longer show Sale, Tip or Cash Back.** A $10 sale with a $1 tip that became a $20
  withdrawal prints `Withdrawal Amount: $20.00 / Service Fee: $3.50 / Total Charged: $23.50`, exactly the
  6.2.13 receipt. The on-screen receipt shows the same three rows. Balance-inquiry receipts are unchanged.

### Fixes

**Admin** · The View Transaction History button did nothing and the count never moved; both were
never wired after the baseline (`HIST-01`).

**Transaction** · Receipt money block reduced to the ATM transaction; the 6.2.14 Sale / Tip / Cash Back
rows are removed from the paper receipt and the receipt screen (`RCPT-01`, owner decision).

### Security / PCI

- The journal stores only the last four card digits and the history prints no more than that. No
  PINs, keys or track data are read or shown. Nothing changes in any transaction path.

### Verification

- `HistoryReportTest` (19): width, header and cap, grouping and order, each row shape, masking,
  register-sale line, decline-code and no-card lines, footer. Full unit suite (`testMkskDebugUnitTest`,
  JDK 17): 492 tests, 489 pass;
  the 3 failures (`EmvTagEnhancerTest` ×2, `HyosungProtocolTest.testProcessorConfigDns`) fail identically
  on untouched `main` and are not touched by this change. **Bench 2026-10-12 on the S1F4 PRO (debug
  build over 6.2.15 via adb):** count line showed the journal's 29 rows and the open batch; View listed
  all 29 across the open batch and the closed batch 001, newest first, 32 columns unwrapped in the dialog;
  the live data drove two refinements (terminal-made decline codes such as `MSR_NA` were clipped to four
  characters, cardless rows read `****----`). **Not exercised:** the count line after Clear (Super,
  destructive on the bench journal).
- `ReceiptMoneyBlockTest` (6) rewritten to the ATM-only rule: plain, rounded and tipped breakdowns all print
  the same three rows; no printed line mentions Sale, Tip or Cash Back. **Bench 2026-10-12:** the owner ran a
  card transaction on the S1F4 PRO with this build and confirmed the receipt shows only the three ATM rows.
- Build note: use JDK 17 (`JAVA_HOME=/opt/homebrew/opt/openjdk@17`). Android Studio's bundled JDK 21
  compiles, but AGP 7.4.2's D8 then crashes on anonymous classes (`NullPointerException` in
  `dexBuilderMkskDebug`); the Temurin 8 under /Library/Java is x86_64 and does not run on this Mac.

### Upgrade notes

- CasHUB plain-install push. No parameters, no migration.

## 6.2.15 — 2026-10-10 · Wi‑Fi through Android's own panel (ADM-09) · Admin PINs from CasHUB (SEC-03)

Two changes. First, for the sites that struggled with the typed Wi‑Fi form. The Admin screen's Wi‑Fi card is
now a status line and one button, **Wi‑Fi settings**, which opens Android's Wi‑Fi panel over our screen:
the on/off toggle, the list of networks in range, the password prompt, **DONE** to come back. Gone: the
typed SSID, password and security-type fields, the scan pick-list and the power switch (6.2.10), all of
which the panel does better. Static IP addressing was dropped with the form (owner's decision 2026-10-10:
no site uses it); the panel's gear icon still exposes it per network for anyone who does.

- The panel is Android's (`Settings.Panel.ACTION_WIFI`); if a build had none, the full Wi‑Fi settings
  page opens instead. Its SETTINGS button reaches the full Settings app — the same exposure as an
  operator holding the Admin PIN today, which is why the card lives only behind that PIN.
- Status is refreshed when the operator comes back from the panel.
- **Admin PINs come from CasHUB (SEC-03).** Until 6.2.14 the two Admin PINs were constants in the
  app, identical on every terminal and readable from the APK — a weak gate once the Wi‑Fi panel
  can reach Android Settings. Now `admin_pin` (merchant or terminal level, the merchant's staff) and
  `super_admin_pin` (top level, TFI) are pushed from CasHUB, six to eight digits, and the terminal
  keeps only a salted PBKDF2 hash of each (per-terminal random salt, 50 000 rounds, constant-time
  compare). Rotation takes effect the moment the parameter lands. **There is no fallback PIN:** a
  terminal with no `admin_pin` pushed refuses Admin with "Admin PIN not configured — push admin_pin
  from CasHUB". **Rollout order: push this build first, then the two PIN parameters** — a 6.2.14
  terminal ignores the keys but its provider dump would log them in clear; a 6.2.15 terminal applies
  them live within the agent's sync interval, and Admin opens without a restart. Once received, the
  PINs are checked entirely on the terminal: no network is needed to enter Admin, and an outage only
  delays a PIN *change* until the agent next syncs. The existing lockout
  (three wrong attempts, five minutes) stays. The Admin card shows `Admin PIN: configured / NOT
  configured`, never a value; both keys are masked in every log and provider dump and kept out of
  the host-config payload and the KMS backup.

### Parameters

| Key | Default | Effect |
|---|---|---|
| `admin_pin` | none — Admin refused until pushed | 6–8 digits; the merchant's Admin PIN (Reversal Management, History, Wi‑Fi, Diagnostics) |
| `super_admin_pin` | none | 6–8 digits; TFI's PIN (everything). Set once at the top level. |

- No migration, no change to any transaction path. Unit suite 468 tests (11 new: PIN hashing
  and tiers ×4, PIN parameters ×5, Wi‑Fi entry points ×2); bench-verified on the S1F4 PRO 2026-10-10.

## 6.2.14 — Tips at the terminal (TIP-01)

**What the customer sees.** When the merchant has tips enabled, a tip screen appears between the
amount and the card prompt, on walk-up withdrawals and on register sales alike, never on a balance
inquiry: **10% · 15% · 20% · Custom amount · No Tip**, each percentage showing its dollar value. Any
choice goes straight to the card prompt; 30 seconds idle chooses No Tip; Cancel cancels the
transaction (a register sale is answered `user_cancelled`). Choices that would push the withdrawal
past `max_amount` are greyed with the limit beneath; a sale already at the maximum skips the screen.
A custom tip larger than the sale asks once ("Tip $25.00 on a $10.00 sale?").

**The arithmetic (T4).** Percentages are of the sale, half-up to the cent. The tip rides inside the
amount the card is charged: `withdrawal = roundUp(sale + tip, min_amount)`, `cash back = withdrawal −
sale − tip` (the change the customer receives; the fee is not deducted from it), `total = withdrawal
+ fee`. Agreed example: sale $10.00, 10% tip $1.00 → withdrawal $20.00, cash back $9.00, fee $3.50,
card charged $23.50; the portal gets 1000 / 100 / 900 / 350 / 2350. A preset with **No Tip** is still
charged exactly as its button says (6.2.13 review C1); with a tip it rounds, because the tip changed
the amount ($60 preset + 10% with a $25 minimum → $75 withdrawal, $9 cash back).

**Charges change for register sales (T5).** From this release a register sale rounds **up** to the
`min_amount` step exactly like a walk-up custom amount, whether or not tips are on: a $12.50 register
sale becomes a $20.00 withdrawal with $7.50 cash back (fee on $20.00). 6.2.13 and earlier charged
register sales exactly. The register's `amount` in the reply is unchanged; the new fields say the rest.

**Receipt.** When there is no tip and no cash back the receipt is byte-identical to 6.2.13. Otherwise
the money block reads `Sale / Tip / Cash Back / Withdrawal / Service Fee / Total Charged` (no Tip
line when only rounding happened). Same rows on the on-screen receipt.

**Detail Report.** Per transaction: ` SALE … FEE …` then ` TIP … TOTAL …` with TOTAL = withdrawal +
fee (the tip is inside the withdrawal; up to 6.2.13 the line said `AMT`). The summary keeps
"Withdrawals" as the host amount and adds a "Cash back" line beside "Tips"; "Total"/"Grand Total" =
withdrawals + fees. Rows journaled before 6.2.13 show their amount as the sale.

**Register reply (`approved`).** Two additive fields beside `surcharge` and `total_cents`:
`tip_cents` and `cash_back_cents` (both always present on a sale, 0 when none). `total_cents` is now
withdrawal + fee. The request format is unchanged. `docs/CASTLE_POS_INTEGRATION_SPEC.md` updated;
the proxy team should be told.

**Swipes now reach the processor (MSR-01).** Every swipe since v5.3 had died inside the SDK: the EMV
stripe reader refuses to release tracks without an encryption setting (`0x61000009`), so the 6.2.12
"Swipe not supported" decline was never even reached and customers got three retries and "swipe
failed". The plain reader (`CtMSR`) returns the tracks on the S1F4 PRO (bench probe 2026-10-09),
so the terminal now reads swipes and sends Track 2 to the processor in Field 6, PIN as every other
mode, no EMV data. **The chip rule (technical fallback):** the service code on the stripe says
whether the card has a chip (first digit 2 or 6); a chip card swiped cold is told "This card has a
chip, please insert it" (three times, then a decline); after a **failed chip read in the same
transaction** the swipe is accepted — the five chip failure points (app select, candidate list, no
candidate, application selection, chip crash) now say "Chip could not be read, remove the card,
then swipe it or try again", wait for the card to come out, and continue the same transaction, at
most twice. Cards without a chip are accepted at once. **Kill switch:** `swipe_enabled`, default
on; off → "Swipe not accepted here, please tap or insert" and back to the card prompt. Verified at
EFX 2026-10-09: taped chip → fallback swipe → balance inquiry approved (the first stripe
transaction this app has sent). STD1 carries no fallback indicator; the processor sees a stripe
transaction on a chip card and the issuer applies its fallback rules — raised with EFX (`MSR-03`).

**Terminal sequence continues across restarts (SEQ-01).** The STD1 sequence (Field 4) restarted
at 1 on every app start, so a day's rows after a restart repeated the morning's numbers and the
portal, which keys duplicates on terminal id + sequence, kept only the first of each pair. The
next number is now persisted before it is handed out; assignment (next, +1, wrap 9999 → 1) is
unchanged. The first transaction on this build is sequence 1 once more; from then on it continues.

### Parameters

| Key | Default | Effect |
|---|---|---|
| `swipe_enabled` | `true` | `true`/`false`/`1`/`0`. Off refuses every swipe at the terminal with a prompt to tap or insert. Fleet-wide kill switch if a processor mishandles stripe transactions. Shown as `Swipe: on/off` on the Admin card. |
| `tips_enabled` | `false` | `true`/`false`/`1`/`0`. Enables the tip screen in both flows on the next transaction; shown as `Tips: on/off` on the Admin managed-configuration card. Invalid values are ignored. |

### Device pass (2026-10-09, bench unit MP001194 on EFX — tips steps 1–7 passed; 8 and 9 optional, parameter changes needed)

Swipe (MSR-01): chip card swiped cold → "please insert it" ✓; `swipe_enabled=false` → prompt and back to the card prompt ✓;
taped chip → "Chip could not be read…" → swipe accepted → PIN → **EFX approved** (balance inquiry) ✓; sequence continued
(3 → 4) across a reinstall ✓. Not exercised: a stripe-only card (no chip dance), a swiped withdrawal with an amount (same
path as the approved inquiry), reporting offline drain and wrong-key tests (6.2.13 list).

1. `tips_enabled` absent → no tip screen in either flow; set it `true` in CasHUB → screen appears on the next transaction without restart; `false` removes it again.
2. Walk-up tap and chip insert: each of 10% / 15% / 20% / Custom / No Tip; receipt block; Detail Report lines; MyView shows `TipAmount` / `CashBackAmount` after the push.
3. Register sale $12.50 → tip 10% → reply `tip_cents=125`, `cash_back_cents=625`, `total_cents=2350`; receipt shows the split.
4. Register sale $490 with max $500: 10/15/20 greyed "Over $500 limit"; Custom accepts $10.00, refuses $10.01 naming $10.00.
5. Custom $25 on a $10 sale → confirmation → Yes → withdrawal $40.00.
6. 30 s idle (once with the custom keypad open) → No Tip → card prompt; no second navigation later in the log.
7. Cancel: walk-up back to the menu; register sees `user_cancelled` within a second; slot free.
8. $60 preset with `min_amount` 25: No Tip charges exactly $60.00; 10% charges $75.00 with $9.00 cash back.
9. Percentage-fee mode: a tip that crosses a step shows the higher fee on the receipt and in the reply.

### Internals

- `TipQuote` (pure): the choices, the limit on the withdrawal, custom validation (above-the-limit
  values are refused before any arithmetic — a background security review caught that an absurd
  keypad value could wrap `sale + tip` negative and pass the maximum check), `offer(...)`.
- `Fragment_page_tip` is ViewPager page 6; `MainActivity.navigateToPage` tells it when it is shown
  and hidden so the 30 s timer never fires into the card phase (LIFE-02); a `decided` flag makes
  every exit one-shot.
- `GlobalPara.applyAmounts(...)` / `clearAmounts()` are now the only writers of the amount mirrors;
  the four reset sites that left `atmAmounts` stale (6.2.13 review minor M7) use `clearAmounts()`.
- `RegisterAmounts` (pure) builds the register breakdown with rounding on; `ReceiptMoneyBlock`
  (pure) formats the money block; `ReportRow` carries sale and cash back.
- **Fresh whole-branch review (2026-10-08)** found two Important issues, both fixed test-first before
  shipping: (1) the tip page's 30 s timer could be re-armed by the pager resuming it while another
  page (Admin) was current and then start a card read on a stale amount — now a `TipScreenGuard`
  allows one decision per showing and only while the page is current; (2) rounding a register sale
  could carry the withdrawal past `max_amount` when the maximum is not a multiple of the step (min
  $30, max $500, sale $490 → $510) — the register is now answered `amount_exceeds_maximum` with the reason (its own code at the proxy team's request, 2026-10-09),
  and a register amount already above the maximum is refused the same way (T6). Seven minors deferred
  in `docs/CODE-REVIEW-BACKLOG.md`.
- Unit suite: **457** tests (69 new: TipQuote ×16, tips parameter ×5, register amounts ×7, screen
  guard ×4, POS reply ×2, receipt block ×5, Detail Report ×3, GlobalPara ×2, SwipePolicy ×9,
  OnlineRoute swipe ×3, swipe parameter ×5, Track 2 plain-reader ×1, SequenceCounter ×6, wire code ×1). Each new behaviour was
  watched failing first. The same three pre-existing failures remain (`TEST-01`).

## 6.2.13 — 2026-10-08 · PR #9 · base 6.2.12 · versionCode 75

> **Not shipped as its own build.** Merged to `main` (PR #9) and tagged `v6.2.13` as code; everything below ships inside **6.2.14**, with tips off by default. The 6.2.13 device pass ran on the 6.2.14 build (same code plus the tip screen).


### Highlights

**Every transaction is now reported to MyView directly from the terminal.** The portal's host-log
poll has no tip or cash-back field; the Ingenico fleet fills that gap with a per-transaction push
and the Castle terminals never did. From this release each finished transaction the host answered —
and each decline the terminal made with a card present — is POSTed to the ingestion endpoint and
retried until the portal acknowledges it. Tips (6.2.14) will ride on this feed. **No charge
changes:** the new amount model is wired in with tip 0 and register sales still exact.
Spec: `docs/superpowers/specs/2026-10-07-reporting-push-design.md`. Contract:
`docs/MYVIEW-TERMINAL-PUSH-API.md`.

### What operators and customers will notice

- Nothing at the card, on the receipt or on the register. Charges are identical to 6.2.12.
- Admin screen: a **Reporting (MyView)** card — "not configured" until the key arrives from CasHUB,
  then the pending count and the last-sent time; Super admin gets **Retry now**. Clear Transaction
  History refuses ("Not cleared: unsent reporting rows in closed batches") rather than delete rows
  the portal has not received.
- MyView: Castle terminals' rows now carry the terminal's own text on declines, balance inquiries
  appear, our accepted reversals appear as `RWT`, and the cash back that a walk-up's rounding
  produces is visible.

### Fixes

**Reporting**

- The journal is the outbox: push bookkeeping is columns on the journal rows, so the queue survives
  reboots and outages. `PushPayload` builds the Ingenico-shaped body from a row and is pinned, field
  by field, to the contract's example. `ReportingPusher` drains oldest-first on one background
  thread: 200 → sent; 401 → stop and show "key rejected"; anything else → back off 5 s, 30 s, 2 min,
  5 min cap and keep trying forever. A row is parked only after ten failures **and** a later row
  has since been accepted, so a portal outage parks nothing. Batches with unsent rows are never
  pruned. Triggers: a new row, network back, a parameter change, app start, a 5-minute sweep. `RPT-02`
- `TerminalSequenceNum` is our STD1 Field 4 number exactly as generated today; a terminal-side
  decline that never built a request goes with 0. **The sequence mechanism is untouched.** `RPT-02`
- An accepted reversal becomes its own journal row (type `REVERSAL`) and is pushed as `RWT` with the
  original's sequence. The Detail Report ignores those rows; "Reversed" still comes from the flag on
  the original. `RPT-02`

**Transaction**

- `AmountBreakdown`: sale, tip, withdrawal, cash back, fee and total computed once by one pure
  function; the amount screen and the POS gateway write the legacy strings from it. A walk-up custom
  amount now records what the customer typed as the sale and the rounding remainder as cash back
  (the receipt is unchanged this release). Register sales are built with rounding **off** — exact,
  as today. `AMT-03`

### Parameters

| Key | Default | Effect |
|---|---|---|
| `reporting_access_key` | none | tenant key from TFI; reporting is **off** until it is present; the value `off` switches it off again |
| `reporting_url` | `https://d16f8tt74onlvr.cloudfront.net/transactions/addTransaction` (built in) | test-portal override |
| `time_zone` | none (terminal left as it is) | IANA zone name, e.g. `America/New_York`; sets the terminal's **system** zone through Castle's system service, so receipts, Detail Report batches and the push's `BusinessDate` all follow. Unknown/blank is ignored. `TZ-01` |

- **Terminal time zone as a parameter.** Bench finding 2026-10-08: a terminal out of the box sits on
  **GMT** — Android's zone is a stored setting nothing on the device ever writes (automatic zone is
  off, and would need a cellular time signal or a location fix anyway); Castle's OS and CasHUB do not
  set it. The clock is right, only the zone is not, so an evening sale after 8 PM Eastern was dated
  *tomorrow* on the receipt, in the Detail Report and in the push's `BusinessDate`. New `time_zone`
  parameter (table above) applied through `CtSystem.setTimeZone` only when it differs from the
  terminal's; shown live on the Admin Network card as `Time zone: America/New_York (EDT)`. Assume
  every field terminal needs it. `TZ-01`

### Known issues and deferred

- Rows written before a key was configured are not sent retroactively; the batch catch-up endpoint
  is left for a real case.
- Parked rows need a new build to be re-queued (no Admin action yet).
- The portal stores terminal-side declines as code 99 like host declines; the text
  `Declined at terminal: …` distinguishes them.
- The reporting key is kept in app-private preferences, as the POS access key has been since 6.2.x
  (`SEC-02`: encrypted preferences for both keys together).
- Backoff timing is in memory: after a restart every pending row gets one immediate try.
- Fresh whole-branch review (2026-10-08) found and this release fixes before shipping: presets were
  being re-rounded to the step when `min_amount` did not divide them (a $60 preset with a $25 minimum
  would have charged $75); a rejected key counted as a row failure; an exception in a drain run would
  have silently stopped the sweep; the cross-run parking rule was not wired; a negative fee from
  CasHUB would have crashed every transaction; the pusher thread read the serial from the SDK. All
  have tests now. Twelve minor findings are deferred in `docs/CODE-REVIEW-BACKLOG.md` (RPT-02 notes).

### Verification

- Unit suite: **388** tests (79 new: breakdown ×12, parameters ×9, eligibility ×6, report ×1,
  signal ×3, payload ×13, pusher ×18, status ×6, fee-config boundary ×4, time zone ×7). Each new behaviour was
  watched failing first. The same three pre-existing failures remain (`TEST-01`).
- Clean debug build verified to contain the new classes and the Admin layout ids.
- **Device pass pending** (terminal + key needed): chip, tap and register sale pushed and seen in
  MyView; a host decline; a swipe as `Declined at terminal`; a reversal as `RWT`; offline queue
  drains on reconnect; wrong key → "key rejected"; v2 → v3 journal migration; receipts and charges
  identical to 6.2.12.

### Upgrade notes

Plain-install push from CasHUB. The journal migrates in place (v2 → v3) and keeps every row. Add
`reporting_access_key` to the terminal's CasHUB parameters to turn reporting on; nothing is sent
until it is present.

---

## 6.2.12 — 2026-10-05 · PR #8 · base 6.2.11 · versionCode 74

### Highlights

**Tapped cards now go to the processor.** Until this release a tap was never sent to the host.
The terminal read the card, took the PIN, and then declined the transaction itself with
"91 — Host service not available" — a host response code for a request the host never saw. Only
an inserted chip card actually reached the processor. **A register is answered at once when a
transaction ends on the terminal.** A POS-driven transaction that finished locally used to
leave the register waiting for the 300-second slot watchdog, and every POS command in between
was refused as busy. Both were found from one field report (2026-10-05): a POS balance
inquiry that "got a 91" and then took exactly 300 seconds to answer. It was a tap.

### What operators and customers will notice

- **Tap works like insert.** PIN, "Online Processing", the processor's answer, receipt. Walk-up
  and register-driven alike.
- **Swipe is still declined at the terminal** — there is no host path for swiped cards in this
  app — but it now says so: the screen and receipt read **SWIPE NOT SUPPORTED** (code `MSR_NA`)
  instead of "HOST SERVICE NOT AVAILABLE" / 91.
- **A 91 now means the processor said 91.** Before 6.2.12 a 91 on a receipt, in the journal or
  on the Detail Report's declined count could be the terminal's own decline of a tap or swipe.
  (One exception remains — see Known issues.)
- **At a POS site**, a transaction that ends on the terminal — swipe, unreadable card, card
  read error, PIN pad abandoned, a terminal fault — reaches the register within a few seconds
  as `declined` with a terminal code, and the terminal accepts the next POS command straight
  away. Nothing changes for approvals, host declines or Cancel.
- **A wrong PIN on a register sale no longer ends the sale at the register.** The customer
  gets up to two more tries, as before; the register now hears the outcome — approved if a
  retry succeeds, `declined 55` only once the terminal has stopped re-prompting.
- **While a walk-up customer is at the terminal, the register is told so.** POS commands are
  refused as busy (`customer transaction in progress`) from the moment the card prompt
  appears, not only once the request is with the host.

### Fixes

**Transaction**

- A tapped card was declined at the terminal as "91 / Host service not available" and never
  sent to the processor. The contactless host send sat inside the branch for the sample app's
  *QuickChip* checkbox, which nothing ever ticks, so it could not run; taps fell through to
  the last branch of the chain. The routing is now an explicit, tested decision
  (`OnlineRoute`): tap → host, inserted chip → host, swipe → terminal decline. `TAP-01`
- The contactless send would have put a hex dump of the track in Field 6. The tap reader hands
  Track 2 over as text (`;PAN=EXPIRY…?` plus an LRC byte); that block treated it as BCD.
  `Track2PanExtractor.toHostTrack2` reads either encoding, drops the LRC, and falls back to
  Tag 57 when the reader gives no track. A tap with no usable Track 2 at all is declined at the
  terminal (`NO_TRACK2`, "Card not readable - insert card") rather than sent. `TAP-01`
- Track 2 from a tap is validated before it goes into the host message. Those bytes come from
  the card, and Field 6 sits in a field-separated message: only digits and one `=` within
  ISO 7813 lengths are accepted, so a crafted card cannot add fields to the request. (Raised by
  the security review of the first cut of this change, which copied the bytes.) `TAP-01`
- A swiped card reported a made-up host code. It now reports `MSR_NA` / "Swipe not supported".
  `TAP-01`

**POS**

- A POS transaction that ended on the terminal without a host result answered the register
  only when the 300-second watchdog fired (as `host_unreachable`), and the terminal refused
  POS commands as `terminal_busy` until then. Only the host callbacks and Cancel answered the
  register. The transaction thread now remembers the POS slot it was started for and answers
  it on every exit path if nothing else has: `declined`, with the terminal's own code and
  reason (the ones the receipt shows), `user_cancelled` when nothing was recorded, or
  `terminal_error` when the terminal itself failed. It stays silent while a request is still
  with the host and after an approval, so a late approval can still land. `POS-13`
- On a register sale, a first "55 Incorrect PIN" was reported to the register at once and the
  POS slot released, while the terminal re-prompted the PIN and resent; an approval on the
  retry found no slot and was never reported — money moved on a sale the register showed as
  declined. A retryable 55 is now not reported (`PinRetryPolicy`); the register hears the
  outcome: the approval through the normal hook, or the final 55 — attempt limit reached or
  the customer gave up — from the thread-exit answer, with the host's code and reason. `POS-14`

**Transaction**

- `atmTransactionInProgress` was cleared on the line after it was set, by the host-response
  reset that runs at the start of every transaction, so it was false for the whole
  transaction — since the baseline. Every guard that read it (duplicate start, the POS
  gateway's "customer transaction in progress", the printer and Detail Report guards) was
  asleep during the card and PIN phase; only the thread-alive backstop prevented a second
  transaction thread. The reset no longer touches the lifecycle flag and the flag is set after
  the reset. The now-live duplicate-start guard ignores a second auto-click quietly instead of
  writing "ERROR" on the customer's screen. `TXN-01`

### Known issues and deferred

- **Tap has not yet run against the processor.** See Verification. The first taps on the bench
  decide whether the contactless EMV data (Field 13) is accepted as built.
- **Swipe has no host path** (`MSR-01`). It needs the reader's encrypted track and a PIN-block
  decision with the MUX; not in this release.
- **PIN retries and the POS watchdog.** With POS-14 the slot stays armed through PIN retries.
  Three attempts against a very slow host (the 120–150 s busy-MUX path) could outlast the
  300 s watchdog, which would then answer the register before the final result. Not expected
  with the processor answering in seconds; noted for the watchdog's next review (`POS-06`).
- **The in-progress flag is live for the first time** (`TXN-01`). Every exit of the
  transaction thread clears it; the bench pass below checks that a walk-up leaves the terminal
  ready for the register afterwards.
- Two "91 / Host service not available" assignments remain for *host service not initialised*.
  They sit behind the readiness gate and are not expected to be reachable.
- The proxy team's two requests in `CASTLE-HOST-TIMEOUT-91-2026-10-05.md` (fail fast on connect
  failure; cap the host leg at 60 s) are **not** taken: the host leg was never started in the
  reported cases, and a 60 s cap would abandon live authorizations on the busy path.

### Verification

- Unit suite: **309** tests (47 new: Track 2 for the host ×16 including hostile input,
  routing ×6, slot-safe local answer ×5, register wording ×10, PIN retry policy ×8,
  in-progress flag ×2). Each new test was watched failing first. The same three
  pre-existing failures remain (`TEST-01`).
- The defect itself is on record from the terminal: a tap on 2026-09-02 logged PIN accepted,
  kernel result "go online", and the terminal's own decline in the same millisecond, with no
  host connection.
- **Device pass 2026-10-05, terminal 000195250201680, debug build of this branch, EFX live:**
  - Register-driven **tap balance inquiry**: route `CONTACTLESS_HOST`, Track 2 40 bytes in /
    39 characters out (LRC dropped), Field 13 with 9F39 = 07, EFX approved 00 with the balance
    1.4 s after connect, register answered 8 s after its request, journal row written, receipt
    last-4 matches the card. The first tap this app has ever sent to a processor.
  - Register-driven **tap sale** $10.00: terminal fee $3.50 applied, chip amount $13.50, EFX
    approved with a reference number, register reply carries the applied fee, journal row
    written, receipt printed with matching amounts.
  - Both transactions shared the one register slot correctly: no late answer, no watchdog.
  - No errors or warnings in the log between or after the tests; the six-minute health checks
    ran as before.
- **Not exercised on a terminal before shipping** (shipped on the user's call with the above):
  a walk-up tap from the terminal menu (same card and host path as the register flows; only
  the amount entry differs); swipe from the register (`MSR_NA`); abandoning the PIN pad
  (`user_cancelled`); an inserted chip as a regression check; wrong PIN then right PIN on a
  register sale (`POS-14`); a POS command during a walk-up (`terminal_busy`, `TXN-01`); a
  Mastercard tap (`TAP-02`). Run these on the next bench session; an inserted chip first.

### Upgrade notes

Plain-install push from CasHUB. No parameter changes, no configuration migration.

---

## 6.2.11 — 2026-10-01 · PR #7 · base 6.2.10 · versionCode 73

### Highlights

**Detail Report.** Ellipsis ▸ **Detail Report** prints every approved withdrawal in the current
batch, one block each, followed by a summary — modelled on the sample receipt, laid out for our
32-column printer. Behind it the terminal now keeps a **transaction journal**: one row per
finished transaction (approved, declined, cancelled, balance inquiry), walk-up and POS alike.
The log table existed since the first builds but nothing ever wrote to it. Batches are
**terminal-owned**: batch 001 opens on first use, a successful Close Batch closes it and opens
the next, and the batch number now prints on the Close Batch and Host Totals receipts too.
Spec: `docs/superpowers/specs/2026-10-01-detail-report-design.md`.

### What operators and customers will notice

- **Ellipsis menu** has a third entry, Detail Report. Same gate as Host Totals: a confirm
  dialog that names the batch, the approved count and the total since the batch opened — no
  PIN. **Print**, **View** (on-screen, also used automatically when the printer is out of
  paper), or Cancel.
- **Detail lines** are approved withdrawals only: card last four, CWDR, card type (DB/CR), entry
  mode (C chip / T tap / S swipe), our sequence number; a clerk / invoice line for register
  sales that carry them; AUTH ("--" when the host sent none) and REF; AMT, FEE, TIP (always
  present, $0.00 until tips ship) and TOTAL.
- **Summary** by card type: withdrawals count and amount, fees, tips, total; then counts of
  declined, cancelled, balance inquiries and reversed. A withdrawal the processor **reversed**
  counts under Reversed whatever the terminal recorded for it (approved, or timed out before
  the answer), and leaves the money totals. A cancel with no host contact at all (PIN pad
  cancel, three bad swipes) counts under Cancelled. Footer: "Terminal record - processor
  totals govern".
- **Close Batch** and **Host Totals** receipts show `Batch #: 00N`.
- **Admin → Clear Transaction History** (Super) now does something: it deletes the rows of
  closed batches and never touches the open batch.
- **Customer disclaimer** (`DIS-01`): tapping Withdrawal or Balance Inquiry on the main menu
  first shows "DISCLAIMER — This transaction may incur additional fees from your bank. Contact
  your bank for further details." with an **OK** button and a plain **Cancel** link beneath it.
  OK continues into the usual flow, Cancel returns to the menu. Walk-up only; register-driven
  POS sales never pass through the menu. Wording lives in the string resources.
- Nothing changes on the wire or in CasHUB.

### Fixes / changes

**Reporting (`RPT-01`)**
- `atm/report/DetailReport` + `ReportRow` (pure, 11 tests written first): layout, amounts up
  to $99,999.99 within 32 columns (the TOTAL column shifts one character at $10,000+), empty
  batch, reversed exclusion, credit group, long clerk/invoice wrapped onto two lines,
  three-digit counts.
- `atm/TransactionJournal` records at the single completion point of the transaction thread
  (`JournalOutcome` mapping tested first); `GlobalPara.atmSequenceNumber/atmClerkId/atmInvoiceNo`
  carried from the request builder and the POS executor and cleared once consumed; an accepted
  reversal marks its row by the shared pre-send reversal id (never by the per-session sequence
  number, which restarts at 1 on every app start).
- Review pass (fresh reviewer, 2026-10-01): reversal identity keyed on the pre-send id; Clear
  History button made reachable; no-host-answer cancels classified as Cancelled; fresh paper
  check before printing the report; report refused while a transaction is running; clerk and
  invoice never clipped; three-digit counts; chronological order across restarts.
- `TransactionLogManager` schema v2 with a **data-preserving migration** (the old `onUpgrade`
  dropped the table), `batches` table, batch queries, retention of the last 20 batches at close
  (`BatchMath`, tested).

### Known issues and deferred

- Reprint of a previous batch (the store keeps 20; no menu entry yet). Sending the report to
  MyView. Tips (column reserved).
- `REV-02`, `POS-12`, R2, `HOST-14`, `LOG-01`, `TEST-01` — unchanged.

### Verification

- `DetailReportTest` (11), `BatchMathTest` (3), `JournalOutcomeTest` (7) — all RED before the
  code. Full suite 262 tests; the 3 pre-existing `TEST-01` failures only.
- Device (terminal …680, debug build of a64dfb9, 2026-10-02, operator-run): balance inquiry →
  journaled `BALANCE_INQUIRY/APPROVED seq=1 batch=1`; withdrawal $10 + $3.50 → journaled
  `WITHDRAWAL/APPROVED seq=2 batch=1` under its pre-send reversal id; Detail Report printed;
  Host Totals printed; Close Batch → "Batch 1 closed; batch 2 opened", close receipt printed.
  Disclaimer verified from the view hierarchy (OK → amount screen, Cancel → menu). Not yet
  exercised on hardware: POS sale clerk/invoice line, a decline and a cancel on the report,
  Clear History, a reversal moving its row to Reversed, the out-of-paper fallback.

### Upgrade notes

- Installs in place over 6.2.10; the journal database migrates in place. Batch 001 opens the
  first time the journal or the report is touched after the update.

## 6.2.10 — 2026-10-01 · PR #6 · base 6.2.9 · versionCode 72

### Highlights

**Cellular support, managed from CasHUB.** A terminal with a SIM already transacts over LTE
with no app change (verified 2026-10-01 on an AT&T SIM: key download, POS and host traffic
over cellular). What 6.2.10 adds is the operability around it: the **APN can be pushed as a
CasHUB parameter** through Castle's settings service, the Admin screen gets a **Network card**
showing what the terminal is actually using, and the status strip stops showing a frightening
0% when the OS reports no battery.

### What operators and customers will notice

- **CasHUB keys** `apn` (required), `apn_name`, `apn_user`, `apn_password`, `apn_auth_type`,
  `apn_protocol`. Same rules as every other key: absent means untouched, a bad value is logged
  and ignored, applied at boot and live on a push. Apply-and-report, no automatic rollback
  (decision D9): units are provisioned on WiFi and a SIM unit keeps WiFi alongside, so a wrong
  APN is always correctable from CasHUB.
- **Admin → Network** (read-only): transport in use (WiFi / Cellular / none, with "no
  internet" when unvalidated), SIM carrier, registered network, data state, signal bars, APN
  in use, the last CasHUB APN push and its outcome with time, and "Battery: NOT PRESENT"
  when the OS says so.
- **Status strip** shows "No batt" instead of 0% when the OS reports no battery present.
- **Admin → WiFi Configuration:** Connect WiFi and Refresh Status are stacked and the same
  size; a **WiFi on/off toggle** sits beside Connect. The toggle shows the radio's real state,
  switches it through Castle's settings service, and asks first when WiFi is the terminal's
  only connection (no cellular data), since turning it off takes the unit offline.

### Fixes / changes

**Admin (`ADM-08`)**
- WiFi section rearranged as above; the toggle snaps back and toasts if the settings service
  refuses; both tiers.

**Network (`NET-01`, `NET-02`, `NET-03`)**
- `net/ApnParams` (pure, tested first) parses and validates the keys; the password is masked
  in every diagnostic dump and never logged.
- `net/ApnApplier` reads the current APN from `CTOS.CtSettings`, skips when nothing material
  differs, otherwise writes the entry for the SIM's MCC/MNC (`setApn3`, falling back to
  `setApn`), selects it and enables mobile data; outcome persisted and logged as
  `APN apply applied|unchanged|failed: …`.
- `CasHubParams` routes the keys to the applier and keeps them out of the host-config
  payload and the KMS-II backup.

### Known issues and deferred

- The first APN on a cellular-only unit must still be set at staging (CasHUB cannot deliver
  the parameter to a terminal with no connectivity). Deployment note.
- Registration reject cause is not shown on the card (needs `READ_PHONE_STATE`, a runtime
  grant); the Data state line is the practical signal.

### Verification

- `ApnParamsTest` (9) — written before the class: defaults, full set, auth/protocol fallbacks,
  blank/illegal APN, other keys without `apn`, change detection, masking.
- Full suite 241 tests; the 3 pre-existing `TEST-01` failures only.
- Device: pending — on the AT&T unit: push `apn=BROADBAND` → log `APN apply unchanged`;
  push `apn_protocol=IPV4V6` → `setApn3 rc=…`, `APN apply applied`, LTE data still connected;
  Network card shows Cellular / AT&T / connected / APN in use; strip shows "No batt" while the
  pack is out; WiFi toggle off (confirm shown with the SIM out, no confirm with LTE up) and on
  again, Connect and Refresh the same width.

### Upgrade notes

- Installs in place over 6.2.9. WiFi-only terminals are unaffected.

## 6.2.9 — 2026-09-30 · PR #5 · base 6.2.8 · versionCode 71

### Highlights

**The terminal no longer edits, or names, its processor.** Host settings, fee configuration
and withdrawal limits are now managed only through CasHUB and shown read-only in Admin for
both tiers. The processor appears as a short code (E1, S1, D1, F1, C1), never by name, and
the host address is not shown at all — only the code, the port and the terminal ID. The
single host action left on the terminal is **Request New Working Key**, available to Admin
and Super Admin alike. Test Connection and Download Keys are gone (Download Keys performed
the same key download as Request New Working Key).

### What operators and customers will notice

- **Admin → Fee Configuration / Withdrawal Limits / Host Settings** are read-only cards
  labelled "Managed centrally via CasHUB". Nothing there can be typed or saved; a CasHUB push
  changes them (live, or at the next boot).
- **Host Settings** shows `Processor: E1 · Port 9020 · TLS` and `Terminal ID: MP001194`
  (full ID, since field techs quote it). The host address is never displayed.
- A terminal that CasHUB has never provisioned shows **"Awaiting configuration from CasHUB"**
  in red instead of an empty form, and Request New Working Key refuses with the same message.
- **Save Settings** now saves only the POS-mode section.
- Nothing changes for customers, for the CasHUB parameter values (they stay `EFX`,
  `SWITCH_COMMERCE`, …) or for the wire.

### Fixes / changes

**Admin screen (`ADM-06`, `ADM-07`)**
- Removed the on-terminal write path for host, fee and limit values (the Admin prefs
  `processor_index`, `host_address`, `fee_*`, `limit_*` keys are no longer written; boot
  reads `atm_host_settings` / `atm_settings` as before, then CasHUB overrides). `updateGlobalPara`
  and the spinner index conversions are gone, so the Admin screen can no longer overwrite a
  CasHUB value with a stale widget state.
- `ProcessorLabel.codeFor(processorType)` — display mapping; unknown → `--`.
- TLS is always on (there was a checkbox; every processor uses TLS).

### Known issues and deferred

- POS-mode section still editable on the terminal (also CasHUB-managed since 6.2.7) — lock
  it the same way if wanted.
- `REV-02`, `POS-12`, R2, `HOST-14`, `LOG-01`, `TEST-01` — unchanged.

### Verification

- `ProcessorLabelTest` (3) — written before the class: codes, case/whitespace tolerance,
  unknown → neutral. Full suite 232 tests; the 3 pre-existing `TEST-01` failures only.
- Device (terminal …680, debug build of 524a375, 2026-09-30): boot applied the CasHUB host
  and POS parameters, host service initialized, POS connected; Admin cards, processor code,
  no host address and Request New Working Key checked by the operator ("6.2.9 looks good").

### Upgrade notes

- Installs in place over 6.2.8. Terminals already provisioned from CasHUB need nothing. A
  terminal that was configured only by hand in Admin keeps working on its persisted values
  but can no longer be changed on the terminal — push its parameters from CasHUB.

## 6.2.8 — 2026-09-25 · PR #4 · base 6.2.7 · versionCode 70

### Highlights

**Amount screen changes.** The preset buttons are now **$10, $20, $40, $60, $100, $200**
($500 removed, $10 added, still ascending), and a preset outside the terminal's configured
limits is greyed out instead of failing when tapped. **Custom amounts round up to the next
multiple of the minimum.** The configured minimum is also the step: with a $10 minimum,
$12.50 becomes $20 and $5 becomes $10; $20 stays $20. Previously an entry under the minimum
was refused and anything in range went to the host exactly as typed, cents included. The
rounding was pulled out of 6.2.7 because that build had already shipped to terminals when
the rule was decided.

### What operators and customers will notice

- **Preset buttons:** $10 · $20 · $40 · $60 · $100 · $200. A site with a $20 minimum
  sees the $10 button greyed; a site with a $100 maximum sees $200 greyed. Presets are
  exact and never round.
- **Amount screen, custom entry:** the rounded amount is what the screen shows, with a
  brief "Rounded up to $20.00 (withdrawals in $10.00 steps)" note. The customer still
  presses Continue. The maximum still applies to the rounded amount.
- **POS-driven sales:** the register sends the cash amount; the terminal adds its own fee
  and tells the register the applied surcharge and total. Preset/rounding rules do not
  apply to register amounts.

### Fixes

**Money handling (`CENTS-01`, `FEE-01`, `FEE-02`, `BI-01`)** — found while reading the terminal log after the
amount-screen work; all three were in the shipped 6.2.7 and earlier.
- **Dollars-to-cents conversions rounded, not truncated.** `(int)(2.95 * 100)` is 294 in
  binary floating point, so a $2.95 fee reached the host as $2.94 while the receipt said
  $2.95; the same cast sat under the chip amount, the host amount and the surcharge. All of
  them now go through `Money.toCents` (rounds) and the receipt strings are derived from the
  same integers, so screen, receipt, chip and wire can no longer disagree by a cent.
- **The surcharge on the wire is the fee the receipt shows.** It was always the configured
  *flat* fee, even when the terminal is in percentage-fee mode and even for a POS sale whose
  surcharge came from the register. Now it is taken from the fee already shown to the
  customer, with the fee configuration as the fallback.
- **POS sales: the fee is the terminal's (decision D7).** A register no longer has to send a
  surcharge, and one it does send is never applied; the terminal's own fee configuration
  (flat or percentage, pushed via CasHUB) sets the fee exactly as for a walk-up, and the
  reply to the register now reports the surcharge actually applied plus `total_cents`.
  This also makes the chip amount identical for both paths (amount + fee), closing the
  EMV-01 question.
- **A balance inquiry's chip amount is always zero.** It was read from a hidden legacy field
  on the transaction page, which held 0 or $10.00 depending on when the screen had been
  pre-created, so the cryptogram amount for a balance inquiry varied between runs. The
  request to the host was always $0 and was approved either way.

**Amount entry (`AMT-01`, `AMT-02`)**
- `AmountRounding` (pure, cents arithmetic; the dollar overload converts through cents so
  binary-double noise cannot pick the wrong step) applied in the custom-amount dialog.
- `AmountPresets` is the single source of truth for the six preset buttons (labels, click
  amounts, order) and for whether a preset is offered under the current min/max; the
  screen re-applies the limits every time it is shown, so a CasHUB limit change takes
  effect without a restart.

### Known issues and deferred

- MyView alert and remote resolve for a pending reversal (`REV-02`), POS/SYS release switch
  (`POS-12`), host-layer robustness (R2), `HOST-14`, `LOG-01`, `TEST-01` — unchanged.

### Verification

- `AmountRoundingTest` (6) — written before the helper: below-minimum, between steps, exact
  multiples, non-whole-dollar minimum, no usable step, float-drift safety.
- `AmountPresetsTest` (5) — written before the class: the exact ascending list, below-min
  and above-max presets not offered, non-positive limits hide nothing.
- `MoneyTest` (5) — written before the class: rounding of awkward values ($2.95, $1.15,
  $4.35, 10 + 0.3), flat and percentage fees in cents, formatting, and receipt/wire agreement.
- `PosSaleFeeTest` (3) — written before the class: terminal fee governs whatever the register
  sent (flat and percentage), mismatch flagged for the log, chip amount = amount + fee.
- Full suite 229 tests; the 3 pre-existing `TEST-01` failures only.
- Device (terminal …680, 2026-09-25, debug build of 7c7b437): balance inquiry logs
  `strAmount=0` (was 0 or 1000 before); withdrawal via a custom amount that rounded up to
  $10 → chip 1350, host `amount=1000 surcharge=350`, receipt $10.00 / $3.50 / $13.50 —
  all one set of numbers; approved, pre-send reversal record cleared on approval; six
  preset buttons in two rows, all active at the $10 minimum. 2026-09-27 via the MyView
  proxy (CasHUB `pos_enabled=true` applied at boot): POS sale with no register surcharge →
  terminal fee applied (`surcharge(applied)=350`), host `amount=1000 surcharge=350`, approved,
  reply `surcharge=350`, receipt $10.00 / $3.50 / $13.50; POS balance inquiry approved with chip
  amount 0; batch close (host totals + reset) printed. Still to run: custom $501 → "Amount too
  high", a $20 minimum greying the $10 button, and the 6.2.7 reversal path.

### Upgrade notes

- Installs in place over 6.2.7 (same signing key). No settings change; the step is the
  existing `min_amount` parameter.

## 6.2.7 — 2026-09-24 · PR #3 · base 6.2.6 · versionCode 69

### Highlights

**A stuck reversal no longer anchors the terminal.** A field terminal running 6.2.6 sat for
weeks refusing every customer with "processing pending transactions" and printing
"REVERSAL IN PROGRESS" on strangers' receipts, because one reversal record the host kept
rejecting was retried on every customer, forever. 6.2.7 replaces that behaviour with a
policy: customers are held only while a reversal is actually being drained; once its
retries are exhausted the terminal trades again, shows a service-required banner, and keeps
retrying that record in the background (every 15 minutes, on network recovery, at boot).
Only a *pattern* — two failed records — takes the terminal out of service. The Admin screen
now shows each record with its attempts and the host's last answer, with per-record
**Retry now** and a Super-only **Resolve** that requires a reason and keeps the record in
history. "Clear All Pending" is gone.

**POS mode can now be configured centrally.** The three POS-mode settings — on/off, proxy
URL and terminal access key — are CasHUB parameters, entered in CasHUB by TFI operations
exactly like the terminal's host parameters, and a pushed change takes effect on the
terminal immediately (the POS connection restarts; no reboot). This closes the gap behind 6.2.6's
ADM-05: the POS flag is centrally owned instead of living only in an on-terminal checkbox.

### What operators and customers will notice

**Reversals**
- **Customers wait only while a drain is running** ("Please wait — processing pending
  transactions"). After the drain gives up on a record, the next customer transacts
  normally.
- **Bottom banner:** "SERVICE REQUIRED — a prior transaction is awaiting reversal.
  Transactions continue." while one failed record exists; "OUT OF SERVICE — pending
  reversals. Contact TFI." at two. It shares the banner with the out-of-paper notice.
- **Out of service is recoverable in the field:** a background retry that succeeds, an
  Admin **Retry now** that succeeds, or a Super-admin **Resolve** brings the failed count
  under two and the terminal returns to service on its own — no reboot, no reinstall.
- **Admin → Reversal Management** lists each pending record: time, sequence, amount,
  status, attempts, last attempt, RRN and the host's last response (for example
  `host responded 06 (…)` or `host unreachable (reconnect failed)`), plus the gate state.
  **Process Pending Reversals** now reports *why* a record failed, not just a count.
- **Resolve (Super admin only)** removes a record without sending it. A reason is
  required and is kept in the reversal history and journal with who resolved it. Use it
  only after the processor confirms the original was declined or already reversed.
- **Receipts** show the REVERSAL block only for the customer's own transaction. Progress
  for an older record never reaches another customer's receipt again.

**POS mode configuration**
- **CasHUB can turn POS mode on or off and set the proxy URL and access key** per
  terminal, entered manually in CasHUB like the host parameters. Absent keys leave the terminal's local value alone, exactly as the host
  settings behave; CasHUB wins for any key it carries, at every boot and on a live push.
- **A pushed change applies live.** The terminal's POS connection restarts on the new
  settings within seconds. If a register transaction is in flight at that moment, the
  restart waits for it (up to 60 s) so the register still gets its answer.
- The Admin screen's POS section shows the pushed values (it reads the same store).
- Nothing changes for walk-up-only terminals.

### Fixes

**Reversals (`REV-01`)**
- Gate decisions come from one place (`ReversalGatePolicy`): FAILED records no longer
  count as drainable for the customer gate, so a rejected record is not retried on every
  customer; the post-transaction drain attempts active records only.
- After exhaustion the terminal returns to READY (trade-and-alert) instead of a permanent
  `OUT_OF_SERVICE` that only a restart cleared. Safety stop at two FAILED records; lifted
  automatically when the count drops back under two.
- Background retry schedule for FAILED records (15 min, network recovery, boot, Admin),
  never on a customer's transaction; one drain at a time on the drain executor (the old
  Admin/boot path ran its own thread and could race the drain).
- The host's actual answer (response code / connection error) is stored on the record as
  its last error and shown in Admin; previously only "All 5 retries exhausted".
- A record left in PROCESSING by a crash or power cut mid-drain is drained at the next
  opportunity instead of being orphaned (it was neither drainable nor counted).
- Operator alerts no longer route through the transaction error path (which failed the
  current transaction and could answer the POS); they log and drive the banner.
- Per-record `Retry now` and `Resolve` (reason required, Super only) replace `Clear All
  Pending`; resolutions are journaled (`resolve` event) and visible in history.

**Configuration**
- `pos_enabled`, `pos_proxy_url`, `pos_terminal_access_key` are recognised CasHUB
  parameters (`CFG-01`). `pos_proxy_url` must be `wss://` or `ws://`; an invalid value is
  logged on the terminal and ignored rather than breaking the connection.
- The `cashub` CLI knows the new keys (no "unknown key" warning).

### Security / PCI

- The terminal access key is a bearer credential. It is kept out of the host-config path
  and the KMS-II backup, never written to the log, and masked in the parameter diagnostic
  dump. Treat CasHUB parameter manifests that contain it as secrets.

### Known issues and deferred

- POS/SYS manual release switch (`POS-12`) — on hold; will be 6.2.8 when resumed.
- MyView alert and remote resolve for a pending reversal (`REV-02`) — 6.2.8. Until then the
  terminal's banner and the Admin screen are the only signals.
- Host-layer robustness (backlog R2), `HOST-14`, `LOG-01`, `TEST-01` — unchanged from 6.2.6.

### Verification

- `ReversalGatePolicyTest` (10), `ReversalProgressTest` (4), `ReversalRecordHistoryTest`
  (3) — written before the code: gate outcomes incl. the safety stop and its precedence
  over a running drain, status classification (PROCESSING-after-crash), receipt scoping of
  progress messages, resolved-with-reason history entries.
- `PosParamsTest` — 10 JVM tests written before the parser: boolean/URL/key parsing,
  invalid values ignored with a reason, change detection, access-key masking.
- Full suite 210 tests; the 3 pre-existing `TEST-01` failures only.
- Device: pending — (1) reversal: pull WiFi during "Online Processing…" on a withdrawal,
  confirm the record promotes, the drain runs once on the next customer, the banner
  appears after exhaustion and the next customer transacts; retry from Admin after WiFi
  returns and confirm the banner clears; (2) CasHUB: push the three POS keys to terminal
  …680, confirm `Applied CasHUB POS config` and a fresh `POS connected` on the new URL
  without a reboot; then a register balance inquiry.

### Upgrade notes

- CasHUB plain-install push of `S1FP-TFI-v6.2.7.apk`. No configuration migration.
- To move a POS site under central control, push `pos_enabled`, `pos_proxy_url` and
  `pos_terminal_access_key` for that terminal once; from then on the terminal follows
  CasHUB. Sites not pushed keep their local settings.

---

## 6.2.6 — 2026-09-18 · [PR #2](https://github.com/toddb-amt/Castle-Triton/pull/2) · base 6.2.5 · versionCode 68

### Highlights

The go-live hardening release. A full pre-release code review of the host/network layer,
the transaction thread, the admin screen, key handling and the POS proxy client produced
46 findings; the 16 that affect money, availability or PCI are fixed here, each as its own
commit, plus four more found during the on-terminal verification pass. The recurring
"terminal ends up in a bad state after a network blip" behaviour had specific causes in the
host layer — all four are fixed. Card data no longer appears in logs. POS mode survives an
admin Save. Also carries the two-tier admin access and the toolbar WiFi/battery indicators
that were verified on device before the review.

### What operators and customers will notice

- **Admin has two PINs.** The Super Admin PIN unlocks everything. The Normal Admin PIN
  unlocks Reversal Management, Transaction History, WiFi Configuration, Diagnostics and
  *Request New Working Key*; the other sections stay visible but greyed out. The "Change
  Default PIN" prompt is gone — PINs are managed by TFI only.
- **Toolbar shows connectivity and power:** WiFi fan or cellular bars (whichever transport
  is active), battery level with percentage, and a bolt while charging.
- **Cancel during "Online Processing…" no longer drops to the menu.** Once the request is on
  its way to the processor the screen shows *"Please wait — finishing transaction…"* and
  then the real result. Cancel still works instantly before a card is presented.
- **Clear All Pending reversals is Super Admin only** — a Normal admin tapping it gets
  "Super Admin only".
- **A mistyped admin PIN after a previous lockout no longer re-locks the terminal
  immediately.** The counter resets when a lockout is served.
- **POS mode stays on.** *Request New Working Key*, *Test Connection* and *Download Keys*
  no longer rewrite the POS-mode setting; only the Save button does, and only for a Super
  Admin (the POS section is greyed for Normal).
- **Logs are safe to share with support.** PAN, Track 2 and PIN blocks are masked or
  reduced to byte counts everywhere.

### Fixes

**Host / network — why a network blip could leave the terminal in a bad state**
- A connect failure (host down, TCP timeout, TLS failure) created a reversal for a request
  the host never received; the reversal could never match, and after 15 failed attempts the
  terminal put itself **out of service**. Reversal is now armed only after the connection is
  up. `HOST-01`
- If the host closed the socket after responding *without* sending EOT (what a MUX restart
  looks like), an **approved withdrawal was reversed**. The post-response handshake can no
  longer fail the transaction under any exception. Two regression tests added. `HOST-02`
- The TLS handshake had no timeout; a peer that accepted the connection but never answered
  wedged the transaction thread permanently ("Transaction already in progress" until
  restart) and could pin the key-download lock for the life of the process. `HOST-03`
- A socket left open by the 6-minute health check was reused for the next customer's
  request although the host had already closed it — the request went into a dead pipe and
  produced a bogus reversal. Every transaction now opens a fresh connection and every host
  operation disconnects when done. `HOST-04`

**Transaction**
- Cancel during the host call left the SDK thread running under an idle screen; a second
  customer could start a second SDK thread (the CTOS-service crash class), or the
  "cancelled" request completed and moved money after Cancel. The terminal now stays busy
  until the thread exits, a request committed to the host runs to completion, and a cancel
  before send is honoured at the last safe point. `SDK-01`

**Admin**
- Clear All Pending could be re-enabled for a Normal admin by a status refresh after
  *Process Pending Reversals*; the action itself now checks the tier. `ADM-01`
- Failed-attempt counter never reset after a lockout → permanent one-strike lockout. `ADM-02`
- Greying forced hidden controls visible (both fee layouts at once; Clear buttons with
  nothing to clear). `ADM-03`
- Implicit saves persisted the POS-mode checkbox — a stray tap on the long Admin page
  followed by *Request New Working Key* silently turned a POS-site terminal into a walk-up
  ATM until someone noticed. `ADM-05` *(found during the device pass)*

**Security / PCI**
- The "masked" clear PIN block written to the log exposed the PIN length and first two PIN
  digits (ISO Format-0 nibbles 0–3 are not covered by the PAN mask). Encrypted PIN blocks,
  key parts and a known-plaintext ciphertext under the master key were also logged. All
  removed or reduced to KCV / byte counts. `SEC-01`
- Clear Track 2 (full PAN, expiry, service code) appeared in the transaction log on every
  transaction, in 25 lines plus EMV TLV dumps and the reversal-path message dumps. New
  `LogMask` redacts PAN / Track 2 / cardholder-name values inside TLV and STD1 messages
  while keeping the rest of each dump readable. 11-vector test. `SEC-02` *(found during
  the device pass)*

**POS (proxy) — required because go-live units are cashier-driven POS installs**
- Stale-socket close events could drive the reconnect state machine, opening a second
  socket beside a healthy one; with one binding per TSN that meant a `bind_conflict` and a
  5-minute park during network trouble. Superseded sockets are now ignored and only one
  socket is ever live. `POS-01`
- After any admin Save / Test Connection / Request New Key that rebuilt the host service,
  the POS stack stayed bound to the dead one — every register command answered
  `host_unreachable` until a reboot. The stack now restarts with the host service (~4 s). `POS-02`
- A register sale arriving while a customer was mid-transaction overwrote the customer's
  amount and could receive the customer's approval. Refused with `terminal_busy` while any
  transaction is live. `POS-03`
- A reversal with nothing to reverse left the register waiting until timeout and the next
  unrelated host error was reported against a dead flow. Answered immediately; one reversal
  at a time. `POS-04`
- A malformed connection URL from the proxy could crash the process (taking the walk-up
  fallback down with it); a thrown exception inside the reconnect or supervisor task killed
  the safety net permanently. Both paths are now guarded. `POS-05`
- The 180 s result watchdog was shorter than a legitimate slow transaction; when it fired
  first, the real approval was dropped (customer debited, register told "error", no
  reversal). Now 300 s. `POS-06`
- Every POS reply is now logged (`POS flow=… → approved / declined / error`) and a reply
  that could not be sent because the proxy socket was down is a warning instead of a
  silent drop. *(found during the device pass)*

### Known issues and deferred

- **POS/SYS release switch (6.2.7, before go-live).** In POS mode the customer screen is
  still usable alongside the register; a PIN-gated bottom-bar switch between POS-locked and
  walk-up mode is designed (`POS-12`, backlog section R1-SWITCH) and ships next.
- **Host-layer robustness (6.2.8, after go-live):** key work shares the transaction
  executor, timeout budget doesn't nest, one socket driven from several threads, hostname
  verification for TLS (needs processor cert SANs confirmed first) — backlog section R2.
- EFX answers every 6-minute Type 89 health check by closing the socket; harmless since
  `HOST-04`, but a wasted connection every 6 minutes. `HOST-14`
- At current log verbosity the terminal's default 256 KiB log buffer holds ~15 minutes.
  Support: run `adb logcat -G 16M` before reproducing anything. `LOG-01`
- Three unit tests fail at 6.2.5 and still do — stale expectations, not regressions. `TEST-01`
- Admin PINs are fixed in code by decision; rotating them requires a build. `D1`

### Verification

Terminal `0000195250201680` (EFX, TLS, MKSK), debug build, 2026-09-18:

- Approved walk-up withdrawal on a fresh socket (1.5 s round trip), receipt printed.
- Cancel 0.7 s after the request hit the wire: refused, stayed on page, approval shown.
- Zero raw PAN / Track 2 / PIN block in logcat across all transactions.
- Normal admin → Request New Working Key: key downloaded, POS-mode setting untouched.
- POS from the register: sale approved (`rrn 383900000005`, register answered 5 ms after
  the host); sale cancelled at the terminal → register answered `user_cancelled`; two
  host-service rebuilds (TID edit + revert) → POS stack restarted each time → register
  balance inquiry approved against the rebuilt service; WiFi off 3.5 min → back-off
  1/2/4/8/16/30 s, one socket at the end, no `bind_conflict`, reconnected 0.4 s after the
  network returned.
- Not staged: a register sale arriving mid customer flow (`POS-03` guard), reversal with
  nothing to reverse (`POS-04`), the watchdog (`POS-06`), a misbehaving host for
  `HOST-01/02/03` (HOST-02 has regression tests), Clear Pending with reversals pending
  (`ADM-01`). All code-verified.
- Unit suite: 183 tests; 3 pre-existing failures (`TEST-01`).

### Upgrade notes

- Install via CasHUB **plain-install** push of `S1FP-TFI-v6.2.6.apk` (not "Reboot Install",
  which wipes settings on every boot).
- No configuration migration. Existing host settings, POS settings and the persisted
  working key carry over; no key re-download is triggered by the update itself.
- After the update, confirm on each POS-site unit that Admin → POS section shows
  **Enable POS Mode** checked (see `ADM-05`); the update does not change it, but any unit
  that lost it earlier will still be off.
- Support: if you need a log from a unit, enlarge the buffer first (`adb logcat -G 16M`).

---

## 6.2.5 — 2026-09-03 · commit `10187bf` · base 6.2.4

### Highlights
POS client no longer goes silent after a proxy restart; contactless receipts print the
correct card number.

### Fixes
**POS** — After a routine proxy restart the client presented its expired token, was
rejected, and made no further attempt for 40+ minutes; a power-cycle was the only
recovery. Any rejection at reconnect now falls back to re-registration (with 15-minute
tokens an expired token at reconnect is the *normal* case), and a stall supervisor gives
every non-connected state a deadline and force-recovers when it passes.

**Transaction** — Tap (contactless) receipts printed a wrong last-4. The Track 2 buffer
arrives in different encodings by entry mode (contactless ASCII, contact BCD) and was
parsed with BCD logic; the receipt PAN is now sourced from Tag 5A and stored masked. The
PIN block was never affected.

### Upgrade notes
Plain-install push; no configuration change.

---

## 6.2.4 — 2026-08-30 · commit `8df16e2` · base 6.2.3

### Highlights
First fixes from live testing against the MyView POS proxy.

### Fixes
**POS**
- Every register sale/balance inquiry was rejected "not connected" while manual
  transactions worked: readiness required a live processor socket, but sockets are opened
  per transaction so at idle there never is one. Readiness no longer depends on a socket.
- Cancelling a POS-driven transaction sent no reply; the proxy hung 90 s. Cancel now
  answers `user_cancelled` immediately.
- The single POS transaction slot stayed armed after a cancel — every later command got
  `terminal_busy` until an app restart. The slot is freed on cancel and a watchdog
  guarantees it cannot wedge.
- The terminal registered with the proxy under the processor TID; it now registers under
  the device hardware serial. *Coordination note:* the proxy binds the identity on first
  registration; changing it needs a binding reset on the proxy side.

---

## 6.2.3 — 2026-08-28 · commit `456de12` · base 6.2.2

### Highlights
Terminals recover on their own after the nightly reboot.

### Fixes
**Host / keys** — On a normal midnight reboot the app started before WiFi associated, the
key download failed a few times within ~3 s and nothing retried, leaving "Terminal Not
Started, try again later" until someone intervened. Boot-time key acquisition now retries
with exponential back-off (15 s → 5 min cap), and the transaction screen kicks a download
if a customer arrives without a key.

---

## 6.2.2 — 2026-08-27 · commit `1376a0a` · base 6.2.1

### Highlights
MKSK made solid on high-latency hosts (EFX through a busy MUX, 50–80 s round trips). A
seven-bug campaign around key state.

### Fixes
**Host / keys**
- PIN encryption failed with a valid key on the device: key state was per-instance and the
  component that downloaded the key was not the one encrypting the PIN. Key state is now
  process-wide, and the encrypted session key is persisted so a restart is
  transaction-ready with no wire traffic.
- Every key request makes the host rotate the working key, so "re-download to be safe"
  produced a self-inflicted ~52 s rotation loop that looked like key rejection. A valid,
  unexpired key is now authoritative and never re-requested; downloads are coalesced at one
  choke point (static lock + 30 s window); service init is idempotent for an unchanged
  config.
- A just-loaded key computed as "expired" (timestamp not persisted) → endless re-request
  loop. Timestamp + KCV + session blob are persisted together.
- In-flight authorisations were abandoned on slow hosts: timeouts set to response 120 s,
  transaction latch 130 s, readiness gate 150 s (latch must outlast the socket layer).

---

## 6.2.1 — August 2026 · base 6.2.0

### Highlights
Central configuration via CasHUB parameters (`ParameterContentProvider`), so fleet
settings are pushed rather than typed on each terminal. Versioned APK filenames
(`S1FP-TFI-v<version>.apk`) for fleet distribution; production release signing.

*Earlier history is in git (`git log --oneline` on `mksk-cfff-key`) and the development
journal `docs/CASHLESS_ATM_DEVELOPMENT.md`.*
