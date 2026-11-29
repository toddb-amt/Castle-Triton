# Reversal safety (REV-04..REV-07) and reversal banner (REV-03), in 6.2.28

Status: approved direction 2026-11-25 (owner). Ships inside 6.2.28 together with the
Network Configuration work already on `release/v6.2.28`. The release notes must call this out.

## Why

Field incident 2026-11-22 to 11-24, one terminal:

1. A $70 withdrawal (terminal sequence 70) was approved, and 14 s later the terminal reversed it (normal).
2. The terminal never accepted the reply to that reversal, so the record stayed FAILED.
3. The background retry (`REVERSAL_RETRY_PERIOD_MS`, 15 min, no cap, no expiry) re-sent the same
   Type 86 for 51 hours.
4. The switch does not match a Type 86 to the original by our F3. F3 is terminal-made (clock + sequence,
   `ReversalRequest.buildRetrievalReference`), not the host's reference. The switch applied each re-send
   to the terminal's **last** transaction.
5. Result, from the processor file: 15 other customers' completed withdrawals were reversed ($610 plus
   surcharges), on top of the one correct reversal.

Two failures combined: the terminal kept a reversal alive after newer transactions had gone out, and
it retried forever. Frontline staff also said they never know when a reversal is happening.

## Goals

- **G1 (must):** a reversal can only reach the host while its own transaction is still the last Type 85
  this terminal sent. No path (drain, 15-minute tick, network recovery, boot, Admin Retry, POS) can send a
  stale one.
- **G2:** no open-ended automatic retrying.
- **G3:** we can see what the host actually replied to a reversal.
- **G4:** frontline staff see clearly, in the middle of the screen, when a transaction is being cancelled,
  was cancelled, or could not be cancelled.
- **G5:** no "TFI" and no em dashes in on-screen text.

## Non-goals

- Changing the STD1 sequence mechanism (`SequenceCounter`). It is untouched.
- Changing what the reversal message contains (F3 etc.). The switch's matching rule is unknown; this
  design makes the terminal safe regardless of it.
- New backend reporting fields. Terminals start reporting today. Pushing reversal state is a follow-up.
- Anchoring the terminal out of service by default (owner: not by default).
- Finding out why the 11/22 reversal reply was not accepted. G3 makes the next one visible.

## Anti-goals (a failure even if it "works")

- Any reversal sent after a newer transaction left the terminal.
- A banner that tells staff what to do with cash. The owner rejected "DO NOT GIVE CASH".
- "TFI" or a phone number on screen.

## Design

### REV-08 Accept the switch's reversal acknowledgement (ROOT CAUSE, found 2026-11-25)

Bench test 2026-11-25 13:15 (debug forced reversal of an approved $10 withdrawal, live EFX switch):

- The switch answered every Type 86 within about 1 s with the same 29 bytes:
  `H0.000000 <FS> <TID> <FS> 86 <FS> 0002 <FS>`. F2 = `86`, F3 = our terminal sequence echoed as 4
  digits, F4 = **blank**.
- `ReversalResponse.isAccepted()` requires F4 = `00`, so every reply was treated as a rejection. The
  terminal sent the reversal 19 times in 2 minutes. The processor shows the withdrawal reversed.
- So the switch acknowledges a reversal by echoing it, and has never sent `00`. Every reversal from our
  terminals on this switch is misread as failed.

Fix:

- A Type 86 reply is **accepted** when F2 = `86` and F4 is blank or `00`.
- Any other non-blank F4 is a rejection, keeping that code.
- When F3 is present and numeric, it must equal the reversal's original sequence. A mismatch is logged
  and treated as not accepted.
- Tests:
  - The exact 29-byte bench reply, built from the live bytes with a synthetic TID: accepted.
  - F4 `00`: accepted.
  - F4 `12`: rejected.
  - F3 not matching our sequence: rejected.
  - Wrong F2: parse error, as today.

With REV-08 the incident would not have happened. REV-04 to REV-06 stay as defence in depth for the
case where the switch genuinely does not answer.

### REV-04 Stale-reversal guard (G1)

- **Persist the last sent sequence.** Persist the sequence number of the last Type 85 actually handed to
  the host: the "last sent sequence".
  - Write it with `commit()` at the existing `requestSentToHost = true` points, just before the bytes go
    out. There are two: withdrawal and balance inquiry, `AtmTransactionManager` around lines 452 and 660.
  - Store it in its own preferences file, not inside `SequenceCounter`, and behind a small `Store`
    interface like `SequenceCounter`'s so it is unit-testable.
- **Guard the one send path.** Every Type 86 goes through `AtmTransactionManager.sendReversalWithRetry`.
  Before writing anything, compare the reversal's original sequence with the last sent sequence.
  - **If they differ, nothing is sent.** The call returns a distinct "stale" outcome. It is not a
    connection error and not a host decline.
  - **If no last sent sequence is recorded** (fresh install, first run after the upgrade), treat it as
    stale. Better to drop an old reversal than to send it.
- **New terminal status `STATUS_STALE`.** A record that hits the guard becomes STALE.
  - It is never retried automatically, and Admin Retry is refused for it.
  - It stays on the Admin pending list as "Not sent: newer transaction" until a Super Admin resolves it.
    Resolve works as today.
  - It counts as an undelivered reversal for the safety stop (REV-06).
- **Proactive marking.** When a new Type 85 goes out, any FAILED/PENDING record for an older sequence
  becomes STALE at once, so the Admin screen and banner state are right without waiting for a send
  attempt. The guard in `sendReversalWithRetry` remains the real protection.
- **Unchanged:** a reversal for the transaction that just failed (same sequence) is still sent, as today.
  That is the case that is correct on this switch.

### REV-05 Retry cap (G2)

- **The background tick may retry a FAILED record at most 3 times** (3 background rounds, about
  45 minutes). After that it stops trying that record. It stays FAILED, with the alert, until Admin
  Retry, Resolve, or staleness.
  - The round count is stored on the record, so it survives restarts.
- **Network recovery and Admin Retry** go through the same guard. Admin Retry is a deliberate operator
  action and does not count against the 3 rounds.
- **The in-transaction drain** (up to 5 attempts with 1/2/4/8 s backoff) is unchanged.

### REV-06 Safety stop counts undelivered reversals

- `SAFETY_STOP_FAILED_RECORDS = 2` stays. It now counts FAILED + STALE unresolved records.
- **Why:** with REV-04, a FAILED record usually turns STALE at the next transaction, so counting only
  FAILED would quietly switch the safety stop off.
- **Effect:** two undelivered reversals put the terminal out of service until resolved. That is the
  anchor of last resort the owner accepted; one undelivered reversal does not.

### REV-07 Raw reply logging (G3)

- In `AtmHostConnection.sendReversal`, log the reply's field count, F2, F3 and F4 (quoted), and the
  byte length, at INFO.
- On a parse failure, log the field count and the first 5 fields.
- Reversal replies carry no card data. Never log the request's EMV field.
- The "not accepted" log line keeps the exact F4 value in quotes, so a blank is visible.

### REV-03 Reversal banner (G4, G5)

Full-width overlay in the middle of the screen (`ReversalBanner`, mock approved 2026-11-25; screenshots
in `~/Downloads/REV-03-banner-mock/`):

| State | Colour | Title | Bold line | Detail | Button |
|---|---|---|---|---|---|
| In progress | amber | CANCELLING TRANSACTION | Please wait | (none) | none, spinner |
| Cancelled | red | TRANSACTION CANCELLED | This transaction did not go through | The customer was not charged. | OK (required) |
| Not completed | red | CANCELLATION NOT COMPLETED | CALL SUPPORT | The customer may have been charged. | OK (required) |

Every state shows the amount and time of the *original* transaction ("$70.00 · 10:32 AM"). The red
states play the alert tone. The scrim blocks touches behind it.

When it shows (wired from the existing drain progress events, `ReversalProgress`):

- **In progress:** when the drain starts a record during or right after the customer's transaction.
- **Cancelled:** when that record clears.
- **Not completed:** the first time a record goes FAILED (drain exhausted). This is the "trade and alert"
  moment.
- **Background rounds and staleness are silent** (the record already alerted). The small top banner
  keeps showing while any FAILED or STALE record exists.

On-screen wording also changes for the two old out-of-service strings (`banner_out_of_service`,
`ReversalGatePolicy.MSG_OUT_OF_SERVICE`) to "OUT OF SERVICE. CALL SUPPORT." No "TFI", no em dashes.
The pending banner (`banner_reversal_pending`) becomes "A previous transaction could not be cancelled.
CALL SUPPORT."

The debug-only preview (`DebugReversalBannerPreview`, broadcast `castech.emvtxn.DEBUG_PREVIEW_REVERSAL`)
stays for bench checks. The release build has no receiver.

## Tests that must exist

- **Incident replay:** a FAILED reversal for seq 70; a Type 85 with seq 71 goes out; the 15-minute tick
  fires. Result: no Type 86 written, record STALE.
- **Same for every other path:** network recovery, Admin Retry, boot drain, and the POS
  `sendReversal(reason)` path.
- **Same sequence is still sent:** the reversal for the transaction that just failed goes out.
- **No last sent sequence recorded:** stale, nothing sent.
- **Retry cap:** the 4th background round does not send; Admin Retry still does (when not stale).
- **Safety stop:** one STALE plus one FAILED puts the terminal out of service; one alone does not.
- **Last sent sequence:** persists across a restart, and a connect failure before the write does not
  update it.
- **Banner:** state mapping from progress events, unit-tested without a device. Bench check of all three
  states.

## Release notes (6.2.28)

Lead with the reversal fix. One stuck reversal could be re-sent for days, and the switch applied each
re-send to the newest withdrawal. Explain the stale rule, the cap, the banner and the wording change.
Then the Network Configuration items.

## Settled after the builder check (2026-11-25)

1. **Same-sequence re-sends.** Evidence from the processor file: the $70 reversal (seq 168 at the switch)
   was sent at least 5 times before the next withdrawal and posted exactly **once**. Every later
   withdrawal was also reversed at most once. So the switch reverses a given "last transaction" at most
   once, and same-sequence retries are safe.
   - *My call, for extra safety:* once the host returns a **parseable** Type 86 reply that is not
     accepted, the record goes FAILED with that code and is **not retried automatically**. The host
     answered; asking again will not change it. Only connection errors and timeouts are retried
     automatically. Admin Retry stays available while not stale.
2. **The cap covers every automatic trigger.** Background tick, network recovery and the boot drain
   (`processPendingReversalsOnStartup`) all count as rounds. Max 3 in total, then no automatic retry.
   Admin Retry and the Admin "Process Reversals" button are operator actions and do not count; they still
   pass the stale guard.
3. **A Type 87 (batch close / host totals) also makes older reversals stale.** When an 87 goes out,
   every FAILED/PENDING record becomes STALE and the last sent sequence is cleared, so nothing older can
   pass the guard. Type 88 key exchange and Type 89 health checks do not count: they are not financial,
   and a reversal for the last withdrawal is still correct after them.
4. **When the banner shows:**
   - **Shows:** after the customer's own transaction (post-transaction drain), for Admin Retry and
     "Process Reversals" (an operator is standing there), and for a register-initiated POS reversal.
   - **Silent:** the boot drain and the background rounds.
   - The drain carries a "show banner" flag from its caller.
   - Banner events go to MainActivity through a dedicated callback that the temporary listener swaps in
     `sendReversalSync` and the POS `startReversal` wrapper cannot swallow.
5. **POS stale result.** No new wire code. A stale register reversal answers with the existing
   `ERR_INVALID_REQUEST`, message "Reversal not sent: a newer transaction has completed". Partners
   already handle that code.
6. **G5 covers every reversal string a person can see:** screen, receipt status, customer messages
   (`MSG_PROCESSING`, `MSG_OUT_OF_SERVICE`, `banner_*`, the receipt status strings in
   `applyReversalStatusToReceipt`). No em dashes, no "TFI".
7. **Existing request logging.** `AtmHostConnection.sendReversal` logs the full Type 86 at DEBUG,
   including F9 (EMV). Release builds keep `Log.d`. Trim that request log to F0 to F8; never log F9.
   REV-07 then adds the reply fields at INFO.
8. **The guard must be atomic with the Type 85 writes.** One lock is shared by the two Type 85 write
   points (marker write plus send) and by the guard plus Type 86 write. A reversal can then never pass
   the guard while a newer 85 is being written.
9. **Orphaned PENDING_PRESEND records** (a crash between the pre-persist and the reply) are swept at
   startup:
   - **Its sequence equals the last sent sequence:** its 85 went out and we never saw the reply, so it
     becomes PENDING with reason timeout and is drained under the normal rules.
   - **Any other sequence:** it becomes STALE.
10. **The register path** (`sendReversal(reason)`, built by `createFromTransaction`) has blank F3, F8
    and F9 and is never persisted. The guard uses its original sequence. A test covers the case where
    `currentRequest` is a newer, never-sent request after a connect failure: it must be refused.

## Decided

- Owner: ship in 6.2.28; no anchoring by default; option A banner wording; "CALL SUPPORT", no TFI,
  no phone number.
- My call: unknown last sent sequence = stale; 3 automatic rounds; safety stop counts STALE; items 1 to 10
  above.

## Left to the builder

Names of the new class and preferences keys, where the round counter lives on the record, and how
MainActivity routes `ReversalProgress` events to the banner.
