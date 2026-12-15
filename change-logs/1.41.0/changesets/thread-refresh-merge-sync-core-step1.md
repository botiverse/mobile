---
type: improved
area: thread
platforms: [android, ios, desktop]
rollout: flag:mobile_thread_merge_sync_core_v0
---

## zh-CN

在特性开关 `mobile_thread_merge_sync_core_v0`（默认关闭）后接入消息同步核心（`:message-sync-core`）用于会话刷新合并（Step 1）：保留原有合并路径作为回退，开启后刷新路径可防旧版消息正文与卡片版本回退；同时修复加载更早消息、表情回应变更与断层补齐在挂起后重放时未将最终结果写回内存缓存的问题。

## en

Wired `:message-sync-core` into thread screen refresh merges (Step 1) behind the `mobile_thread_merge_sync_core_v0` feature flag (default OFF), keeping the legacy merge path intact for safe rollback; when enabled, refreshes protect against older body and message-card revisions. Also updated rebased `loadOlder`, reaction mutation, and gap catch-up commits to cache the rebased result actually applied to the timeline.

## ja

機能フラグ `mobile_thread_merge_sync_core_v0`（デフォルト無効）配下で、スレッド画面のリフレッシュマージを `:message-sync-core` 経由にルーティングしました（Step 1）。既存のレガシーマージ経路はフォールバックとして維持され、有効化時はリフレッシュ時に古い本文リビジョンやカードリビジョンへの巻き戻りを防ぎます。あわせて、`loadOlder`・リアクション更新・ギャップ補完のリベース適用後に、実際に適用された結果がメモリキャッシュへ書き込まれるように修正しました。
