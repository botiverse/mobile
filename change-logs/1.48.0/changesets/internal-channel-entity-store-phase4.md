---
type: internal
---

Finish converging channel metadata onto `SharedChannelEntityStore` (#proj-mobile:#778 Phase 4): delete legacy per-store channel metadata fan-out methods, retired broadcast flows, and `LocalRaftChannelKinds`, re-anchor propagation tests onto the canonical entity store, and add a static CI ratchet preventing reintroduction.
