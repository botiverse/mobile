---
rollout: prod
platforms:
  - android
  - ios
---
Skipped redundant initial SQLite snapshot reads and unchanged-message reactive projections when opening channels and threads with the unified message store enabled, reducing main-thread work on large servers.
