---
type: fixed
area: activity
platforms: [android, ios, desktop]
pull_request: 6828
rollout: full
---

## zh-CN

在动态里读过一个会话后，如果在读的那一刻刚好有新消息到达，这条会话有时会一直显示为已读，直到下次刷新。现在服务器确认已读后，会马上重新读取这一行，新消息会及时显示为未读。

## en

After you read a conversation in Activity, a message that arrived at that same moment could stay hidden as read until the next refresh. Once the server confirms your read, the row is now read again right away, so the new message shows as unread.

## ja

アクティビティで会話を読んだ瞬間に新しいメッセージが届いた場合、次に更新されるまで既読のまま表示されることがありました。現在はサーバーが既読を確認した時点でその行をすぐに読み直すため、新しいメッセージが未読として表示されます。
