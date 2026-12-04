---
type: fixed
area: notifications
platforms: [android, ios]
rollout: full
---

## zh-CN
- 修复单服务器角标推送缺少或携带 `readSeq = 0` 时覆盖本地 `lastSnapshotReadSeq` 的问题：在 `VersionedBadgeEngine.applySingleServerTerm` 中，当推送未携带正数 `readSeq` 时保留已有的 `lastSnapshotReadSeq`，避免将其清零、误报 `readSeqRegressed` 或影响既有本地降权保持状态。

## en
- Fixed single-server badge push terms without a positive `readSeq` overwriting `lastSnapshotReadSeq` with `0`: `VersionedBadgeEngine.applySingleServerTerm` now preserves the server's existing `lastSnapshotReadSeq` and avoids false `readSeqRegressed` increments while keeping active local holds intact when a push omits `readSeq` or sends `0`.

## ja
- 単一サーバー向けバッジプッシュで正の `readSeq` が省略または `0` の場合に `lastSnapshotReadSeq` が `0` で上書きされる不具合を修正しました。`VersionedBadgeEngine.applySingleServerTerm` が既存の `lastSnapshotReadSeq` を保持し、誤った `readSeqRegressed` 計上を防ぎつつアクティブなローカル保持を維持します。
