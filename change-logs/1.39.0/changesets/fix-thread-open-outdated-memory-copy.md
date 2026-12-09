---
type: fixed
area: messaging
platforms: [android, ios, desktop]
rollout: full
---

## zh-CN
- 离开会话后又收到新消息时，再次打开不再先显示离开时的旧内容：已知过期的内存缓存不再使用，改用本地存储并以网络结果为准。

## en
- Reopening a conversation that received messages after you left it no longer shows the copy from when you left first: an in-memory copy known to be outdated is skipped in favor of the stored copy and the network answer.

## ja
- 会話を離れた後に新しいメッセージが届いた場合、再度開いたときに離れた時点の古い内容が先に表示されなくなりました。古いと分かっているメモリ上のコピーは使わず、保存済みのコピーとネットワークの結果を使います。
