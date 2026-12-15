---
type: improved
area: thread
platforms: [android, ios, desktop]
rollout: flag:mobile_thread_merge_sync_core_v0
---

## zh-CN

在特性开关 `mobile_thread_merge_sync_core_v0`（默认关闭）后接入消息同步核心（`:message-sync-core`）用于会话二级投影补全与实时事件折叠合并（Step 4）：保留原有 `Legacy` 默认路径与完整回退逻辑（留待 Step 6 清理），开关关闭时行为完全不变；开启后 `ThreadSecondaryHydration`（`H`）与 `ThreadRealtimeFolding`（`F`，含 `in_flight_gap` 与 `direct_latest`）统一通过 `:message-sync-core` 保留持有消息事实，同时叠加收藏/回复摘要投影与实时增量。

## en

Wired `:message-sync-core` into secondary timeline hydration (`H`, `ThreadSecondaryHydration`) and realtime event folding (`F`, `ThreadRealtimeFolding` `in_flight_gap` and `direct_latest`) behind the `mobile_thread_merge_sync_core_v0` feature flag (Step 4, default OFF), keeping `ThreadHeldFactsMerge.Legacy` as the default and fully intact until Step 6; when enabled, held message facts (revisions, cards, retractions, immutable seq, and thread channel ids) are preserved through `:message-sync-core` while applying secondary projections and live updates.

## ja

機能フラグ `mobile_thread_merge_sync_core_v0`（デフォルト無効）配下で、スレッドのセカンダリハイドレーション（`H`：`ThreadSecondaryHydration`）およびリアルタイムイベント折りたたみ（`F`：`ThreadRealtimeFolding` の `in_flight_gap` / `direct_latest`）を `:message-sync-core` 経由にルーティングしました（Step 4）。`ThreadHeldFactsMerge.Legacy` はデフォルトかつフォールバックとして Step 6 までそのまま維持され、フラグ無効時の挙動は完全に不変です。有効化時は保存状態や返信サマリーの投影・リアルタイム更新を反映しつつ、保持済みのメッセージ事実を `:message-sync-core` で保護します。
