---
area: sync
type: internal
---

Implement Unified Message Sync Engine Phase 1a foundations behind the default-OFF remote feature flag `mobile_unified_message_store_v0`: isolated `messagePreviewEntity` table (schema v12) keeping `messageEntity` strictly canonical-only, authoritative `bodyRevision`/`editedAt`/`updatedAt` persistence and version-first merge lattice (including lenient wire decoding of `bodyRevision` preview fields), dedicated app-scope MMKV namespace (`slockPendingOutbox`) for pending sends with one-time SQLite migration and max-1 cache DB auto-reset per `(appVersion, schemaVersion)`, and long-offline full-resync scope eviction before rendering cached Home content.
