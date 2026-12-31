---
area: chat
type: internal
platforms: [android, ios, desktop]
rollout: full
pull_request: 7297
---

Sync mobile's `canonicalMessageManifest.v7.json`, `canonicalMessageAppManifest.v7.json`, and Sync Core attachment codecs (`CanonicalAttachmentWire`, `CanonicalAttachmentV1`, `CanonicalAttachmentV2`, `CanonicalMessageV2Codec`, `MessageWireCanonicalDecoder`) with `slock#20364` (`07748bf52c`, `#triage:#1038`) by removing the retired `presentation`, `sticker`, and `attachmentSticker` attachment fields. Incoming legacy wire payloads containing those keys remain ignored so old sticker messages continue to render as plain image attachments.
