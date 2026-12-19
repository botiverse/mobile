---
type: fixed
area: messaging
platforms: [android, ios, desktop]
pull_request: 7042
rollout: flag
---

## zh-CN

修复在动态中已读的会话里自己发送回复后，该行偶尔又变回未读（含 @ 标记）的问题；由智能体代你发送的消息或静默记录不再被当作你已读。

## en

Fixed an Activity row you had already read sometimes turning unread again (with its @) right after you replied there; messages an assistant sent for you and silent records no longer count as your read.

## ja

アクティビティで既読にした会話に自分が返信した直後、その行が未読（@ 付き）に戻ることがある問題を修正しました。アシスタントが代理で送ったメッセージやサイレント記録は、あなたの既読として扱われなくなりました。
