---
area: chat
type: internal
platforms: [android, ios, desktop]
rollout: full
---

Remove the unused mobile stickers feature (`mobile_stickers_v0`), bundled `raft.otters@1` pack assets, `StickerPacks`/`StickerText`/`RaftStickers`, sticker reuse (`POST attachments/{id}/reuse`), `attachmentPresentations`/`attachmentStickers` send-message fields, sticker capabilities parsing, sticker UI strings across all 8 locales, and the `check_sticker_pack_v1_vector.sh` CI check (`#triage:#1023`, `#triage:#1038`). Legacy sticker messages degrade cleanly to plain image attachments with their message text while canonical wire/SQLite decoding stays backward-compatible with `canonicalMessageManifest.v7.json` and `canonicalMessageAppManifest.v7.json`.
