---
version: 1.38.0
category: bugfix
---

Fixed an Activity race where a conversation lifted or inserted by a live message could flash away when a lagging first-window list refresh omitted it before the server read model caught up.
