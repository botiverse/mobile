---
platforms: [ios, android]
type: fix
---

Fixed two in-app store rating prompt trigger bugs so `agent_reply_received` reads live messages from `timelineSlice` (instead of the stripped render payload) and `task_result_viewed` fires on iOS native pop back to the app shell.
