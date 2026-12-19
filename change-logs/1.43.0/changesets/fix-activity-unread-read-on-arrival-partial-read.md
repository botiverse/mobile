---
type: fixed
area: activity
platforms: [android, ios, desktop]
pull_request: 7043
rollout: full
---

## zh-CN

修复 Activity 未读数与服务器不一致的三种情况：在打开的会话里刚读到的消息，不会因为列表在已读写入服务器之前刷新而重新显示为未读；只读到会话中较早消息时（例如向上滚动或最新回复还没显示），不再把整行标为已读；一个不在列表里的会话收到消息后再被同步列出时，之前那条消息也会计入未读，不再少算。

## en

Fixed three cases where Activity's unread count disagreed with the server: a message read as it arrived in an open conversation no longer shows unread again when the list refreshes before the read reaches the server; reading only part of a conversation (scrolled up, or the newest reply not shown yet) no longer marks the whole row read; and a message that arrived for a conversation not yet listed is now counted when sync lists that row, instead of being missed.

## ja

Activity の未読数がサーバーと食い違う 3 つのケースを修正しました。開いている会話で届いたときに既読になったメッセージは、既読がサーバーに届く前に一覧が更新されても未読に戻らなくなりました。会話の一部だけを読んだ場合（上にスクロールしている、最新の返信がまだ表示されていないなど）に行全体が既読になることはなくなりました。一覧にまだない会話に届いたメッセージも、同期でその行が一覧に加わったときに未読として数えられるようになりました。
