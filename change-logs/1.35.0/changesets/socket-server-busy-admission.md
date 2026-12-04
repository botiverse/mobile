---
area: sync
type: internal
---

Handle Socket.IO `503 Slock-Reason: server_busy` (and `server_draining`) reconnect admission refusals (`botiverse/slock#18100`, `#wg-mobile-sync:#439`) as transient non-auth handshakes in `:realtime-socket` — extracting `Slock-Reason` and `Retry-After` on OkHttp upgrades, backing off with `Retry-After` floor + jitter and exponential growth, and never triggering JWT refresh or logout. Track per-server socket downtime (`RaftSocketDowntimeTracker` / `ProcessRaftSocketDowntime`) and skip redundant foreground / online / interval HTTP rereads (unread counts, cross-server unread summary, sync pull, sidebar order, visible conversations, agents, machines, badges) while a server's socket is down under the 3-minute (`180_000 ms`) safety valve while still allowing socket reconnects and open-channel mark-read.
