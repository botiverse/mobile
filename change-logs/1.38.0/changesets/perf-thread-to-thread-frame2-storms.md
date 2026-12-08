---
type: improved
area: thread
platforms: [android, ios, desktop]
rollout: full
---

## zh-CN
- 优化从会话内打开回复串与任务会话时的切页流畅度：减少回复串打开后多余的列表和输入栏重绘、避免无关任务未读变化干扰当前会话，并将任务会话的附加详情与成员刷新延后到页面滑入完成后进行。

## en
- Improved transition smoothness when opening reply threads and task conversations from another conversation by avoiding redundant message-list and composer redraws on open, keeping unrelated followed-task unread updates from disrupting the open conversation, and waiting until the slide animation settles before loading secondary task details and channel members.

## ja
- 会話内から返信スレッドやタスク会話を開く際の切り替えの滑らかさを改善しました。表示直後のメッセージ一覧や入力欄の不要な再描画と、無関係なタスクの未読更新による現在会話への影響を抑え、タスク会話の追加詳細やメンバー読み込みをスライド完了後に行うようにしました。
