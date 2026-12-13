---
type: fixed
area: activity
platforms: [android, ios, desktop]
pull_request: 6834
rollout: full
---

## zh-CN

消除三处撤销提示结束后的画面闪回：在动态页取消关注消息列后，列表提交或立即下拉刷新时，该行不会再短暂闪回或带着旧未读重新出现；在会话中将消息「仅对我删除」或「对所有人删除」时，5 秒撤销结束后不会再闪出一帧原文；在动态「待回答」中关闭问题卡片时，撤销时间结束到关闭完成期间会一直保持「已关闭」状态，不会短暂退回打开的卡片。

## en

Fixed three brief visual flickers right after an Undo window ends: unfollowing a thread on Activity no longer flashes the row back for a moment or brings it back with old unread counts during an immediate refresh; deleting a message just for you or for everyone no longer flashes the original message for a frame when the 5-second Undo window closes; and closing a card from Activity's "To answer" list now stays shown as Closed while the close finishes instead of briefly reverting to an open card.

## ja

「元に戻す」の受付が終わった直後に起きていた3つの画面のちらつきを修正しました。アクティビティでスレッドのフォローを解除したあと、確定時や直後の更新で行が一瞬再表示されたり古い未読数つきで戻ったりしなくなりました。メッセージを「自分だけに削除」または「全員から削除」した際、5秒の受付終了時に元の本文が一瞬見えることがなくなりました。アクティビティの「要回答」でカードを閉じた際も、完了するまで「終了」のまま表示され、開いたカードに一瞬戻らなくなりました。
