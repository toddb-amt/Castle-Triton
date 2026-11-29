# CasHUB parameters: hand-off to the provisioning app

Every CasHUB parameter the terminal honours must also exist in the provisioning app
(`~/Documents/TFI/CastleProvisioning`, catalogue `server/src/params/defs-seed.ts`), or merchants
cannot be given it from there. Owner rule (2026-10-28): whenever a parameter is added, renamed or
changes meaning, this hand-off is part of the release, not a follow-up.

## What the provisioning app consumes

All of it lives in that repo under `reference/terminal-app/` (read-only inputs on their side):

- Flat copies of the terminal's parameter readers: `CasHubParams`, `KmsConfigStore`, `TipPresets`,
  `TimeZoneParam`, `NotificationSoundsParam`, `AutoBatchTime`, `ApnParams`, `ReportingParams`, `AdminPinParams`,
  `PosParams`. Refreshed by `tools/provisioning-handoff.sh copy`.
- `cashub-parameters-example.txt`: one complete example payload, synthetic values only.
- `CHANGES-<from>-<to>.md`: the hand-off note, one per release that changes the key set, written by
  hand from the template below.
- One sentence in that repo's `CLAUDE.md`, in the catalogue bullet, naming the note.

The provisioning session then adds the `value(...)` or `field(...)` entry to `PARAM_DEF_SEED`, bumps
`TERMINAL_APP_VERSION` and the key count in `server/test/seed.test.ts`. Do not edit the provisioning
server or web code from this repo.

## Steps

1. `tools/provisioning-handoff.sh` lists stale reference copies and keys the app honours that the
   catalogue does not know (and the reverse). Run it before every release. `OK: nothing to hand off`
   means exactly that.
2. `tools/provisioning-handoff.sh copy` refreshes the copies. If a new reader class is added, add it to
   `READERS` (and to `APPLIERS` if it declares `static final String KEY...` constants) first.
3. Add the key to `cashub-parameters-example.txt` with a representative synthetic value.
4. Write `CHANGES-<from>-<to>.md` from the template: the table, the suggested catalogue entry in the
   file's own idiom, whether `validateValue` needs a case, the version bump, the test count.
5. Append one sentence to the provisioning `CLAUDE.md` catalogue bullet naming the note.
6. Tell the owner in the release report. The owner's customer-facing Parameter Guide (a Claude Doc)
   gets the same row.

## Rules learned

- No `defaultValue` in the catalogue for a key whose absence already means the terminal's own default.
  A definition default pushes the key to every terminal; that is how a fee default reached 46 live
  terminals for four days in October 2026.
- `KmsConfigStore.applyPayload` touches present keys only and the values persist across restarts.
  Clearing a key in the provisioning app does not revert a terminal; the opposite value has to be pushed.
  Say so in the note for every boolean or feature key.
- A terminal on an older app reads an unknown key and ignores it (`default: break`), so a value can be
  set ahead of the rollout. Say which app version first honours the key.
- Synthetic identifiers only (TEST0001, 4111111111111111, 0000000000000001) in the example and the note.

## Template for `CHANGES-<from>-<to>.md`

```markdown
# Terminal parameter changes for the provisioning app: app <to>

Hand-off from the terminal project, <date>. The catalogue is checked against app <from>
(`TERMINAL_APP_VERSION`). <to> adds/changes N keys. Reference copies refreshed from <branch, commit>.

## 1. `<key>` (app <to>, <ticket>)

Why: <one paragraph>.

| | |
|---|---|
| Key | `<key>` |
| Scope | terminal or merchant / terminal only |
| Type | boolean / number / text / select / secret, accepted values |
| `<value>` | what the terminal does |
| Absent | what the terminal does, and whether clearing reverts it |
| Shown on the terminal | Admin card line, log line |

Suggested catalogue entry (sort position):

```ts
value('<key>', '<Label>', '<Group>', '<type>', <sortOrder>, { help: '... App <to>.' }),
```

`validateValue`: needs no case / needs this case: ...

## 2. Also bump

`TERMINAL_APP_VERSION`, the key count in `seed.test.ts`, web fixtures if a test wants the key.

## 3. Behaviour the catalogue does not need to model, for context
```

## History

| Note (in the provisioning repo) | Keys | Date |
|---|---|---|
| `CHANGES-6.2.19-6.2.20.md` | `tip_presets`, `notification_sounds` | 2026-10-22 |
| `CHANGES-6.2.20-6.2.21.md` | `receipt_printing` | 2026-10-28 |
| `CHANGES-6.2.21-6.2.22.md` | `tip_rounding` | 2026-10-29 |
| `CHANGES-6.2.26-6.2.27.md` | `auto_batch_time` | 2026-11-10 |
