---
type: fix
---

Add 0–3s random jitter on top of `MachineStatusAgentRefresher`'s 1.5s/15s burst coalescing (matching `botiverse/slock#19298`) so reconnect bursts spread across mobile clients.
