---
type: fixed
area: messaging
platforms: [android, ios, desktop]
rollout: flag:mobile_thread_open_gap_hold_v0
---

## zh-CN
- 打开会话时，若磁盘缓存已知缺少更新的消息，列表会先显示缓存，并等待最新一页（自打开起最多 400 毫秒）再定位到最新消息，避免先停在旧消息末尾再被网络结果顶开。等待期间若手动滑动列表，列表停在滑动后的位置。

## en
- Opening a conversation whose stored copy is known to miss newer messages shows that copy but waits for the latest page (up to 400 ms from the open) before settling on the newest message, instead of settling on the old end and then being pushed away by the network answer. Scrolling during the wait keeps the list where you scrolled it.

## ja
- 保存済みのコピーに新しいメッセージが欠けていると分かっている会話を開くと、そのコピーを表示したうえで最新ページを待ってから（開いてから最大 400 ミリ秒）最新メッセージに位置合わせし、古い末尾に一度止まってからネットワークの結果で押し流されることを避けます。待機中にスクロールした場合は、スクロールした位置のままになります。
