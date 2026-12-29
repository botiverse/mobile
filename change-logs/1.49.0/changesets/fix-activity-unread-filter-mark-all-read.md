---
type: fixed
area: activity
platforms: [android, ios, desktop]
rollout: flag
flag: read_all_position_v0
pull_request: 7280
---

## zh-CN

修复在「动态」页点击「全部已读」后（包括在「未读」筛选下点击再切回「全部」），旧未读数与条目角标短暂回弹或残留的问题：本地筛选缓存同步清空立即生效，配合服务端全部已读进度开关在后端数据追平前持续保持已读状态。

## en

Fixed Activity unread counts and row badges briefly reappearing after tapping "Mark all as read" (including under the Unread filter and switching back to All): local filter caches clear immediately, and with the server-side rollout flag enabled the list and badge hold the cleared state until the server confirms the read-all is included.

## ja

アクティビティ画面で「すべて既読にする」を押した後（「未読」フィルターで押して「すべて」に戻した場合を含む）に、以前の未読数やバッジが一時的に再表示される問題を修正しました。ローカルのフィルターキャッシュは即座にクリアされ、サーバー側のロールアウトフラグ有効時はサーバーが既読処理を反映するまで既読状態を維持します。
