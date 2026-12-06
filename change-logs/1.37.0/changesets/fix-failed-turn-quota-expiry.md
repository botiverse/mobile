---
type: fix
platforms: [android, ios]
audience: user
---

- Quota-exhausted failed-turn notices now disappear immediately when their reset time arrives instead of briefly switching to a retry prompt, matching the updated server and web behavior (`slock#18396`).
