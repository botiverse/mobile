---
title: Fix focused message origin-correction and reanchor ping-pong on reply threads
platforms: [android, ios]
category: fixed
---

- Fixed a focused-open viewport jump on reply threads where a cached already-loaded origin still fired a delayed origin correction and the focus-anchor session watcher immediately yanked the list back by the same offset.
