---
type: fixed
area: activity
platforms: [android, ios, desktop]
rollout: full
---

## zh-CN
- 在动态里把没有回复的线索或尚未有已读标记的会话标为「完成」后，短时间内刷新列表不再因延迟视图重新弹出，也不会挡住随后到来的第一条新回复：仅当该条目的完成边界与最新消息仍完全相同时最多保持 10 秒，一旦有新消息或变化就立刻显示。

## en
- Marking a thread with no replies (or a conversation with no read-state marker yet) Done in Activity now holds it out of lagging refreshes for up to 10 seconds only while its exact Done frontier and latest message are unchanged, and releases immediately on any new message or change so live replies always show right away.

## ja
- アクティビティで返信のないスレッドや未読状態マーカーがまだない会話を「完了」にしたとき、完了フロンティアと最新メッセージがまったく同じ場合に限り最大 10 秒間だけ遅延更新による再表示を抑え、新しいメッセージや変化が届いたらすぐに解除して表示するようにしました。
