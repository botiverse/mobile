---
type: fixed
area: activity
platforms: [android, ios, desktop]
pull_request: 6829
rollout: full
---

## zh-CN

在动态里，一条不计入未读的新消息（例如你自己发的消息）到达后，这一行的未读数有时会停在旧的数字上，即使服务器已经给出了更少的未读数。现在这一行会显示服务器给出的未读数。

## en

In Activity, after a new message that does not count as unread arrived (such as one you sent), a row could keep showing its old unread count even after the server sent a lower one. The row now shows the server's count.

## ja

アクティビティで、未読として数えない新しいメッセージ（自分が送ったメッセージなど）が届いた後、サーバーがより少ない未読数を返しても、行に古い未読数が表示されたままになることがありました。現在はサーバーの未読数が表示されます。
