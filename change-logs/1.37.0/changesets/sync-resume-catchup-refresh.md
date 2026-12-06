---
title: Opt mobile sync:resume into server bounded refresh catch-up on large reconnect gaps
platforms: [android, ios]
category: improved
---

- Updated Android and iOS `sync:resume` requests to declare `catchUp: "refresh"` (matching `botiverse/slock#18449`) and trigger the same Home/Activity/open-thread visible-scope refetch when `sync:resume:response` reports `hasMore: true` as on `horizonReset: true`.
