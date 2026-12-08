---
type: fixed
area: messaging
platforms: [android, ios, desktop]
rollout: full
---

## zh-CN
- 修复外部频道中来自其他服务器的消息列引用与跨服跳转链接在本服频道名不同或读者未加入对方服务器时无法打开的问题，现在会在读者所在服务器的对应外部频道中直接打开。

## en
- Fixed thread references and thread hand-off links in shared channels failing to open when the channel has a different local name or the reader is not a member of the sender's server; they now open directly in the reader's own server copy.

## ja
- 外部チャンネルで他サーバーから書かれたスレッド参照や引き継ぎリンクが、ローカルのチャンネル名が異なる場合や相手サーバー未参加の場合に開けない問題を修正しました。自身のサーバー上の対応する外部チャンネルで直接開くようになります。
