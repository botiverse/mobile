---
area: sync
type: internal
platforms: [android, ios, desktop]
pull_request: 7233
rollout: full
---

Complete the Activity in-place check-side updates for `#raft-architecture:#67` PR 2: raise `ActivityPositionAuditEvery` to `1` for full position auditing without lowering the weekly gate threshold, defer `checkSyncRow` arrival-read checks up to a hard 10-second cap (never extended for 5s/15s/45s outbox backoff) with `sampleRate = 1` telemetry (`inbox.inplace.arrival_read_pending` and `;arrival_read_defer_outcome=matched|timeout|conflict|dropped`), and keep partial-read rows reported at `sampleRate = 1` with `;partial_read_pending=1;partial_read_age_ms=<ms>;partial_read_converged=0|1` so only higher local counts that adopt server truth settle as `partial_read_settled`.
