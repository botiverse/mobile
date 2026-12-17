---
type: added
area: activity
platforms: [android, ios, desktop]
pull_request: 7016
rollout: flag
flag: activity_reply_tiers_v0
---

## zh-CN

在动态列表最新回复预览中新增双层回复树布局实验（`activity_reply_tiers_v0`，需在服务端同时开启 `activity_reply_line_v0`）：在频道与私信最新消息下方以树形引导线展示最近两条回复，各自带发送者头像、独立未读加粗与时间显示，并在上方标注剩余回复数，同时补齐 8 种语言和 `activity_item_open` 埋点的布局维度。

## en

Added a flag-gated tiered reply preview layout in Activity (`activity_reply_tiers_v0`, active alongside `activity_reply_line_v0`): channel and DM rows can display the two newest replies beneath the latest message connected by a tree guide, each with its own sender avatar, independent unread emphasis, and timestamp, plus an "N earlier replies" header across all 8 locales and `reply_layout` analytics attribution on `activity_item_open`.

## ja

アクティビティの最新返信プレビューに、フラグ制御の 2 段返信ツリー表示（`activity_reply_tiers_v0`、`activity_reply_line_v0` と併用）を追加しました。チャンネルおよび DM 行の最新メッセージの下にガイド線でつながる最新 2 件の返信をそれぞれのアイコン・未読強調・時刻付きで表示し、上部に残りの返信件数（8 言語対応）を表示するとともに、`activity_item_open` イベントへレイアウト種別を付与します。
