---
type: internal
---

Align Activity Stage 2 observability with Web and ScopeDB queries (`#raft-architecture:#67`): sample 1/20 `position_audit` checks only when Activity is visible in the foreground, separate `served_ahead` from conflicts with 5-minute/hide convergence follow-ups (`inbox.inplace.field`, `check_id`, `converged`, `not_judged_cause=followup_missing`), split former `trigger=other` fallbacks into 7 explicit triggers, and map the remaining 5 `ProcessActivityUnreadStore` sources so `X-Raft-Fetch-Reason` is never `unknown`.
