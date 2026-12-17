# Voice Dictation Cross-Platform Test Vectors (`schemaVersion: 1`)

Language-agnostic JSON behavioral and wire-format test vectors for Holt Live Voice Dictation v2 (WebSocket `/v1/stream`, HTTP whole-utterance fallback `POST /v1/dictate`, client policy/URL trust boundaries, Opus packet framing, memory-only retention buffer, and microphone capture guards).

Both TypeScript (`@holtjs/live/dictation`, server `holt-live`) and native mobile clients (e.g. Kotlin / Swift) can replay these files directly to guarantee identical protocol and weak-network state-machine behavior across platforms.

> Note: This top-level `vectors/` directory is intentionally outside `packages/holt-live/src/` and is **not** included in the published `@holtjs/live` npm tarball (`node packages/pack.mjs holt-live`).

## File List

| File | Coverage |
| --- | --- |
| `ws-v2-protocol.vectors.json` | WS v2 client `start`/`stop` serialization & strict server frame parsing, server `ready`/`text` (stable prefix + partial tail, UTF-16 `stable_len`, `refined: true`)/`done`/`error` parsing, v1-frame isolation, upstream error classification (retryable vs terminal, finishing behavior), `fallbackUrl` pre-ready failover + single-use permit re-minting, and pre-ready Opus `4003` / `protocol_error` PCM16 fallback. |
| `policy-and-urls.vectors.json` | `clientPolicy` lenient parsing, min/max clamping, `fallbackAfterMs`/`connectTimeoutMs`/`preReadyBufferMs` invariants, `audioCodecs` & `httpFallback` fail-closed defaults, WS (`wss://`) and HTTP (`https://.../v1/dictate`) URL validation including `allowInsecureLocalhost` (`localhost` / `127.0.0.1`) rules, permit token validation, BCP-47 language normalization, and v2 permit parsing. |
| `opus-frames.vectors.json` | Binary wire format `[uint16 BE length][raw RFC 6716 Opus packet]...` (`Content-Type: application/vnd.holt.opus-frames`), exact `base64` round-trip cases, uint16 big-endian boundary, 1500-byte packet limit, container header rejection (`OggS`, `OpusHead`, `OpusTags`), truncation/zero-length/oversize/zip-bomb (`maxPackets`) rejection, and encoder output packet classification. |
| `http-fallback.vectors.json` | `POST /v1/dictate` request headers (`Authorization: Bearer`, `Content-Type`, `X-Audio-Sample-Rate` for PCM16 only, `X-Holt-Fallback-Reason`, `X-Holt-Supersedes-Session`, W3C `traceparent`), 200 JSON schema validation plus retryable non-JSON 200 handling (e.g. captive portal HTML), HTTP status & error code classification (`voice_dictation_http_fallback_disabled` distinct from `voice_dictation_disabled`, permanent vs retryable errors, `quota_exceeded` host-defined retention policy), server processing timeout budget (`serverBudgetMs = 45,000 ms`, allowing extra client upload headroom on mobile), and primary-to-`fallbackUrl` single-retry rules including non-permanent `401 E_PERMIT` audio retention. |
| `retention-buffer.vectors.json` | Event-sequence vectors for the memory-only retention buffer: strict non-extendable `180,000 ms` (3-minute) TTL boundary (`now >= expiresAtMs`), `retentionTtlMs = 0` immediate expiry, Opus 2.5 MiB / 10 min caps, PCM16 6 MiB cap & 2-byte sample alignment, clear separation between `recording_cap` (where host recorders may gracefully stop capture at cap and upload the captured prefix vs buffer-level overflow wipe) and `abnormal_overflow` (mandatory rejection/invalidation on container headers or >1500 B packets), `clear()` reset & timer cancellation, and codec isolation. |
| `ws-v2-resume.vectors.json` | Resume on reconnect (server option `LiveCoreOptions.resume`, 0.7.0): the strict resume start frame (`resume:{rt, from_ms, replay_ms, gap_ms, attempt, prior_chars, prior_tail?}`, `prior_tail` <= 500 code points), the additive server fields (`ready`: `wm_ms`, `rt`, and `seg`/`lease` on a resumed segment; `text`: `fin_len`, `wm_ms`, `rt`), the `resume_refused` refusal (close `4003`) and its reasons, and the client's stitching rule (kept prefix + segment text, offsets). 0.7.1: the refusal frame's `why`, and the client rules a resuming client follows (`clientRules`; the full protocol: `packages/holt-live/docs/dictation-resume-protocol.md`). |
| `capture-guards.vectors.json` | Dead-mic detection (`3,500 ms` leading all-zero PCM16 sample accumulation vs single non-zero sample / positive RMS / transcript arrival), short-tap (`< 500 ms` with no non-whitespace transcript) silent ignore, and effective duration cap resolution (`quota` vs `session_limit`). Countdown UI display at `remainingSeconds <= 0` is host UI behavior and excluded from protocol vectors. |

## Schema & Encoding Rules (`schemaVersion: 1`)

- **Versioning**: Every file includes top-level `"schemaVersion": 1`, `"suite"`, `"description"`, and `"constants"`. Breaking changes to field meanings or structures must increment `schemaVersion`.
- **Binary payloads**: All raw byte payloads use standard RFC 4648 Base64 strings (fields ending in `Base64`, e.g. `packetsBase64`, `expectedPackedBase64`, `bytesBase64`, `pcm16Base64`). Empty byte arrays are represented as `""`.
- **Timestamps & durations**: All timestamps, clocks, TTLs, and durations are JSON integers in milliseconds (`*Ms`), except server-defined second-granularity quota/cap fields explicitly suffixed `*Seconds`.
- **String indices**: `stable_len` in WS v2 `{ "deck": "text" }` frames is measured in **UTF-16 code units** (matching JavaScript `String.length`, Kotlin/JVM `String.length`, and Swift `NSString.length`).
- **Nulls & optional fields**: Explicit `null` denotes an absent/expected-empty value; vector files avoid language-specific values such as `undefined`, `NaN`, or `Infinity`.

## Usage Notes

### TypeScript (`@holtjs/live/dictation` & `apps/holt-live`)

- Client vector runner: `packages/holt-live/test/dictation-vectors.test.ts` loads every `vectors/dictation/*.vectors.json` file and runs all cases directly against `@holtjs/live/dictation`.
- Server parity runner: `apps/holt-live/test/dictation-vectors-server.test.ts` validates server-side WS v2 frame parsing, `zod/mini` wire schemas, `@holtjs/live/opus` framing, and `/v1/dictate` constants against the same JSON files.
- Run with `pnpm run test`.

### Kotlin / JVM Consumers

- Load each `*.vectors.json` file as a test resource (e.g. via `kotlinx.serialization.json.Json` with `ignoreUnknownKeys = false` or typed `@Serializable` DTOs).
- Decode `*Base64` fields with `java.util.Base64.getDecoder().decode(...)` (or `kotlin.io.encoding.Base64.decode(...)`) and compare packed/unpacked bytes with `contentEquals`.
- Drive `retention-buffer.vectors.json` and `capture-guards.vectors.json` with an injected monotonic/wall clock (`nowMs: () -> Long`) so every boundary test executes deterministically without sleeping.
- For `http-fallback.vectors.json`, match `traceparent` against the provided `expectedTraceparentPattern` regex because the 16-hex `span-id` segment is randomly generated per request.
