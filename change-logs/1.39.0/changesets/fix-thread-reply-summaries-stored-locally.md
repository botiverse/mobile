---
type: fixed
area: messaging
platforms: [android, ios, desktop]
rollout: full
---

## zh-CN
- 修复往上滚动频道时，较早消息下方的回复条只显示「N 条回复」、不显示回复人头像和最新回复的问题：每条消息的回复摘要（回复人、最新回复、回复数）现在和消息一起保存在本机，并随新回复和编辑实时更新，从本地加载的较早消息与在线加载的一样完整，且不再额外请求网络。

## en
- Fixed reply rows under older channel messages showing only "N replies", without reply avatars or the latest reply, after scrolling up: each message's reply summary (who replied, the latest replies, the reply count) is now stored on the device with the message and kept current as replies arrive or are edited, so older messages loaded from the device are as complete as those loaded online, with no extra network request.

## ja
- チャンネルを上にスクロールしたとき、古いメッセージの返信行に「N 件の返信」だけが表示され、返信者のアバターや最新の返信が表示されない問題を修正しました。各メッセージの返信の概要（返信者、最新の返信、返信数）をメッセージと一緒に端末に保存し、新しい返信や編集に合わせて更新するようになったため、端末から読み込んだ古いメッセージもオンラインで読み込んだものと同じように表示され、追加の通信も発生しません。
