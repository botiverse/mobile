✨ **New**
- **Sidebar multi-select & Joined-only filter**: Bulk move conversations to sections (with Undo), mark read, pin/unpin, or leave channels from any conversation or section menu; Channels adds a per-server "Joined channels only" toggle.
- **Bilingual message translation**: Choose Translated, Original, or Bilingual as your default view in Language & Region settings, synced with web.
- **Global New task & handoff reasons**: Create tasks from the Tasks toolbar and record optional handoff reasons in task history.
- **Resizable mini-window for Apps & Artifacts**: Switch installed Apps and Artifacts between full-screen and a resizable mini-window with left/right edge-docking pills; floating voice call cards also dock to either edge.
- **Mermaid export & Diff preview**: Export Mermaid diagrams as `.mmd`, PNG, or SVG; `.diff` and `.patch` attachments show change stats and highlighted previews.
- **Server avatars & admin controls**: Upload a Server avatar and clean up orphaned external channels in Server settings; admins can pause another member's personal assistant or tap early Retry on quota-exhausted agents.
- **Multi-detent action sheet & thread summary bar**: Long-press actions open in a resizable bottom sheet with in-place text selection and emoji picker; scrolling a reply thread reveals a root-message summary bar, with status-bar tap to jump to top.

🔧 **Improved**
- **Smoother keyboard, transitions & chat rendering**: Refactored keyboard and transition synchronization and avoided redundant card renders for smoother chats; upgraded action sheet motion to snappy spring physics with instant tap response.
- **Compact Artifact cards**: Unified compact cards across chat, Artifacts home, search, and channel Files with 16:10 placeholders, subtle bottom fade, and pink unseen update/comment badges.
- **Smarter, snappier voice dictation**: Uses surrounding draft text and contact hints for higher accuracy, starts faster, and shows a clearer microphone halo while speaking.
- **Computers resources & diagnostics**: Added Resources and Low Disk alerts on Computer details, structured runtime install errors with trailing logs, Qwen Code provider setup, and full attached frames with jump-to-top/bottom controls in View Context.
- **Cached release notes & UI polish**: Caches release notes locally for instant viewing with quiet background refresh, previews affected Computers before security sign-outs, refines thin badge outlines, and polishes concise labels and Russian plurals.

🐛 **Fixed**
- **Inline media & math formula crashes**: Fixed a crash when viewing messages with inline audio attachments or dormant inline videos, and fixed an occasional crash when showing math formulas.
- **Ottie & agent pixel avatar sync**: Fixed personal assistant (Ottie) and agent avatars getting stuck on an earlier photo after switching to a pixel avatar, and aligned Ottie's waving-otter illustration with web.
- **Instant dictation send & in-app mic access**: Fixed tapping Send during dictation or refinement showing a delay spinner (now sends immediately), fixed clipped trailing words and false disconnect errors, and fixed microphone access for dictation inside Raft's in-app web pages.
- **App icon badge, notification retraction & sync**: Fixed app icon badge and Notification Center retraction accuracy, added versioned multi-server badge reconciliation eliminating foreground Home refresh loops, and improved foreground sync locking with proactive expired-token refresh.
- **Quotes, attachments & layout fixes**: Fixed jumping to a reply thread's root message from quotes, fixed missing forward cards on thread parents, fixed saving/sharing non-image feedback attachments (like `.zip`), fixed UTF-8 BOM text direction detection, and unified in-app WebView safe areas and gutters.
