---
area: chat
type: internal
platforms: [android, ios, desktop]
rollout: full
pull_request: 7297
---

Sync mobile's `canonicalMessageManifest.v7.json`, `canonicalMessageAppManifest.v7.json`, and Sync Core attachment codecs (`CanonicalAttachmentWire`, `CanonicalAttachmentV1`, `CanonicalAttachmentV2`, `CanonicalMessageV2Codec`, `MessageWireCanonicalDecoder`) with `slock#20364` (`07748bf52c`, `#triage:#1038`) by removing the retired `presentation`, `sticker`, and `attachmentSticker` attachment fields. Incoming legacy wire payloads ignore those keys, and `decodeCanonicalMessageV2` / `decodeCanonicalFact` narrowly strip retired attachment `presentation`/`sticker` keys on read so persisted SQLite rows written by 1.45–1.48 clients upgrade cleanly without poisoning cached scopes.
