---
type: internal
---

Harden PR unit test selection and fix a Robolectric diagnostics flake identified in the 2026-12-27 CI audit (`#proj-mobile:0a7ffd94`): propagate 1 hop in `scripts/ci/select_changed_tests.py` from production-matched pure test helpers (0 `@Test` classes, bounded by `PROD_HELPER_MAX_REFS = 30`) so driver-backed contract suites like `ActivityRowContractCasesTest` run on PR CI when their underlying store changes, add `:shared:build.raft.app.contract.ActivityRowContractCasesTest` to `scripts/ci/always_run_smoke_tests.txt`, and switch `ThreadImeAnimationRecompositionUiTest` `logs` capture to `CopyOnWriteArrayList` to prevent `ConcurrentModificationException` flakes.
