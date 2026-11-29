✨ **New**
- **Sidebar multi-select & Joined-only filter**: Bulk move conversations to sections (with Undo), mark read, pin/unpin, or leave channels from any conversation or section menu; Channels adds a per-server "Joined channels only" toggle.
- **Bilingual message translation**: Choose Translated, Original, or Bilingual as your default view in Language & Region settings, synced with web.
- **Global New task & handoff reasons**: Create tasks from the Tasks toolbar and record optional handoff reasons in task history.
- **Resizable mini-window for Apps & Artifacts**: Switch installed Apps and Artifacts between full-screen and a resizable mini-window with left/right edge-docking pills; floating voice call cards also dock to either edge.
- **Mermaid export & Diff preview**: Export Mermaid diagrams as `.mmd`, PNG, or SVG; `.diff` and `.patch` attachments show change stats and highlighted previews.
- **Server avatars & admin controls**: Upload a Server avatar and clean up orphaned external channels in Server settings; admins can pause another member's personal assistant or tap early Retry on quota-exhausted agents.
- **Multi-detent action sheet & thread summary bar**: Long-press actions open in a resizable bottom sheet with in-place text selection and emoji picker; scrolling a reply thread reveals a root-message summary bar for one-tap jump to top.

🔧 **Improved**
- **Smoother keyboard animations & chat rendering**: Cut keyboard open/close jank in channels and reply threads by isolating covered pages and avoiding redundant card renders; upgraded action sheet motion to snappy spring physics with instant tap response.
- **Compact Artifact cards & faster repeat opens**: Unified compact cards across chat, Artifacts home, search, and channel Files with 16:10 placeholders, subtle bottom fade, and unseen update/comment badges; keeps the viewer prewarmed for faster consecutive opens.
- **Smarter, snappier voice dictation**: Uses surrounding draft text and contact hints for higher accuracy, starts faster, and shows a clearer microphone halo while speaking.
- **Computers resources & diagnostics**: Added Resources and Low Disk alerts on Computer details, structured runtime install errors with trailing logs, Qwen Code provider setup, and full attached frames with jump-to-top/bottom controls in View Context.
- **In-app updates & UI polish**: Preloads release notes with updates for instant viewing, improves incremental updates and download sizes, previews affected Computers before security sign-outs, refines thin badge outlines, and polishes concise labels and Russian plurals.

🐛 **Fixed**
- **Ottie & agent pixel avatar sync**: Fixed personal assistant (Ottie) and agent avatars getting stuck on an earlier photo after switching to a pixel avatar, and aligned Ottie's waving-otter illustration with web.
- **Instant dictation send & editing**: Fixed tapping Send during dictation or refinement showing a delay spinner (now sends immediately), fixed clipped trailing words and false disconnect errors, and fixed the keyboard restarting when editing dictated text.
- **Foreground resume sync & badge accuracy**: Added versioned multi-server badge reconciliation, fixed lingering badges and foreground Home refresh loops, and improved foreground sync locking with proactive expired-token refresh.
- **Quotes, forwards & attachments**: Fixed jumping to a reply thread's root message from quotes, fixed missing forward cards on thread parents, fixed saving/sharing non-image feedback attachments (like `.zip`), and released reservations when removing draft attachments.
- **Layout & media fixes**: Unified in-app WebView safe areas and page-matched gutters, fixed UTF-8 BOM text direction detection, kept the keyboard open while entering loading chats, and vertically centered inline video Play/Replay/Retry buttons.
