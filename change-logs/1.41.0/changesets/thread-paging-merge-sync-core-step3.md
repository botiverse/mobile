---
type: improved
area: thread
platforms: [android, ios, desktop]
rollout: flag:mobile_thread_merge_sync_core_v0
---

## zh-CN

在特性开关 `mobile_thread_merge_sync_core_v0`（默认关闭）后接入消息同步核心（`:message-sync-core`）用于会话历史分页合并（Step 3）：保留原有 `Legacy` 合并路径作为回退，开关关闭时行为完全不变；开启后网络与本地持久化旧消息分页（`ThreadPaging` 及 `withNewerServerCopiesFrom`）统一通过 `:message-sync-core`（`SparsePatch` 模式）合并，保护持久化页缺失的代理发送标签、外部提及范围与消息卡片、已回答卡片及双向撤回墓碑。

## en

Wired `:message-sync-core` into thread older-paging merges (Step 3) behind the `mobile_thread_merge_sync_core_v0` feature flag (default OFF), keeping the `Legacy` path intact with identical flag-OFF behavior; when enabled, network and durable older-page merges (`ThreadPaging` and `withNewerServerCopiesFrom`) route through `:message-sync-core` in `SparsePatch` mode to preserve delegated labels, external mention spans, message/action cards, and bidirectional retraction tombstones.

## ja

機能フラグ `mobile_thread_merge_sync_core_v0`（デフォルト無効）配下で、スレッドの過去ページ読み込みマージ（Step 3）を `:message-sync-core` 経由にルーティングしました。`Legacy` 経路はフォールバックとして維持され、フラグ無効時の挙動は完全に不変です。有効化時はネットワークおよびローカル永続ストアからの過去ページマージ（`ThreadPaging`・`withNewerServerCopiesFrom`）が `SparsePatch` モードで `:message-sync-core` を経由し、代理送信ラベル・外部メンション範囲・メッセージ/アクションカード・双方向の取り消しトゥームストーンを保護します。
