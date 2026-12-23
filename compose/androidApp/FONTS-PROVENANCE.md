# Bundled UI fonts — provenance

All bundled Latin UI faces are SIL Open Font License 1.1.

| Family | Role | Source | License |
|---|---|---|---|
| Space Grotesk (300–700) | sans (all UI and content text) | https://fonts.googleapis.com/css2?family=Space+Grotesk:wght@400;500;600;700 | `SpaceGrotesk-OFL.txt` / OFL 1.1 |
| Space Mono (400/700) | mono (code, IDs, times) | https://fonts.googleapis.com/css2?family=Space+Mono:wght@400;700 | `SpaceMono-OFL.txt` |

The Raft Design System fixes these faces (raft-ui fonts.css); there is no user font setting.
They ship per weight in Android `res/font`, iOS `Fonts/` and the designsystem compose-resources.

## Android symbol fallback

| Face | Role | Source | License |
|---|---|---|---|
| Raft Symbols Fallback (`compose/shared/src/androidMain/res/font/raft_symbols_fallback.ttf`) | Android only: glyph fallback after Space Grotesk / Space Mono, before the system fonts (arrows, math, technical symbols, dingbats; #proj-mobile:#628) | Subset and merge of Noto Sans Symbols (wght 400), Noto Sans Symbols 2 and Noto Sans Math from google/fonts `97b86ff6f36da243cc5de16185f9e82eebec2970`, built by `scripts/generate_symbol_fallback_font.py` | `NotoSansSymbols-OFL.txt` / OFL 1.1 |

The subset leaves out code points the brand faces have, emoji, and GB 2312 symbols (those stay
with the system CJK fonts). Rebuild it with the script; do not edit the TTF by hand.

## Quote glyph face

| Face | Role | Source | License |
|---|---|---|---|
| Raft Quote Glyphs (`compose/designsystem/src/commonMain/composeResources/font/raft_quote_glyphs.ttf`) | All platforms: only U+0022 in system-message rows, applied as a span (web `Raft Quote Glyphs`, `unicode-range: U+0022`); Space Grotesk's straight quote reads as a closing quote (#proj-mobile:#732) | Hanken Grotesk Regular 3.013, U+0022-only subset taken from botiverse/slock's web font | `HankenGrotesk-OFL.txt` / OFL 1.1 |
