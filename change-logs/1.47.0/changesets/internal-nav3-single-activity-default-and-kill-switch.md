---
area: general
type: internal
platforms: [android, desktop]
rollout: full
---

Route all authenticated Android in-app pages onto the single-Activity Navigation 3 stack by default via an explicit `RaftHostActivityOnlyPages` exclusion predicate (replacing the `RaftMobileStackPages` allowlist), add a variant-based remote kill-switch (`mobile_nav3_stack_v1` enabled with variant `off` / `kill` / `disabled`) to `RaftNav3StackFlag` without breaking default-off servers, and cap covered entries in Desktop's `RaftPageStackDisplay` at `CREATED` / `LocalRaftPageActive = false` (`#proj-mobile:#774`).
