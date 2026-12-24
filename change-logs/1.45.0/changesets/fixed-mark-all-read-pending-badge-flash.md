---
type: fixed
area: activity
platforms: [android, ios, desktop]
pull_request: 7174
rollout: full
---

## zh-CN

修复了在消息较多的服务器点击「全部已读」后，服务端还在后台写入时左上角仍短暂显示残留未读数的问题。

## en

Fixed a stale unread count briefly reappearing in the Activity header after tapping Mark All as Read on a large server while the server is still finishing the write.

## ja

メッセージの多いサーバーで「すべて既読」を押した直後、サーバー側の反映完了前にヘッダーへ古い未読件数が一時的に戻る問題を修正しました。
