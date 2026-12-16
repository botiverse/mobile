---
area: chat
platforms: [android, ios]
audience: internal
---

### Built-in sticker packs, separated captions, and accessible sticker text
- Negotiate supported built-in sticker packs via `stickers.packs` in upload capabilities, send canonical bundled WebP bytes with `attachmentStickers` (falling back cleanly to `attachmentPresentations` on older servers), and preserve `attachment.sticker` across HTTP, realtime, and SyncCore persistence.
- Separate sticker captions into message `body` (never baked into the image), overlaying short plain captions (`<= 8` grapheme clusters) on the sticker and rendering longer or rich text cleanly as normal message text.
- Render known built-in stickers directly from bundled resources (works offline), migrate legacy otter favorites to v2 `packId@version:stickerId` keys, and surface localized `formatStickerText` descriptions for screen readers, permalink quotes, thread timeline previews, and foreground banners.
