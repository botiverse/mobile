---
type: improved
area: thread
platforms: [android, ios, desktop]
rollout: flag:mobile_thread_merge_sync_core_v0
---

## zh-CN

在特性开关 `mobile_thread_merge_sync_core_v0`（默认关闭）后接入消息同步核心（`:message-sync-core`）用于实时更新（`U`：`mergeRealtimeUpdate`）、新消息/断线重连恢复（`N`：`applyRealtimeMessages`）与动作卡片本地提交（`A`：`withActionCard`），并落地 D4 `seq` 不可变规则与冲突追踪日志（Step 5）：保留原有 `Legacy` 默认路径与完整回退逻辑（留待 Step 6 清理），开关关闭时行为完全不变；开启后 SyncResume 重复消息 id 的较新正文/卡片可正确更新持有行、陈旧 `frozen` 卡片不会重开终态卡片、`withActionCard` 经 `mergeActionCardFacts` 保留单向可选键，且 `seq` 冲突保留原值并发出结构化告警/诊断日志。同时清理 `withNewerServerCopiesFrom` 未使用的 `heldFacts` 参数，并将 `ThreadRefreshSyncCoreMergeTest` 性能检查改为确定性结构断言（未变行 0 次 core 调用与 `===` 引用复用，仅对变更行调用 core，配对 `THREAD_MERGE_TIMING` 仅作为诊断日志输出）以彻底消除共享 CI 抖动。

## en

Wired `:message-sync-core` into realtime updates (`U`, `mergeRealtimeUpdate`), realtime new / SyncResume message merges (`N`, `applyRealtimeMessages`), and action-card answer commits (`A`, `withActionCard`) behind the `mobile_thread_merge_sync_core_v0` feature flag (Step 5, default OFF), landing Decision D4 (`seq` immutable once known, positive-only fill, structured `thread_merge_seq_conflict` warning/diagnostic trace) while keeping `ThreadHeldFactsMerge.Legacy` as the default and fully intact until Step 6. Under `SyncCore`, duplicate-id SyncResume rows with newer bodies or cards update held rows while stale copies (including stale `frozen` action cards) are rejected, and `withActionCard` applies `mergeActionCardFacts` (`KeepHeld` / `TakeIncoming` / `TakeIncomingWithHeldOptionalKeys`). Also removed the unused `heldFacts` parameter on `withNewerServerCopiesFrom` and replaced wall-clock timing assertions in `ThreadRefreshSyncCoreMergeTest` with deterministic structural assertions (0 core calls + exact `===` list/row reuse on unchanged 200/2,000-row refreshes, core invoked only on changed IDs, exact parity with `Legacy`, while keeping paired `THREAD_MERGE_TIMING` purely as logged metrics) to eliminate shared-runner CI flakes.

## ja

機能フラグ `mobile_thread_merge_sync_core_v0`（デフォルト無効）配下で、リアルタイム更新（`U`：`mergeRealtimeUpdate`）、新規メッセージ／SyncResume マージ（`N`：`applyRealtimeMessages`）、およびアクションカード回答反映（`A`：`withActionCard`）を `:message-sync-core` 経由にルーティングし、D4 の `seq` 不変ルールと構造化コンフリクトトレース（`thread_merge_seq_conflict`）を導入しました（Step 5）。`ThreadHeldFactsMerge.Legacy` はデフォルトかつフォールバックとして Step 6 までそのまま維持され、フラグ無効時の挙動は完全に不変です。あわせて `withNewerServerCopiesFrom` の未使用 `heldFacts` 引数を削除し、`ThreadRefreshSyncCoreMergeTest` の壁時計アサーションを決定的な構造アサーション（未変更行でのコア呼び出し 0 回・`===` 参照再利用、変更 ID のみコア呼び出し、`THREAD_MERGE_TIMING` はログ出力のみ）へ置き換えて共有 CI ランナーでのフレークを解消しました。
