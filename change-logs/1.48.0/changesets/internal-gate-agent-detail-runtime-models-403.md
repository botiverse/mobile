---
type: internal
---

Gate Agent detail `GET /api/servers/:id/machines/:machineId/runtime-models/:runtime` requests on fail-closed machine edit authority (`owner`/`admin` or live Computer controller/attacher), suppress repeat probes after a raced 403, and route Agent Profile v2 runtime account usage checks through the shared `membersAgentRuntimeUsageCanViewMachine` gate instead of legacy `machines.userId` (`#proj-mobile:#269`).
