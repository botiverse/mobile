---
type: fixed
area: messaging
platforms: [android, ios, desktop]
rollout: flag:mobile_thread_open_gap_hold_v0
---

## zh-CN
- 离开会话后又收到新消息时，再次打开（定位到最新）不再先显示离开时的旧内容：已知过期的内存缓存不再使用，改用本地存储并以网络结果为准。跳转到指定消息时仍立即显示内存缓存。

## en
- Reopening a conversation that received messages after you left it no longer shows the copy from when you left first: on an open at the latest, an in-memory copy known to be outdated is skipped in favor of the stored copy and the network answer. Jumping to a specific message still shows the in-memory copy at once.

## ja
- 会話を離れた後に新しいメッセージが届いた場合、最新位置で再度開いたときに離れた時点の古い内容が先に表示されなくなりました。古いと分かっているメモリ上のコピーは使わず、保存済みのコピーとネットワークの結果を使います。特定のメッセージへ移動する場合は、引き続きメモリ上のコピーをすぐに表示します。
