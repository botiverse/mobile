---
type: improved
area: activity
platforms: [android, ios, desktop]
pull_request: 7039
rollout: flag:activity_reply_line_v0
---

## zh-CN

动态列表的最新回复预览统一采用双层回复树布局，移除单行回复预览与 `activity_reply_tiers_v0` 开关；仍由 `activity_reply_line_v0` 控制是否显示，`activity_item_open` 的布局维度固定为 `tiers`。

## en

The Activity latest-reply preview now always uses the two-tier reply layout; the single-line preview and the `activity_reply_tiers_v0` flag are gone. It still shows only while `activity_reply_line_v0` is on, and `activity_item_open` reports `reply_layout` as `tiers`.

## ja

アクティビティの最新返信プレビューは 2 段返信ツリー表示に一本化しました。1 行表示と `activity_reply_tiers_v0` フラグは廃止し、表示は引き続き `activity_reply_line_v0` で制御され、`activity_item_open` のレイアウト種別は常に `tiers` になります。
