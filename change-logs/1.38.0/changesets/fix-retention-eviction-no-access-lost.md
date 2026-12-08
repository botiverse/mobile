---
type: fixed
area: messaging
platforms: [android, ios, desktop]
rollout: full
---

## zh-CN
- 修复打开回复子线程后偶发提示「此会话已不可用」并自动退回的问题：本地缓存按容量或过期策略清理时改为发出 `RetentionPruned` 信号（不再误用权限失效信号），同时锁定当前正在查看的会话及其父频道免被本地清理，并在从内存缓存重新打开会话时刷新最近访问时间。

## en
- Fixed an issue where opening a reply thread could falsely toast "Conversation unavailable" and kick the user back when background cache retention pruned the thread: local LRU/TTL/cap pruning now emits `RetentionPruned` instead of `ScopeEvicted` (keeping open UI intact), actively observed scopes and their parent channel/DM are pinned against local retention pruning, and reopening a conversation from memory cache refreshes its SQLite `lastUserAccessAtMs`.

## ja
- 返信スレッドを開いた直後に「この会話は利用できません」と表示されて前の画面へ戻される不具合を修正しました。ローカルキャッシュの容量・期限による削除では権限喪失用の `ScopeEvicted` ではなく `RetentionPruned` を通知するように分離し、現在閲覧中のスレッドと親チャンネル／DMをローカル削除対象から保護するとともに、メモリキャッシュから再オープンした際にも最終アクセス時刻を更新するようにしました。
