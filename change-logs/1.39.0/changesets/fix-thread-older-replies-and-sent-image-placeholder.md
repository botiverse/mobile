---
type: fixed
area: messaging
platforms: [android, ios, desktop]
rollout: full
---

## zh-CN
- 修复往上滚动频道时，较早消息下方的回复条只显示「N 条回复」、不显示回复人头像和最新回复的问题：从本地缓存加载的较早消息现在也会补齐回复摘要。
- 修复发送图片后，消息气泡先短暂显示损坏图标再出图的问题：本机刚发送图片的本地副本加载失败时，改为直接等待服务器上的图片，不再显示损坏图标。

## en
- Fixed reply rows under older channel messages showing only "N replies", without reply avatars or the latest reply, after scrolling up: older messages loaded from the local cache now fetch their reply summaries too.
- Fixed a just-sent image briefly showing a broken-image icon before the image appeared: when the local copy of an image you just sent cannot be loaded, the bubble now waits for the server copy instead of showing the broken icon.

## ja
- チャンネルを上にスクロールしたとき、古いメッセージの返信行に「N 件の返信」だけが表示され、返信者のアバターや最新の返信が表示されない問題を修正しました。ローカルキャッシュから読み込んだ古いメッセージでも返信の概要を取得するようになりました。
- 画像を送信した直後、メッセージの吹き出しに一瞬壊れた画像アイコンが表示されてから画像が表示される問題を修正しました。送信したばかりの画像のローカルコピーを読み込めない場合は、壊れたアイコンを表示せずサーバー上の画像を待つようになりました。
