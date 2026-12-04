---
area: sync
type: internal
---

Switch `SharedServerFeatureFlags` to the single-shot `GET /api/client-config` snapshot endpoint (`#raft-feature-flag:#53`) with `If-None-Match` / `304 Not Modified` conditional caching, sparse non-default evaluation semantics, unified `traceSample` rate ingestion, automatic `404` fallback to legacy batched `POST /api/feature-flags/evaluate`, full sign-out/account-switch ETag and in-flight clearing, and CI source-constraint plus unit-test guards pinning `SERVER_FEATURE_FLAG_CLIENT_DEFAULT_ON_KEYS` to the server-registered `client_default_on` set.
