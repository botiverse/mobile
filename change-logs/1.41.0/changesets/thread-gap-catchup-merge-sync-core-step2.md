---
type: improved
area: thread
platforms: [android, ios, desktop]
rollout: flag:mobile_thread_merge_sync_core_v0
---

## zh-CN

在特性开关 `mobile_thread_merge_sync_core_v0`（默认关闭）后接入消息同步核心（`:message-sync-core`）用于会话断层补齐与加载更新页合并（Step 2）：保留原有 `Legacy` 合并路径作为回退，开关关闭时行为完全不变；开启后断层补齐（`MergeAtNewestEdge`、`ReplaceWithLatestPage`、`loadNewer` 及挂起后重放）统一使用 `:message-sync-core` 规则保护已回答卡片、新版正文与卡片版本及稀疏字段。

## en

Wired `:message-sync-core` into thread gap catch-up and newer-page merges (Step 2) behind the `mobile_thread_merge_sync_core_v0` feature flag (default OFF), keeping the `Legacy` merge path intact with identical flag-OFF behavior; when enabled, `MergeAtNewestEdge`, `ReplaceWithLatestPage`, `loadNewer`, and rebased catch-up commits route through `:message-sync-core` to protect answered action cards, newer body/card revisions, and sparse sticky fields.

## ja

機能フラグ `mobile_thread_merge_sync_core_v0`（デフォルト無効）配下で、スレッドのギャップ補完および新しいページの読み込みマージを `:message-sync-core` 経由にルーティングしました（Step 2）。`Legacy` 経路はフォールバックとしてそのまま維持され、フラグ無効時の挙動は完全に不変です。有効化時は `MergeAtNewestEdge`・`ReplaceWithLatestPage`・`loadNewer`・リベース適用で回答済みカード、新しい本文/カードリビジョン、スパースな固定フィールドを保護します。
