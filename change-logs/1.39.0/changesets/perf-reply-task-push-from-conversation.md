---
type: fixed
area: thread
platforms: [android, ios]
rollout: full
pull_request: 6719
---

## zh-CN
- 从会话内打开回复和任务会话时更流畅：滑入过程中不再更新背后会话的回复未读标记，已打开过的任务会话在第一帧就显示任务栏，首次打开的任务栏在滑入结束后一次性出现，不再在滑动中途加载并撑开页面。

## en
- Opening a reply thread or a task conversation from inside a conversation is smoother: the conversation underneath no longer updates its unread-replies badge while the new page slides in, a task conversation you opened before shows its task bar from the first frame, and on a first open the task bar appears in one step once the slide ends instead of loading and resizing the page mid slide.

## ja
- 会話内から返信スレッドやタスク会話を開く操作がより滑らかになりました。新しい画面がスライドインしている間は背面の会話の未読返信バッジを更新せず、一度開いたタスク会話は最初のフレームからタスクバーを表示し、初めて開く場合はスライド完了後にタスクバーが一度に表示されるため、スライド途中で読み込まれて画面がずれることがなくなりました。
