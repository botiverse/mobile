---
type: fixed
area: chat
platforms: [android, ios, desktop]
pull_request: 7195
rollout: full
---

## zh-CN

修复了应用从后台恢复并点开系统通知时，若恰逢访问令牌静默刷新，会话页面可能一直停在加载中、无法显示消息的问题。

## en

Fixed conversations opened from a system notification after returning from the background staying stuck on loading when an access token refreshed silently mid-fetch.

## ja

バックグラウンドからの復帰直後に通知から会話を開いた際、アクセストークンのバックグラウンド更新と重なると読み込み中のままメッセージが表示されない不具合を修正しました。
