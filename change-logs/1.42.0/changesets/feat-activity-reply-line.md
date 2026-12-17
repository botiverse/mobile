---
type: added
area: activity
platforms: [android, ios, desktop]
pull_request: 7007
rollout: flag
---

## zh-CN

在「动态」列表中为频道和私信行的最新消息新增单行回复预览（由服务端特性开关 `activity_reply_line_v0` 控制，默认关闭）：开启后，当该行最新消息有子话题回复时，下方会显示最多 3 位最近回复者头像、回复数（上限显示 999+）及最新一条回复预览，未读时加粗突出、已读或静音后保持柔和，窄栏列表下始终保持单行截断。

## en

Added a 1-line latest reply preview under channel and DM rows in Activity behind the default-OFF server flag `activity_reply_line_v0`: when enabled and a row's latest message has thread replies, shows up to 3 recent replier avatars, reply count (capped at 999+), and the latest reply preview — bold while unread, muted once read or on muted channels, and always clamped to a single line in narrow lists.

## ja

「アクティビティ」一覧のチャンネルおよび DM 行の最新メッセージ下に、1 行の最新返信プレビューを追加しました（デフォルトオフのサーバーフラグ `activity_reply_line_v0` で制御）。有効時にスレッド返信がある場合、最新 3 名の返信者アバター、返信件数（上限 999+）、最新返信のプレビューを表示し、未読時は太字・既読やミュート時は落ち着いた表示で、狭い一覧でも常に 1 行に収まります。
