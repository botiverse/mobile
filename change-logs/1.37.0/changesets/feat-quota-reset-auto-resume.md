---
type: feat
---

Support `quota_reset_auto_resume_v0` (`#proj-runtime:#151`) for `quota_exhausted` failed-turn notices: eligible notices within the 24h TTL show localized "continues automatically at HH:MM" copy (switching to "continuing automatically soon" with manual Retry when the server grants `canRetry: true` past `resetsAt`) instead of locally clearing at `resetsAt`, while multi-day/weekly limits keep existing behavior.
