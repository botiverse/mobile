---
type: fix
---
Harden mobile generic action-card and message-card protocol parsing (`action-card.v1` / `message-card`) against future field-shape collisions, support `declined` and type-agnostic terminal states (`withdrawn` / `closed` / `declined`), and upgrade non-truncated Activity preview stand-ins as soon as a canonical card copy is available.
