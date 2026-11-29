# Automatic batch close (BATCH-01): design

Date: 2026-11-10. Target: 6.2.27 (branch `release/v6.2.27`, off `release/v6.2.26` @07d35bc).
Backlog: `docs/CODE-REVIEW-BACKLOG.md` BATCH-01. Design agreed with the owner 2026-10-22; confirmed
2026-11-10 ("vendors would like this option and to add a time to it ... we can do it as requested").

## Why

Cashiers who do not run Close Batch at the end of the day leave batches that span several days, so the
Detail Report and the processor's host totals no longer match a business day. The ISO partner asked for
it after the Jushi go-live call; vendors have now asked for it as an option with a time they choose.

Success: a merchant whose terminal has an auto-close time gets one batch per business day without anyone
touching the terminal, finds the close report printed in the morning, and can reprint yesterday's batch.

## Goals

1. A new CasHUB parameter `auto_batch_time` turns the automatic close on and sets its time.
2. At that time the terminal does exactly what a clerk's Close Batch does today: Type 87 with reset
   (host totals reset), then the local batch close.
3. A terminal that was off, busy or offline at that time still closes that day's batch at the next chance.
4. The Detail Report on the terminal can show the last closed batch as well as the open one.
5. Every automatic close prints its batch close report, so the merchant has it on paper in the morning.

## Non-goals

- No different times for different days, no second daily close, no "close every N hours". (Owner
  2026-11-10: the time was the whole request.)
- No settlement: on the ATM network funds move at authorization. A nightly cut in MyView is portal work.
- No change to the manual Close Batch, the Host Totals query, or the register's `settlement` command.
- No change to the STD1 sequence mechanism.

## Anti-goals (would be a failure even if the close "works")

- An automatic close that interrupts or races a customer: walk-up, register sale, reversal drain or key
  download. An 87 forces a disconnect of the shared host connection (HOST-07), so overlapping any of
  those can break a live transaction or a key download.
- Closing an empty batch every night (batch numbers that mean nothing).
- Losing transactions or pushing them twice: journal rows and the MyView push must be untouched.
- A terminal that silently stops auto-closing: the Admin card must show the setting and the last result.

## Decided behaviour

### The parameter
- Key `auto_batch_time`, terminal local time (the zone from `time_zone`), 24-hour `HH:mm`, for example
  `23:30`.
- Absent: off, the behaviour of 6.2.26 and earlier.
- `off` (any case): off. Needed because clearing a key in CasHUB does not revert a terminal (applied
  values persist; see `docs/CASHUB-PARAMETER-HANDOFF.md`). *(My call: the explicit "off" value.)*
- Anything else that is not a valid `HH:mm`: logged, current value kept (same as other keys).
- No catalogue default. Provisioning hand-off required (`tools/provisioning-handoff.sh`, example payload,
  `CHANGES-6.2.26-6.2.27.md`).

### When it fires
- Each set time is one "scheduled close", named by the date it falls on (the 23:30 of 10 Nov is the
  10 Nov close). The terminal stores the date of the last scheduled close it has dealt with (closed or
  skipped). *(My call, settles the catch-up question below.)*
- At each check: take the most recent set time that has already passed in local time. If its date is
  later than the stored date, that close is due. When the terminal is free it runs, and the stored date
  becomes that close's date, not the date it actually ran.
- So a close that slips past midnight (busy until 00:10) still runs at 00:10 as the 10 Nov close, and
  the 11 Nov close still runs at 23:30 that night. A terminal off for three days closes once, as the
  latest missed close, since all those rows are in the one open batch anyway. *(My call.)*
- Turning it on, or changing its time or the zone, never closes at once: the scheduled time that has
  already passed counts as dealt with, so pushing 23:30 at 14:00 gives the first close at 23:30 tonight.
  (Final review I1, 2026-11-10.)
- A set time just after midnight (00:15) works the same way: the 11 Nov close is due from 00:15 on
  11 Nov.
- "Free" = everything the 6.2.26 key watch treats as busy is clear (no walk-up in progress, terminal on
  the idle or main menu page, no host transaction, no reversal drain), plus no key download queued or
  running, plus no register sale in its slot. It claims the host connection the same way the key watch
  claims a key download (claim, re-check, run), so a customer or download that starts in that instant
  waits for the close or the close waits for it.
- Empty batch: the open batch has no transaction the processor answered (approved or declined by the
  host). Cancelled walk-ups and terminal-made outcomes do not count. An empty batch is not closed and no
  87 is sent; that scheduled close counts as dealt with ("skipped, batch empty"). *(My call.)*
- A manual Close Batch earlier the same day changes nothing in the schedule: if no host-answered
  transaction came in after it, the auto close finds the batch empty and skips; if some did, they are
  closed into their own batch. The manual path is not touched. *(My call.)*
- Time zone: the automatic close only runs once the terminal's zone is no longer GMT/UTC (that is, a
  `time_zone` has been applied; the system keeps it across restarts, so this is checked from the live
  zone, not from a per-process "applied" flag). Terminals ship on GMT, so 23:30 without a zone would close at about 18:30 Eastern, mid
  trading. Until a zone is applied, the Admin card says "Auto batch close: 23:30, waiting for time
  zone" and nothing fires. *(My call; provisioning hand-off says to send the two keys together.)*
- Daylight-saving days: a set time that does not exist or repeats fires once, at the first check at or
  after it. *(My call.)*
- The stored date survives an app restart, so nothing closes twice.

### What it does
1. Type 87 with reset, exactly as the manual Close Batch sends it, but through its own callback (not the
   global listener swap the manual path uses).
2. On host success: the local close (`closeCurrentBatch`), recorded as an automatic close.
3. On host failure or timeout: try again up to 2 more times, 5 minutes apart, each time only when free.
   If all fail, close locally anyway and mark that batch "host totals not reset". *(My call: 3 tries.)*
   The processor's totals then span into the next batch; the manual Host Totals still shows them.
4. Always prints the batch close report, the same slip the manual Close Batch prints, marked as an
   automatic close (owner 2026-11-10: "it should always print a receipt on auto close"). It prints even
   when `receipt_printing` is off. When the 87 failed, the slip says "Host totals not reset" in place of
   the processor's totals. A skipped (empty) batch is not closed, so nothing prints. Out of paper or a
   printer error does not undo the close: it is logged and shown on the Admin card, and the report can be
   printed later from Detail Report > Last closed batch.
5. Never shows a dialog to a customer. Logged, and the result is kept for the Admin card.

### Batch records
- The batches table gains: how the batch was closed (manual / automatic), whether host totals were
  reset, and the processor's totals from the 87 reply (counts and amounts, as the manual close slip
  prints them). Database version 4 migration; existing closed batches read as manual, reset, no
  processor totals. *(My call: keep the processor totals so the morning clerk can compare them with the
  terminal's own; the migration is hard to redo after it ships.)*
- The register's `settlement` with reset still does not close the local batch (existing gap, not changed
  here; noted in the backlog).

### Detail Report
- The ellipsis Detail Report asks which batch: "Current batch" or "Last closed batch" (the latter only if
  one exists). Then the existing Print / View / Cancel.
- A closed batch's report shows its open and close times, "Auto-closed" when it was, and the
  processor's totals from the close; or "Host totals not reset" when the 87 failed.
- Still refused while a transaction is in progress (as today).

### Admin card
- One line on the existing host or batch card: "Auto batch close: 23:30" or "Auto batch close: off",
  and the last automatic close: date, time and result (closed / closed, host totals not reset / skipped,
  batch empty).

## Constraints

- Java 8, Android SDK 31, Castle S1F4 PRO; JDK 17 for builds; plain JUnit 4 tests, pure policy classes.
- The host connection is shared and not thread-safe (HOST-07); the 87 runs on the transaction manager's
  executor like the 85 and the re-key.
- Synthetic identifiers only in tests and docs.
- The manual Close Batch path must behave exactly as in 6.2.26.

## Left to the builder

- Class and method names (a pure `AutoBatchPolicy` deciding "fire now?" from the clock, zone, set time,
  last close day, busy state and row count is the expected shape, tested like `KeyRenewalPolicy`).
- Whether the check rides on the existing 60 s key-watch scheduler or its own; how the claim is shared
  with the key download claim.
- Exact wording on the Admin card and report header, within the content listed above.
- How the last result is stored (prefs or the batches table).

## Known code facts the plan should account for

- Manual path: `MainActivity.requestHostTotalsWithReset` → `AtmHostService.requestHostTotals(true)` →
  `AtmTransactionManager.requestHostTotals` (single executor; always disconnects and reconnects).
  The query step's listener is never restored (existing bug; the auto path must not depend on it).
- Local close: `TransactionLogManager.closeCurrentBatch(Summary)`, SQLite `atm_transactions.db` v3,
  table `batches`; prunes to 20 batches unless unsent push rows exist.
- Detail Report reads only the open batch today (`MainActivity.printDetailReport`,
  `atm/report/DetailReport.render`); there is no reader for closed batch rows.
- Nothing is pushed to MyView at a batch close today (the backlog line saying so is wrong; fix it).
- Parameters: `CasHubParams.applyToConfigDetailed` → `KmsConfigStore.applyPayload` (`case` per key),
  `GlobalPara`, `AtmSettingsManager` persistence, KMS backup, apply-log line, Admin card.
