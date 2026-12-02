# Plan v4.4: generic "Phone Gateway (WebSocket)" provider in SayHi (Dograh); gsm2sip is the first client

This replaces plans v3 to v4.3. Protocol 1 is **frozen** as of v4.1; v4.2 to v4.4 add only implementation notes (G, H and I below). **v4.4 corrects the client reconnect rule in I** after a live outage (2026-12-02). It folds in both of the local agent's reviews, checked against Dograh v1.52.0, which is what SayHi runs. Nothing has shipped, so the protocol numbering starts at 1, and the earlier "v1/v2" drafts are withdrawn. SayHi job cf3d4db0 (v4) crashed out of memory during router tests; replacement job eeebc4f6 continues on v4. SayHi gets the "v4.1 additions" plus G, H and I as one follow-up run after eeebc4f6 finishes.

## Decisions and reasons

**Product shape (unchanged from v3)**
- Generic provider `phone_gateway` ("Phone Gateway (WebSocket)" in the UI), run mode `PHONE_GATEWAY`, header `X-Gateway-Token`. Nothing in SayHi names gsm2sip, GSM, Samsung or any app.
- Any SayHi user can connect any gateway that speaks the protocol.
- A published protocol page in SayHi and a reference client `port/tools/phone-gateway-client.py`, which is also the router test.
- No Dograh fork: SayHi port layout on Dograh v1.52.0 (`aecb71c`), built by the SayHi builder.
- The telephony host `<name>-tel`, under the existing public `/api/v1/telephony/ws/` rule.
- Never an `Authorization` header (the Sapps router 403s it).
- Dograh's signed media URLs are reused.
- Router WebSocket compression is fixed (dapps !107, live).
- Wi-Fi during GSM calls.
- Legal checks before campaigns.

**Fixes from the review**
1. **Default transport only for fresh installs.**
   - Fresh installs default to SayHi Gateway.
   - An install upgraded from 2.9.x that already has SIP settings saved stays on SIP until the user switches.
   - Why: an update must not break a working SIP setup.
2. **Signed media URLs are enforced.**
   - SayHi sets `TELEPHONY_WS_TOKEN_SECRET` (generated secret) and `TELEPHONY_WS_TOKEN_ENFORCE=true`.
   - The router tests include a bad media token and a replayed one.
   - Why: Dograh enforcement is off by default.
3. **Defined order for media.**
   - Inbound: receive `media_url`, answer the GSM call, wait until it is active and the audio path (capture plus injection) is ready, then open the media socket.
   - Outbound: open the media socket only after `answered`.
   - Why: Dograh starts the agent the moment the socket connects; connecting early cuts off the greeting.
4. **No stuck runs after restarts.**
   - At startup, SayHi fails any `PHONE_GATEWAY` run still INITIALIZED or RUNNING whose device isn't connected, and releases its line locks.
   - `hello` carries `active_calls`. The server answers `hangup` for any call whose run is no longer live, and closes runs the client doesn't list.
   - Why: Redis is wiped on every SayHi restart.
5. **Heartbeat is JSON.**
   - `{"type":"ping"}` / `{"type":"pong"}` messages, not WebSocket ping frames (FastAPI never passes those to app code).
   - Clients send no `Origin`. Check that nothing rejects an Origin-less socket. (`PIPECAT_ALLOWED_ORIGINS` doesn't exist in v1.52.0, but check the real path.)
   - Inbound timeout: the client rejects the GSM call if neither `media_url` nor `reject_incoming` arrives within 8 s.
6. **No media resume in protocol 1.**
   - Media socket closed → the client hangs up the GSM call and sends `call_state ended`. The server ends the run.
   - Why: Dograh's media route only accepts INITIALIZED runs, and a closed socket ends the AI session. Resumable media would be a later feature.
7. **Lines are created by the admin in SayHi, not claimed by devices.**
   - The admin creates each line (`line_id`, label, optional number, inbound workflow, `max_calls`) and assigns it to one device.
   - `hello` only lists the `line_id`s the device is serving. Unknown lines, or lines assigned to another device, get `accepted:false`.
   - The number is optional on the client (Android often can't read the MSISDN) and authoritative in SayHi.
   - Why: otherwise any token holder could hijack inbound routing for a number.
8. **Inbound calls are routed by `line_id`, not by `to`.**
   - `to` is optional and informational only.
   - Why: the phone usually doesn't know the dialled number.
9. **Line selection is atomic.**
   - Before sending `dial`, the server reserves the line with Redis `SET NX` plus an expiry (and counters for `max_calls` per line and per device).
   - The reservation is released when the run ends, on `dial_reject`, on the 5 s ack timeout (the run is marked failed), and by the startup sweep.
   - Inbound calls take the same reservation.
   - Why: several web and campaign workers dial at once.
10. **Audio in protocol 1 is 8 kHz only, in `pcm16` or `ulaw`.**
    - The provider's `transport_sample_rate` stays 8000.
    - The format (pcm16/ulaw) is chosen per call and passed through the run's `gathered_context` → `transport_kwargs` → the serializer. No change to Dograh's audio config is needed.
    - 16 kHz is left for a later version (`features`).
    - Why: GSM is 8 kHz, and per-call sample rates would need a Dograh core patch.
11. **Versioning.**
    - `"protocol": 1` plus `"features": []` (capability flags) in `hello` and `welcome`.
    - Additions get a new feature flag; only breaking changes bump the major version.

## Work split

| Who | What |
|---|---|
| SayHi session (work-9b), via the SayHi builder | The `phone_gateway` provider (overlay plus hook patches), `PHONE_GATEWAY` run mode, admin UI (devices with tokens shown once, Regenerate/Revoke; lines with device, workflow, optional number, `max_calls`; online status), control route, Redis presence and line reservations, startup sweep, inbound/outbound flows, per-call format, token enforcement env, `wsgate.py` allowance, protocol page, reference client, pytest, image, router tests. |
| Local agent (gsm2sip repo) | Android: transport split (`MediaTransport`/`CallControlTransport`), `WsMediaTransport`, `GatewayCallControl` speaking protocol 1, OkHttp, reconnect with `active_calls`, JSON heartbeat, 8 s inbound timeout, media-ready ordering, hang up when media closes, playback buffer, transport default only for fresh installs, mobile-data warning; the SIM tests. |

Neither side changes the protocol without agreeing first.

## Phone Gateway protocol 1

### Control socket
- URL: `wss://<sayhi telephony host>/api/v1/telephony/ws/gateway/control`
- Header `X-Gateway-Token: <device token>`. A bad or missing token is refused at the handshake (401/403), or closed with code 4401.
- Text frames: JSON objects with a `type` field.
- JSON `ping` every 15 s from the client; the server answers `pong`. The server also sends `ping` every 15 s; the client answers `pong`. A device is offline after 45 s with nothing received.
- An unknown `type` gets an `error` reply; the connection stays open.

Client → server:
```json
{"type":"hello","protocol":1,"features":[],
 "client":{"name":"my-gateway","version":"1.0.0","platform":"android"},
 "lines":[{"line_id":"sim1","number":"+15551234567"}],
 "audio":{"formats":["pcm16","ulaw"],"sample_rates":[8000]},
 "active_calls":[{"call_id":"c-120","run_id":"450"}]}
{"type":"incoming_call","call_id":"c-123","line_id":"sim1","from":"+...","to":"+... (optional)"}
{"type":"dial_ack","run_id":"456","call_id":"c-124"}
{"type":"dial_reject","run_id":"456","reason":"busy|no_line|not_ready|unsupported"}
{"type":"call_state","call_id":"c-124","run_id":"456 (optional)","state":"ringing|answered|busy|no_answer|failed|ended","reason":"optional"}
{"type":"ping"}
{"type":"pong"}
```
(`lines[].number` is optional and informational. SayHi's line configuration is authoritative.)

Server → client:
```json
{"type":"welcome","protocol":1,"features":[],"config_id":"...","device_id":"...","server_time":"...",
 "lines":[{"line_id":"sim1","accepted":true},{"line_id":"sim2","accepted":false,"reason":"unknown_line"}]}
{"type":"dial","run_id":"456","line_id":"sim1","number":"+..."}
{"type":"media_url","run_id":"456","call_id":"c-123",
 "url":"wss://.../api/v1/telephony/ws/{wf}/{org}/{run}/{token}",
 "audio":{"format":"pcm16","sample_rate":8000,"frame_ms":20}}
{"type":"reject_incoming","call_id":"c-123","reason":"no_workflow|busy|quota|unknown_line"}
{"type":"hangup","run_id":"456","call_id":"c-123"}
{"type":"error","code":"protocol_unsupported|bad_message|unknown_line|...","message":"..."}
{"type":"ping"}
{"type":"pong"}
```

Rules:
- An unsupported `protocol` → `error protocol_unsupported`, then close.
- `call_id` is created by the client and unique per device.
- After `hello`, the server sends `hangup` for each `active_calls` entry whose run isn't live, and fails live runs on this device that aren't listed.

### Flows
- **Inbound:**
  1. The client sends `incoming_call` (the GSM call is still ringing).
  2. The server checks the line belongs to this device and is accepted, then reserves it (line, device, organisation limits and quota), and creates the run (`PHONE_GATEWAY`, INBOUND, the line's workflow).
  3. The server replies `media_url`, or `reject_incoming` (the client rejects the GSM call). No reply within 8 s → the client rejects the call.
  4. After `media_url`: answer GSM, wait for the call to be active and audio ready, then open the media socket.
- **Outbound:**
  1. The server picks a line (the campaign's caller number → its line, otherwise any free accepted line) and reserves it atomically.
  2. It sends `dial`. The client replies `dial_ack` within 5 s, or `dial_reject`. A timeout or reject marks the run failed and releases the line.
  3. The client sends `call_state ringing`, then `answered`. On `answered`, the server sends `media_url`, and the client opens the media socket.
  4. `busy`, `no_answer` and `failed` map to Dograh's normal statuses, so campaign retries work.
- **End:**
  - The client sends `call_state ended`, or the server sends `hangup` and closes the media socket.
  - If the media socket closes for any reason, the client hangs up the GSM call and sends `call_state ended`.
  - The line is released when the run ends.

### Media socket (one per call)
- Binary frames in the format from `media_url`, 20 ms each, 8 kHz mono: `pcm16` little-endian = 320 bytes; `ulaw` = 160 bytes.
- Text from the server: `{"event":"clear"}` (flush playback, the caller interrupted) and `{"event":"hangup"}`.
- The client keeps a 60–100 ms playback buffer.
- No resume: a closed media socket ends the call.

## v4.1 additions (binding, part of protocol 1)

**A. Startup sweep only when the whole runtime restarts** (see also G).
- The sweep runs only when the Redis key `phone_gateway:boot` is missing (Redis was wiped, so the runtime restarted).
- The first worker that finds the key missing takes it with `SET NX`, then does the sweep.
- Restarts or scale-ups of single workers never sweep.
- Why: a per-worker sweep would fail live calls served by other workers.

**B. A new hello replaces the old connection.**
- A `hello` with the same device token replaces that device's existing control socket. The server closes the old one with code **4409** ("replaced").
- Commands go only to the newest connection.
- Why: a phone that switches networks leaves a half-open socket.

**C. A device going offline releases what it held.**
- When a device goes offline (45 s with nothing received), the server fails that device's runs that have no media socket yet (ringing, or waiting for `dial_ack`) and releases their lines.
- Runs with a live media socket end through the normal media-close path.

**D. Late and out-of-order messages.**
- **Late `dial_ack`** after the 5 s timeout (the run has already failed): the server replies `hangup` with that `run_id` and `call_id`, and the phone ends the GSM call.
- **Inbound timeout on the phone** (8 s with no `media_url`/`reject_incoming`): the phone rejects the GSM call and sends `call_state` `failed`, `reason:"timeout"`, with the `call_id`. If the server created a run for it anyway, the server fails that run and releases the line.
- **`run_id` is optional in `call_state`.** For inbound calls the phone doesn't know the `run_id` until `media_url`. The server resolves runs by (device, `call_id`). Example: the caller hangs up while ringing → `call_state ended` with only the `call_id`.

**E. Dograh provider settings.**
- `requires_caller_id=False` (a line's number is optional, so campaigns must not fail validation).
- `supports_transfers()` returns False (no transfer tool on these calls).
- Fixed 20 ms audio packets: 320 bytes for pcm16, 160 bytes for ulaw. Set the pipecat transport's fixed packet size per call; check the exact parameter name in the pinned pipecat.

**F. Media tokens.**
- A media token signs `wf:org:run` and can be reused. A second connection is refused only because the run is no longer INITIALIZED. The router test covers exactly that: a reconnect after the first media connection is refused.
- `media_url` (and any token) never appears in logs.

**G. SayHi note: the sweep only fails runs created before the restart.**
- The worker that takes `phone_gateway:boot` records the boot time in it.
- The sweep fails only `PHONE_GATEWAY` runs created before that time.
- Why: a phone can reconnect and start a new call while the sweep is still running.

**H. SayHi note: fast token lookup.**
- Device tokens are long random values, so plain SHA-256 is enough (no slow password hash).
- Store `sha256(token)` in an indexed, unique column and find the device by that lookup. Never scan all hashes.
- The token stays opaque to clients.

**I. Bad tokens, and when the client stops reconnecting (corrected in v4.4).**
- SayHi always accepts the control handshake, checks the token, and closes with **4401** if it is bad or revoked.
- **Client rule: only a WebSocket close with code 4401 is final.** Then stop, show "Token rejected", and wait for a new token from the user.
- **Every other failure is retried with backoff forever:** an HTTP status at the handshake (403, 404, 502, 503, …), a DNS or TLS error, a timeout, or a close with any other code (1001, 1006, 1011, 1012, …). Backoff: 1, 2, 5, 10, 30, 60 s, then every 60 s, with ±20 % jitter. Reset the backoff after a `welcome`.
- **Why (live outage 2026-12-02):** when the platform drained the SayHi runtime, the router closed the control socket (1001) and then refused the reconnect with **HTTP 403 "elastic router authorization: denied"**, because no runtime was there yet. The phone treated that 403 as final and stopped. It never reconnected after the new runtime came up about an hour later, so inbound calls were rejected for about 90 minutes. A handshake 403 comes from the router, not from SayHi. It is not a token verdict.
- Exception: a close with **4409** means a newer connection from this same device replaced the socket. The client must not open another connection because of it (its newest connection is already live).
- UI: show "Connecting… (attempt N, last error: <class>)" so a stuck gateway is visible on the phone.

**Minor (also binding)**
- Per-device `max_calls` is set in SayHi's device settings (default 1), not sent by the client.
- Device tokens are stored only as a hash (the token is shown once anyway). Revoke and Regenerate work on the hash.
- The protocol page states that the token travels only in the `X-Gateway-Token` header. Browser WebSocket clients can't set custom headers, so browser softphones are out of scope for protocol 1.

## Rollout
1. **SayHi:** provider, admin UI, protocol page, reference client, pytest, image build with token enforcement on. Reference client through the real `<name>-tel` endpoint:
   - hello/welcome with one accepted line and one unknown line (`accepted:false`);
   - bad device token refused;
   - inbound gets a `media_url`; audio round-trips in pcm16 and ulaw;
   - a bad media token and a replayed media token are refused;
   - dial ack vs 5 s timeout (the run fails and the line is freed);
   - two concurrent dials for one free line: exactly one wins;
   - line busy → `reject_incoming busy`;
   - status mapping;
   - revoke closes the socket;
   - unsupported protocol rejected;
   - startup sweep fails stale runs;
   - `active_calls` reconciliation;
   - Origin-less socket accepted.
   - (v4.1 follow-up run) only a Redis wipe triggers the sweep, a single worker restart does not; a second hello closes the first socket with 4409; device offline fails a ringing run and frees the line; a late dial_ack gets hangup; a call_state with only call_id resolves; a media reconnect after the first connection is refused; tokens are stored hashed; media_url is absent from logs; a call started during the sweep survives it; the token lookup is indexed; a bad token is accepted then closed with 4401 through the router.

   The owner's runtime is restarted onto the new image only with the owner's OK.
2. **Android:** the protocol 1 client (2.10.0-multimedia9, same build flags and Magisk module). `TransportMode.select()` tests: a fresh install defaults to SayHi Gateway; an upgrade with SIP settings stays on SIP. One regression call on SIP.
3. **SIM test:**
   - one outbound call to your own number, 5 turns, hang up; the greeting is not cut off;
   - one inbound call;
   - check the mixer is restored, the run status is right and the 8 kHz transcripts are usable.
4. **Restart tests:**
   - restart SayHi with no call active: the phone is back online within 30 s;
   - restart SayHi during a call: the phone hangs up within a few seconds, the run ends as failed, and the line is free again after reconnect.
