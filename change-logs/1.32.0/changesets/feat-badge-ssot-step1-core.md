---
type: improved
area: notifications
platforms:
  - android
  - ios
  - desktop
rollout: full
---

## zh-CN

引入按服务器版本化的角标单一数据源（SSOT）核心状态机与推送版本化更新：
- 在共享数据层新增持久化状态机 `RaftVersionedBadgeStore`：按服务器维护单调 `computedAt` 水位与仅由全量快照更新的 `lastMembershipComputedAt` 成员水位，支持 `ReadSeq`、`TimeOnly`（30 秒）与无 `X-Raft-Read-Seq` 兜底 `UntilNextSnapshot` 三种本地降权保持模式，并在退出登录或切换账号时彻底清空状态。
- 在阅读/全部已读 HTTP 响应上解析并透传 `X-Raft-Read-Seq` 响应头，提前建立本地已读序列保护，防止延迟推送覆盖本地清零结果。
- 在 Android FCM 与 iOS APNs 的 `alert`、`sync`、`retract` 推送路径上接入按服务器版本化条目替换（`serverId`、`serverBadge`、`computedAt`、`readSeq`），丢弃过期推送角标更新的同时保留撤回与通知展示，并向下兼容旧版服务端。

## en

Added the per-server versioned badge single-source-of-truth (SSOT) core state machine, `X-Raft-Read-Seq` header capture, and versioned push term replacement:
- Added `RaftVersionedBadgeStore` (`VersionedBadgeEngine`) in `compose/shared-data` with persisted per-server `computedAt` watermarks, full-snapshot-only `lastMembershipComputedAt` membership pruning, bounded local lowering holds (`ReadSeq`, 30 s `TimeOnly`, and `UntilNextSnapshot` fallback when `X-Raft-Read-Seq` is absent), Step 1 reconciliation diagnostics counters, and strict sign-out / account-switch clearing.
- Captured the `X-Raft-Read-Seq` response header on read and read-all HTTP writes (`channels/:id/read`, `channels/:id/read-all`, `channels/:id/conversation-read-all`, and `channels/inbox/read-all`, excluding mark-unread) and forwarded it through `ReadReceiptResult`, `ReadReceiptCoordinator`, and `RaftThreadApiClient`.
- Wired Android FCM (`alert`, `sync`, `retract`) and iOS APNs (`sync`, `retract`) push handlers to replace only the triggering server's versioned term (`serverId`, `serverBadge`, `computedAt`, `readSeq`), suppressing stale badge overwrites without suppressing notification delivery or retraction, while preserving legacy `badge` fallback for older servers.

## ja

サーバー単位のバージョン管理バッジ単一ソース（SSOT）コアステートマシン、`X-Raft-Read-Seq` ヘッダー取得、およびプッシュのバージョン単位更新を追加しました：
- `compose/shared-data` に永続化対応の `RaftVersionedBadgeStore` を追加し、サーバー別 `computedAt` ウォーターマーク、フルスナップショット専用の `lastMembershipComputedAt` メンバーシップ整理、3 種類のローカル保持モード（`ReadSeq`、30 秒の `TimeOnly`、`X-Raft-Read-Seq` 欠落時の `UntilNextSnapshot`）、およびログアウト／アカウント切替時の完全クリアを実装しました。
- 既読・一括既読 HTTP レスポンスから `X-Raft-Read-Seq` ヘッダーを取得し（未読マークは対象外）、`ReadReceiptResult` および既読コーディネーター経由で状態マシンへ伝搬します。
- Android FCM（`alert`・`sync`・`retract`）および iOS APNs（`sync`・`retract`）で対象サーバーの項目のみをバージョン検証付きで置換し、古いプッシュによるバッジ上書きを抑止しつつ通知表示・取り消しおよび旧サーバー互換フォールバックを維持します。
