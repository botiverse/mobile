---
type: fixed
area: notifications
platforms: [android, ios]
rollout: full
---

## zh-CN
- 修复正常进入频道/私聊/线程已读后应用角标仍可能被滞后的实时或推送快照回调偏多的问题：将常规已读确认接入版本化角标本地降权与 `ReadSeq` 保持，并在 `VersionedBadgeEngine` 中拦截 `0 < incomingReadSeq < localReadSeq` 的滞后非 HTTP 抬高写入，同时在 `mobile.badge.reconciled` 上报按来源拆分的 `read_seq_guarded_*` 拦截计数。

## en
- Fixed app icon badges reverting upward ("too many") after reading channels, DMs, or threads when lagging realtime or push badge snapshots arrive with an older `readSeq`: normal read-receipt completions now lower the local versioned badge count and arm `ActiveBadgeHold.ReadSeq`, `VersionedBadgeEngine` guards lagging non-HTTP raises (`0 < incomingReadSeq < localReadSeq`), and `mobile.badge.reconciled` reports per-source `read_seq_guarded_*` counters.

## ja
- チャンネル・DM・スレッドを既読にした後、古い `readSeq` を持つ遅延リアルタイム/プッシュのバッジスナップショットによってアプリアイコンのバッジ数が上書き増加する問題を修正しました。通常の既読確認でローカルのバージョン管理バッジ数を下げて `ActiveBadgeHold.ReadSeq` を設定し、`0 < incomingReadSeq < localReadSeq` の遅延非 HTTP 増加をガードするとともに、`mobile.badge.reconciled` にソース別の `read_seq_guarded_*` カウンターを追加しました。
