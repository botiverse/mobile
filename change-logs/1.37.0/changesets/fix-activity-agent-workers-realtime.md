---
type: fix
platforms: [android, ios]
audience: user
---

- Activity, Agent Overview, Workers, and Computers now keep realtime updates accurate without unrelated presence traffic suppressing silent catch-up: Activity reconciles on task deletion, reminder refresh, and notification-level updates and clears read rows on silent pull; Agent Overview reloads when an agent starts working and retries failed turn replies on catch-up; Workers catch-up also refreshes recent workers; and throttled machine status events no longer block silent refresh.
