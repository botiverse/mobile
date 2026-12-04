---
area: sync
type: internal
---

1.35.0 contract, perf, and trace maintenance batch:
- Android `alpha` build (`-PraftAlphaOptimized=true`): resolve submodule variants via `matchingFallbacks += listOf("release")` and set `SHOW_TEST_BUILD_BADGE=false` while keeping `PERFORMANCE_TRACE_RING_ENABLED=true` (required by Android `rc-gate` / `mobile_perf` `ds_list_scroll` and `JankStats` instrumentation).
- `ThreadOpenTrace`: settle hot in-memory opens (`cache=memory`, `network=none`, no refresh) cleanly to `end=stable` after `ThreadOpenStableQuietMs` instead of timing out at 8s, while keeping `originStatus == "loading"`, `durableLastKnown`, and in-flight background refreshes gated on `NetworkApplied`.
- Message Sync Engine (`#proj-desktop:#72`): add pure-common whole-window replacement diff classifier (`classifyMessageWindowDiff` / `evaluateWholeWindowReplacement`) in `:message-sync-core` and shared 3-case JSON contract vectors (`appended`, `changed`, `empty+headAtVerify`) verified against both `:message-sync-core` and real SQLite `SqlDelightCanonicalMessageV2Store`.
- `action-card.v1` `schemaVersion 12` (`botiverse/slock @ 4396db4d`, `slock#18288`): vendor updated vector & SHA-256, add `mcp_account_connect` to contract capabilities and `ActionCardSpecIntent`, and keep `intent.mcp_account_connect` out of `RAFT_APP_ACTION_CARD_CAPABILITIES` (stripping to Open in web until mobile ships the native personal MCP Connect dialog).
