# Castle POS Integration Spec

**Status:** Draft 1.0
**Audience:** TFI Proxy team (`~/Documents/TFI/Ingenico/tfi-proxy`)
**Source of truth:** `app/src/main/java/castech/emvtxn/pos/PosWire.java` —
any change in `PosWire.java` is a breaking change to this contract.

This document defines the wire protocol between a Castle S1F4 PRO terminal
running the Cashless ATM app (in POS mode) and the TFI proxy. The proxy
exposes the same unified `/tsi/v1/payment` POS-facing API for both Ingenico
and Castle terminals; this spec is the Castle-side contract that the proxy's
`src/castle/` adapter must satisfy.

## 1. Architecture

```
┌──────────────┐    HMAC-signed REST    ┌──────────────┐    WebSocket+JWT    ┌──────────────────────┐
│   POS App    │ ────────────────────▶  │  TFI Proxy   │ ─────────────────▶  │ Castle S1F4 PRO ATM  │
│ (Flowhub,    │                        │  /castle/v1  │                     │ (POS mode enabled)   │
│  Sweed, ...) │ ◀────────────────────  │              │ ◀─────────────────  │                      │
└──────────────┘    JSON response       └──────────────┘    response env     └──────────────────────┘
                                              │
                                              │ HMAC + JWT minting + per-merchant routing
                                              ▼
                                        ┌──────────┐
                                        │ Postgres │
                                        └──────────┘
```

- **POS-facing API** (proxy ↔ POS): exactly the same surface used today for Ingenico.
- **Terminal-facing API** (proxy ↔ Castle): defined in this document.
- **Card processing** (Castle ↔ Hyosung-class processors): unchanged. The Castle
  terminal still talks directly to the configured processor (Switch Commerce / EFX
  / DNS) for the actual financial transaction. The proxy only orchestrates *which*
  transaction runs on *which* terminal.

## 2. Transport

- **Protocol:** WebSocket (RFC 6455) over TLS.
- **Framing:** text frames only. One JSON envelope per frame.
- **Encoding:** UTF-8. JSON per RFC 8259.
- **Two endpoints:**

| Endpoint   | Path                       | Purpose                                     | Auth             |
|------------|----------------------------|---------------------------------------------|------------------|
| Registration | `/castle/v1/register`    | One-shot: send creds, receive JWT           | none (creds in body) |
| Connection   | `/castle/v1/connect`     | Long-lived: transactions + events           | `Authorization: Bearer <jwt>` header |

These are paths only; the host portion is whatever the operator configures as
`PosConfig.proxyBaseUrl` (e.g. `wss://proxy.myviewonline.com`).

## 3. Envelope shape

Every frame in both directions is a JSON object with this shape:

```json
{
  "type":      "request" | "response" | "event" | "event_ack",
  "flow_id":   "<uuid v4>",
  "timestamp": "2026-05-21T14:30:00.123Z",
  "resource":  { "type": "<command>", ... },
  "error":     { "code": "<code>", "message": "<msg>" }
}
```

- `type` — required. One of the four constants. Anything else is rejected with `unknown envelope type`.
- `flow_id` — required. UUID v4. Used to correlate request↔response and event↔event_ack.
- `timestamp` — ISO-8601 UTC with millisecond precision (`YYYY-MM-DDTHH:MM:SS.sssZ`, length 24).
  If missing on the wire, decoder substitutes "now"; tolerated for robustness, but
  senders should always populate it.
- `resource` — request/response/event body. Shape depends on `resource.type`.
  Absent on `event_ack` envelopes.
- `error` — only present on `response` envelopes that failed. Mutually exclusive
  with `resource` in practice (success responses carry data; failure responses
  carry an error block).

## 4. Connection lifecycle

```
┌─────────────────────────────────────────────────────────────────┐
│ Terminal startup:                                               │
│   if PosConfig.isEnabled():                                     │
│     if JWT cached and not expired (with 60s margin):            │
│       → connect immediately with cached JWT                     │
│     else:                                                       │
│       → open /castle/v1/register, send register request         │
│       → receive JWT + connection_url                            │
│       → close registration socket                               │
│       → open connection_url with Authorization: Bearer JWT      │
└─────────────────────────────────────────────────────────────────┘
                              ↓
┌─────────────────────────────────────────────────────────────────┐
│ Steady state:                                                   │
│   - Terminal sends heartbeat event every N seconds              │
│     (N = registration response's heartbeat_interval_sec,        │
│      default 30s)                                               │
│   - Proxy sends request envelopes; terminal responds            │
│   - Terminal sends unsolicited event envelopes; proxy acks      │
└─────────────────────────────────────────────────────────────────┘
                              ↓
┌─────────────────────────────────────────────────────────────────┐
│ Disconnect:                                                     │
│   - Auto-reconnect with exponential backoff:                    │
│     1s → 2s → 4s → 8s → 16s → 30s (cap)                          │
│   - Reconnect attempt counter resets on successful open         │
│   - If proxy returns HTTP 401/403 on reconnect:                 │
│     → terminal clears cached JWT, next attempt re-registers     │
│   - Terminal failures (unknown_terminal / invalid_credentials): │
│     → terminal stops trying, fires onTerminalError              │
│     → operator intervention required                            │
└─────────────────────────────────────────────────────────────────┘
```

### 4.1 Registration request

```json
{
  "type": "request",
  "flow_id": "abc-123-...",
  "timestamp": "2026-05-21T14:30:00.000Z",
  "resource": {
    "type": "register",
    "tsn": "000195250202209",
    "terminal_access_key": "<credential provisioned via proxy admin portal>",
    "capabilities": ["sale", "balance_inquiry", "reversal", "settlement", "info", "reversal_status"],
    "app_version": "6.1",
    "device_model": "S1F4 PRO"
  }
}
```

### 4.2 Registration response (success)

```json
{
  "type": "response",
  "flow_id": "abc-123-...",
  "timestamp": "2026-05-21T14:30:00.050Z",
  "resource": {
    "status": "approved",
    "jwt": "<RS256 token>",
    "jwt_expires_at": 1747800000000,
    "connection_url": "wss://proxy.myviewonline.com/castle/v1/connect",
    "heartbeat_interval_sec": 30
  }
}
```

- `jwt_expires_at` — millis since epoch.
- `connection_url` — optional. If absent, terminal falls back to
  `proxyBaseUrl + /castle/v1/connect`. Useful for sharding.
- `heartbeat_interval_sec` — optional, default 30.

### 4.3 Registration response (failure)

```json
{
  "type": "response",
  "flow_id": "abc-123-...",
  "timestamp": "2026-05-21T14:30:00.050Z",
  "error": { "code": "unknown_terminal", "message": "tsn not provisioned" }
}
```

Registration error codes:

| Code                     | Behavior on terminal                                        |
|--------------------------|-------------------------------------------------------------|
| `unknown_terminal`       | **Terminal stops.** Operator must provision the terminal in the proxy admin portal. |
| `invalid_credentials`    | **Terminal stops.** Re-issue the `terminal_access_key`.     |
| `connection_failed`      | Transient. Terminal reconnects with backoff.                |
| `malformed_response`     | Logged. Terminal reconnects with backoff.                   |
| `invalid_response`       | Logged. Terminal reconnects with backoff.                   |
| `timeout`                | Logged. Terminal reconnects with backoff.                   |

### 4.4 A drop during a transaction (6.2.24+, with the proxy's reconnect grace)

- The proxy keeps a register's request open for 15 s after the terminal's socket drops and matches a
  response for that `flow_id` arriving on the next connection of the same TSN (proxy release 2026-11).
  Past the grace the register gets `503 terminal_disconnected_during_tx`; the proxy still records the
  late result on its transaction row.
- A final `sale` / `balance_inquiry` response the terminal cannot send (socket down) is held and sent
  again after each successful connect, unchanged apart from a fresh `timestamp` and two top-level
  fields:

  ```json
  { "type": "response", "flow_id": "<the request's flow_id>", "timestamp": "...",
    "redelivery": true, "original_timestamp": "<when the result was first produced>",
    "resource": { ...same as the first send... } }
  ```

  At most 3 sends, none after 10 minutes. An `event_ack` with the same `flow_id` stops it early. A
  duplicate is a no-op on the proxy side.
- Since the proxy release of 2026-11-03 12:19 UTC (Rev 35) the proxy acks every final `sale` /
  `balance_inquiry` response it accepts with `{"type": "event_ack", "flow_id": "<same>"}` on the socket
  that carried it: a response that answers a waiting register call, a redelivery that records a late
  result (the ack follows the database write, so it can lag a moment), and a duplicate for a flow that is
  already final. A response for an unknown flow, or another terminal's flow, is never acked. The terminal
  clears the held or watched result on the ack (and the clerk notice for it); without an ack it falls back
  to the limits above.
- From 6.2.25 a response that did go out is also re-sent this way if the socket drops within 60 s
  after it (or the app restarts in that time): a socket cut silently by the network accepts the send
  and loses it. So the proxy can see the same final response twice, the second one marked
  `"redelivery": true`.
- A deliberate close by the terminal is code 1000 with a reason: `terminal app closing`,
  `terminal host settings changed, reconnecting`, `terminal POS settings changed, reconnecting`,
  `client stopped`; `ack closing` answers a close from the proxy, `superseded` closes a socket the
  terminal replaced.

## 5. Commands (proxy → terminal request, terminal → proxy response)

### 5.1 Supported commands

#### 5.1.1 `sale` — cash withdrawal

**Request:**
```json
{
  "type": "request",
  "flow_id": "<uuid>",
  "timestamp": "2026-05-21T14:30:00.000Z",
  "resource": {
    "type": "sale",
    "amount": 5000,
    "surcharge": 250,
    "account_type": "checking",
    "tender_type": "debit",
    "invoice_no": "POS-12345",
    "clerk_id": "C001"
  }
}
```

- `amount` — **required**, integer cents, must be > 0
- `surcharge` — optional, integer cents, must be >= 0, default 0. **Advisory only (terminal 6.2.8+, decision D7):**
  the surcharge is controlled at the terminal (its fee configuration — flat or percentage, pushed via
  CasHUB), exactly as for a walk-up withdrawal. The register does not have to send it and a value it
  does send is never applied; if it differs from the terminal's fee the terminal logs a warning. The
  approved response carries the surcharge actually applied and the resulting `total_cents`.
- `account_type` — optional, `"checking"` | `"savings"` | `"credit"`, default `"checking"`
- `tender_type`, `invoice_no`, `clerk_id` — optional, passed through to host as available

**Response (approved):**
```json
{
  "type": "response",
  "flow_id": "<echo>",
  "timestamp": "2026-05-21T14:30:42.000Z",
  "resource": {
    "status": "approved",
    "response_code": "00",
    "reference_number": "RRN12345678",
    "auth_code": "AUTH99",
    "auth_date": "2026/05/21",
    "auth_time": "14:30:00",
    "account_balance_cents": 12345,
    "available_balance_cents": 12000,
    "display_message": "APPROVED",
    "amount": 5000,
    "surcharge": 350,
    "total_cents": 5350,
    "tip_cents": 0,
    "cash_back_cents": 0
  }
}
```

- `amount` — the cash amount requested (the register's sale; unchanged by the terminal)
- `surcharge` — the surcharge the **terminal** applied (its fee configuration), not the request's value
- `total_cents` — what the cardholder was charged: `withdrawal + surcharge` (6.2.8+). Up to 6.2.13 the
  withdrawal equalled `amount`; from 6.2.14 it may be larger (see the two fields below).
- `tip_cents` — **6.2.14+**: the tip the customer chose at the terminal; `0` when none or when tips are
  off for the merchant. The terminal prompts for a tip (10% / 15% / 20% / custom / no tip, 30 s idle =
  no tip) before the card prompt when the merchant has tips enabled; the register does not send a tip.
- `cash_back_cents` — **6.2.14+**: `withdrawal − amount − tip_cents`. From 6.2.14 the terminal rounds a
  sale **up to its `min_amount` step** (as a walk-up custom amount always did): a $12.50 sale becomes a
  $20.00 withdrawal and the customer receives $7.50 back. Both fields are always present on an
  approved sale (additive; the request format is unchanged).
- **Maximum (6.2.14+):** the terminal's `max_amount` applies to the rounded withdrawal. A sale whose
  rounded withdrawal would exceed it — including a sale already above the maximum — is answered
  `error amount_exceeds_maximum` with a message such as `withdrawal $510.00 exceeds the terminal's
  maximum $500.00 after rounding $490.00 up to the $30.00 step`. Nothing is charged. (Its own code,
  at the proxy team's request, so a clean business refusal is never mapped like a malformed exchange.)

**Response (declined):**
```json
{
  "resource": {
    "status": "declined",
    "response_code": "51",
    "display_message": "INSUFFICIENT FUNDS",
    "retain_card": false
  }
}
```

**Response (error):**
```json
{
  "error": { "code": "host_unreachable", "message": "TLS handshake timeout" }
}
```

#### 5.1.2 `balance_inquiry`

**Request:**
```json
{
  "resource": {
    "type": "balance_inquiry",
    "account_type": "checking"
  }
}
```

**Response (approved):**
```json
{
  "resource": {
    "status": "approved",
    "response_code": "00",
    "account_balance_cents": 100000,
    "available_balance_cents": 95000,
    "display_message": "APPROVED"
  }
}
```

#### 5.1.3 `reversal`

**Request:**
```json
{
  "resource": {
    "type": "reversal",
    "reason": "merchant_cancel"
  }
}
```

**Response (success):**
```json
{
  "resource": {
    "status": "ok",
    "display_message": "reversal complete"
  }
}
```

Reversals draw from the terminal's persisted reversal queue. The terminal does
not require a specific transaction reference — the host-side correlation is by
sequence number which the terminal already has.

#### 5.1.4 `settlement` (host totals)

**Request:**
```json
{
  "resource": {
    "type": "settlement",
    "reset": true
  }
}
```

- `reset` — optional, default false. `true` resets totals on the host (closing
  the batch); `false` is a query only.

**Response (success):**
```json
{
  "resource": {
    "status": "approved",
    "withdrawal_count": 42,
    "balance_inquiry_count": 17,
    "total_cash_dispensed_cents": 250000,
    "total_surcharges_cents": 4200
  }
}
```

#### 5.1.5 `info` — terminal status snapshot

**Request:**
```json
{
  "resource": { "type": "info" }
}
```

**Response:**
```json
{
  "resource": {
    "app_version": "6.1",
    "device_model": "S1F4 PRO",
    "tsn": "000195250202209",
    "state": "connected",
    "ready": true,
    "not_ready_reason": "",
    "pending_reversals": 0,
    "capabilities": ["sale", "balance_inquiry", "reversal", "settlement", "info", "reversal_status"]
  }
}
```

- `state` — one of `"stopped"`, `"no_credentials"`, `"connecting"`, `"connected"`, `"reconnecting"`, `"out_of_service:<reason>"`
- `ready` — true when terminal can accept a new sale/balance_inquiry
- `not_ready_reason` — human-readable explanation when `ready` is false

#### 5.1.6 `reversal_status` — count of pending reversals

**Request:**
```json
{
  "resource": { "type": "reversal_status" }
}
```

**Response:**
```json
{
  "resource": { "pending_count": 0 }
}
```

### 5.2 Explicitly unsupported commands

These commands appear in the unified POS API but the Castle ATM does not
implement them. Sending them produces a deterministic error:

| Command                | Error response                                              |
|------------------------|-------------------------------------------------------------|
| `refund`               | `not_supported`, `"command 'refund' is not supported by Castle ATM terminals"` |
| `void`                 | `not_supported`, ...                                        |
| `preauth`              | `not_supported`, ...                                        |
| `preauth_completion`   | `not_supported`, ...                                        |
| `reprint`              | `not_supported`, ...                                        |

The proxy should gate these per-terminal based on the `capabilities` list
returned at registration time (or from `info`).

### 5.3 Unknown / malformed requests

- Unknown `resource.type` → `not_supported`, `"unknown command type: <name>"`
- Missing `resource` block → `invalid_request`, `"missing resource block"`
- Missing `resource.type` → `invalid_request`, `"missing resource.type"`

## 6. Events (terminal → proxy)

Events are unsolicited messages from the terminal. The proxy is expected to
acknowledge each event with an `event_ack` carrying the same `flow_id` (the
terminal does not currently retry events; ack is for proxy bookkeeping only).

### 6.1 `heartbeat`

```json
{
  "type": "event",
  "flow_id": "<uuid>",
  "timestamp": "...",
  "resource": {
    "type": "heartbeat",
    "uptime_millis": 1747800123456
  }
}
```

Sent every `heartbeat_interval_sec` (default 30). Absence of a heartbeat for
>2x the interval should be treated by the proxy as a dropped terminal.

### 6.2 `state_change` (future use — reserved)

Will carry transitions like "out of paper", "powering down", "host connection lost".
Not yet emitted by the current terminal code.

## 7. Standard error codes

Sent in the `error.code` field. Stable identifiers — never localized; pair with
`error.message` for human-readable detail.

| Code                  | Meaning                                                          |
|-----------------------|------------------------------------------------------------------|
| `not_supported`       | Command exists in the protocol but this terminal doesn't implement it |
| `terminal_busy`       | Another transaction is in progress                               |
| `host_unreachable`    | Cannot reach the card processor (TLS, timeout, conn refused). Also sent, message "transaction in progress", while the terminal's automatic batch close (6.2.27, `auto_batch_time`) holds the processor connection: retry in a minute |
| `key_not_loaded`      | No working PIN key yet, or a key download is running. From 6.2.26 the terminal starts the download itself; retry in a few minutes (one key download can take 1 to 2 minutes on a busy host) |
| `timeout`             | Operation exceeded its time budget                               |
| `card_read_failed`    | Card insertion/swipe/tap failed                                  |
| `pin_entry_failed`    | PIN pad collection failed                                        |
| `reversal_pending`    | Cannot start new txn until pending reversals drain               |
| `invalid_request`     | Required field missing or invalid value                          |
| `amount_exceeds_maximum` | 6.2.14+: the sale's rounded withdrawal exceeds the terminal's `max_amount`; nothing charged. A business refusal: show the message to the cashier, do not retry unchanged |
| `internal_error`      | Unexpected internal failure (logged on terminal)                 |
| `unknown_terminal`    | (Registration only) Proxy doesn't recognize this `tsn`           |
| `invalid_credentials` | (Registration only) Bad `terminal_access_key`                    |
| `connection_failed`   | Generic transport-level failure                                  |
| `malformed_response`  | Server sent unparseable JSON                                     |
| `invalid_response`    | Server sent valid JSON but with missing/invalid required fields  |

## 7.1 Terminal-side declines (6.2.12+)

A `sale` or `balance_inquiry` that ends **on the terminal**, before the processor has answered,
is reported as `status: "declined"` with a `response_code` that is **not** a two-digit host
code. No funds moved and the processor holds no record of it (unless noted). The terminal
answers within a few seconds of the transaction ending and accepts the next command at once.

| `response_code`     | Meaning                                                              |
|---------------------|----------------------------------------------------------------------|
| `user_cancelled`    | Cancel pressed at the terminal, or the PIN pad was abandoned         |
| `MSR_NA`            | Card was swiped — swipe is not supported; insert or tap              |
| `MSR_FAIL`          | Swipe could not be read after three attempts                         |
| `NO_TRACK2`         | Tapped card gave no usable card data; insert the card                |
| 8 hex digits        | Card reader error code (e.g. `A0000002`); `display_message` says which step |
| `terminal_declined` | The terminal ended the transaction; reason in `display_message`      |
| `terminal_error`    | The terminal itself failed (reader not ready, internal fault)        |

`display_message` carries the same reason the terminal shows on its receipt.

**Incorrect PIN (`55`) is reported only as an outcome** (6.2.12+). The terminal re-prompts the
PIN on a host `55`, up to three attempts in all. The register is not told about a `55` that
is being retried; it receives `approved` if a retry succeeds, or `declined 55` once the
terminal has stopped re-prompting (attempt limit reached, or the customer gave up). Before
6.2.12 the first `55` was reported immediately and a later approval was not reported at all.

Before 6.2.12 these endings sent **nothing** until a 300-second watchdog released the
transaction slot and emitted `error host_unreachable` with a message beginning `watchdog:`;
commands in between were refused as `terminal_busy`. The watchdog still exists as a last
resort (a request stuck in the host layer). A frame beginning `watchdog:` should be treated as
an unknown outcome, exactly like a caller-side timeout — query before retrying.

## 8. Implementation references

| Concern                       | File                                                            |
|-------------------------------|-----------------------------------------------------------------|
| Constants (URL paths, field names, codes) | `app/src/main/java/castech/emvtxn/pos/PosWire.java` |
| Envelope codec                | `pos/PosEnvelope.java`, `pos/PosEnvelopeCodec.java`             |
| Registration client           | `pos/PosRegistrationClient.java`                                |
| Persistent connection         | `pos/PosConnectionClient.java`                                  |
| Command router                | `pos/PosCommandDispatcher.java`                                 |
| Transaction executor          | `pos/PosTransactionExecutor.java`                               |
| Host-layer adapter            | `pos/AtmHostServiceGateway.java`                                |
| Orchestrator (lifecycle)      | `pos/PosOrchestrator.java`                                      |
| MainActivity hooks            | `MainActivity.startPosModeIfEnabled()`, `MainActivity.atmTransactionEventListener` |

## 9. Versioning + breaking changes

- This spec is **Draft 1.0**. Once both sides are in production, changes
  go through normal versioning (semver) and the path prefix bumps:
  `/castle/v2/...`.
- Adding new optional response fields is non-breaking. Added so far: `surcharge`/`total_cents` on the
  approved sale (6.2.8), `tip_cents`/`cash_back_cents` (6.2.14, 2026-10-08). Top-level `redelivery`/`original_timestamp` on a redelivered response (6.2.24); also after a drop within 60 s of sending (6.2.25).
- Adding new commands is non-breaking (terminals can return `not_supported`).
- Renaming/removing fields, changing field types, or removing commands
  is breaking — bump the version path.

## 10. Testing checklist (proxy team)

When implementing the `src/castle/` adapter against this spec:

- [ ] Registration: succeeds with valid creds; returns `unknown_terminal` for
      unregistered TSN; returns `invalid_credentials` for wrong access key.
- [ ] Connection: rejects without `Authorization: Bearer JWT` header;
      rejects with expired JWT (terminal will clear cache + re-register).
- [ ] Heartbeat: terminal sends at the configured interval. Proxy should
      mark terminal disconnected if 2x interval elapses without one.
- [ ] Sale / balance_inquiry / reversal / settlement / info / reversal_status:
      see §5 for each. Verify proxy can build all 6 requests and parse all 6
      response shapes (approved + declined + error variants where applicable).
- [ ] Unsupported commands: verify proxy receives `not_supported` and
      surfaces it cleanly to the POS caller.
- [ ] Disconnect + reconnect: terminal auto-reconnects with backoff. Proxy
      should not assume socket identity across reconnects — match by TSN.
- [ ] Sharding: if the proxy returns a `connection_url` in the registration
      response that differs from the registration host, the terminal will use it.
