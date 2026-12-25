---
type: fixed
area: apps
platforms: [android, ios, desktop]
rollout: full
---

## zh-CN

修复了消息内 App 卡片和操作卡片中将来的截止时间显示成「此刻」的问题，现在会正常显示未来时间（如「7 天后」），同时仍对 2 分钟以内的时钟偏差做兼容。

## en

Fixed future timestamps inside App and action cards rendering as "this minute" instead of future relative times (such as "in 7 days"), while still clamping small clock skew within 2 minutes.

## ja

アプリカードやアクションカード内の将来の期限が「1 分以内」と表示される問題を修正し、「7 日後」のように正しく表示されるようにしました（2 分以内の時刻ずれは引き続き補正します）。
