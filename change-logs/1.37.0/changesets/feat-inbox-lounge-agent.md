---
type: fix
---

Use server-provided `loungeAgent` metadata on Activity inbox rows (`GET /api/channels/inbox`, `?ids=`, `/inbox/done`, `/inbox/unfollowed`, and `sync:changes` `inbox_row` upserts) so Agent Lounge channels, threads, tasks, and swipe toasts always render the Lounge title and `lounge:@agent:#N` ref instead of internal channel slugs.
