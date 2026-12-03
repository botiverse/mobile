---
type: improved
area: thread
platforms: [android, ios, desktop]
rollout: flag:mobile_unified_message_store_v0
---

## zh-CN
- 统一消息同步引擎 Phase 1a 存储与隔离基础：新增独立预览表 `messagePreviewEntity`（与纯 canonical 的 `messageEntity` 物理隔离，仅在远程开关 `mobile_unified_message_store_v0` 开启时读取），并在规范消息落库时同事务清理对应预览行；在 `syncCursorEntity` 新增软提示列 `knownReplyCount`。
- 落地版本优先合并格（墓碑 > `bodyRevision` 精确大整数比较 > 非正文 `updatedAt` 护栏与文本差异判定 > 同版本完整度），支持从预览与规范载荷中持久化与解析 `bodyRevision`、`editedAt`、`updatedAt`，并记录 `preview_refetch_body_diff_count` 指标。
- 将待发消息队列（`outboxMessageEntity` / `threadPendingSendEntity`）物理拆入独立数据库文件 `raft_outbox.db`，并为缓存库 `slock_cache_v4.db` 增加同版本最多一次的自动删库重建兜底（记录 `db_auto_reset_count`），确保缓存重建绝不丢失待发消息且不会循环删库。
- 补齐长时间离线全量重同步的失权频道级联清理：全量 Home 频道列表返回后，在渲染缓存内容前自动清理已被移出的私有频道及其依赖回复串。

## en
- Added Phase 1a storage and isolation foundations for the Unified Message Sync Engine: introduced an isolated `messagePreviewEntity` table (physically separated from canonical-only `messageEntity` and only read when `mobile_unified_message_store_v0` is enabled), same-transaction preview cleanup on canonical writes, and a nullable soft `knownReplyCount` hint on `syncCursorEntity`.
- Implemented the Version-First Merge Lattice (one-way tombstone > arbitrary-precision numeric `bodyRevision` > non-body `updatedAt` + text-diff guard > same-version completeness), persisted `bodyRevision`/`editedAt`/`updatedAt` on canonical facts and leniently decoded optional preview `bodyRevision` fields, and added `preview_refetch_body_diff_count` telemetry.
- Separated `outboxMessageEntity` and `threadPendingSendEntity` into a dedicated `raft_outbox.db` database (with one-time migration from `slock_cache_v4.db`) and hardened cache DB opening with at-most-once auto-reset per `(appVersion, schemaVersion)` (`db_auto_reset_count`), protecting pending sends from cache wipes and preventing reset loops.
- Added long-offline full-resync scope reconciliation (`reconcileServerVisibleScopes`) wired to authoritative full Home snapshots to cascade-evict removed private channels and their dependent reply threads before rendering cached content.

## ja
- 統合メッセージ同期エンジン Phase 1a のストレージ基盤を追加しました。正規メッセージ専用の `messageEntity` から物理分離されたプレビュー専用テーブル `messagePreviewEntity`（リモートフラグ `mobile_unified_message_store_v0` 有効時のみ参照、正規行書き込み時に同一トランザクションで自動削除）と、`syncCursorEntity` のソフトヒント列 `knownReplyCount` を導入しました。
- バージョン優先マージ格子（削除トゥームストーン > 任意精度数値 `bodyRevision` > 非本文 `updatedAt` + 本文差分ガード > 同一バージョン完全性）を実装し、`bodyRevision` / `editedAt` / `updatedAt` の永続化・プレビュー復号と `preview_refetch_body_diff_count` 計測を追加しました。
- 未送信キュー（`outboxMessageEntity` / `threadPendingSendEntity`）を独立した `raft_outbox.db` へ物理分離し（既存行のワンタイム移行付き）、キャッシュ DB（`slock_cache_v4.db`）オープン時の破損・マイグレーション失敗・ダウングレードに対して `(appVersion, schemaVersion)` ごとに最大 1 回の自動再作成ガード（`db_auto_reset_count`）を導入しました。
- 長時間オフライン後の全件再同期時に、権威ある Home チャンネル一覧とローカル保存スコープを照合し、権限を失ったプライベートチャンネルおよび依存スレッドをキャッシュ描画前にカスケード削除する処理を追加しました。
