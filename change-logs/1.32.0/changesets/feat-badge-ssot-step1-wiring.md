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

接入版本化角标单一数据源（SSOT）的 HTTP/实时对账通路与 Step 1 观测指标：
- 同步实时协议 `notification:badge` 事件并在进程级实时域事件入口直接更新 `RaftVersionedBadgeStore`，乱序过期快照静默丢弃、不回退系统角标。
- 新增账号级 `GET /api/me/badge` 对账客户端与协调器（不携带 `X-Server-Id`）：在冷启动、切回前台、实时重连和 30 秒本地保持到期时自动对账；`503`/`403` 保持当前角标不清零，`429` 严格遵守 `Retry-After` 退避窗口，旧版服务端返回 `404`/`405`/`501` 时自动回退到原有 Activity 角标路径。
- 在收到全量版本化快照后，以 `RaftVersionedBadgeStore` 作为应用角标唯一写入源，并在 Activity 标记完成、取消关注线程及已读操作上补充本地降权保持；同步在 `mobile.badge.reconciled` 上报完整的 Step 1 版本差距、过时丢弃计数、保持到期与 `last_written_badge`/`ms_since_last_push` 遥测字段。

## en

Wired the versioned badge single-source-of-truth (SSOT) HTTP/realtime reconciliation pipeline and Step 1 badge telemetry:
- Synced the realtime contract for `notification:badge` and wired process-level realtime ingestion into `RaftVersionedBadgeStore`, dropping out-of-order snapshots and malformed payloads fail-closed without regressing the OS badge.
- Added an account-scoped `GET /api/me/badge` client (omitting `X-Server-Id`) and `RaftVersionedBadgeSyncController` that reconciles on cold launch, warm foreground return, realtime reconnect, and `T = 30 s` local hold expiry, preserves the current badge on `503`/`403`, respects `429` `Retry-After` backoff windows, and falls back to the legacy Activity badge path on `404`/`405`/`501`.
- Made `RaftVersionedBadgeStore` the single badge writer in `AppShellNotificationBadgeEffects` once a full snapshot has been applied (preserving legacy fallback beforehand), extended Activity local lowering holds (mark-all-read without `readSeq`, Done, object Done, unfollow, and read), and wired all Step 1 `mobile.badge.reconciled` telemetry fields (including `last_written_badge`, `ms_since_last_push`, signed bounded `version_gap_ms`, stale-drop counters, and hold-expiry metrics) across Android and iOS.

## ja

バージョン管理バッジ単一ソース（SSOT）の HTTP／リアルタイム照合経路と Step 1 テレメトリを接続しました：
- リアルタイム契約に `notification:badge` を同期し、プロセスレベルのリアルタイム入口から `RaftVersionedBadgeStore` へ直接反映するようにしました（古いスナップショットや不正ペイロードはフェイルクローズで破棄し、OS バッジを巻き戻しません）。
- アカウント単位（`X-Server-Id` なし）の `GET /api/me/badge` クライアントと `RaftVersionedBadgeSyncController` を追加し、コールド起動・フォアグラウンド復帰・再接続・30 秒保持期限切れ時に照合します。`503`／`403` では現行バッジを維持し、`429` の `Retry-After` バックオフを遵守し、旧サーバー（`404`／`405`／`501`）では従来の Activity バッジ経路へフォールバックします。
- フルスナップショット適用後は `RaftVersionedBadgeStore` をアプリバッジの単一ライターとし、Activity のローカル減算保持（既読・完了・スレッドフォロー解除）と `mobile.badge.reconciled` の全 Step 1 計測項目を Android／iOS 双方に組み込みました。
