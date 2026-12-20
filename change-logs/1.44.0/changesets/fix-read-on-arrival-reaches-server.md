---
type: fixed
area: activity
platforms: [android, ios, desktop]
pull_request: 7069
rollout: full
---

## zh-CN

修复：在会话里看到新消息后，如果马上离开会话、往上滚动或切走，这条消息在手机上显示已读，但服务器没有记下这次已读，其他设备或重新安装后又会变回未读（提及也是）。现在这类已读一定会发到服务器。

## en

Fixed: if you left a conversation, scrolled up or switched away right after a new message arrived, the message showed as read on your phone but the read never reached the server, so it came back as unread (mentions included) on your other devices or after reinstalling. These reads now always reach the server.

## ja

修正：新しいメッセージが届いた直後に会話を離れたり、上にスクロールしたり、別の画面に切り替えたりすると、スマートフォンでは既読と表示されるのにサーバーには既読が届かず、他のデバイスや再インストール後に未読（メンションを含む）に戻ることがありました。このような既読も必ずサーバーに届くようになりました。
