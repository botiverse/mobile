---
type: fixed
area: thread
platforms: [android, ios, desktop]
pull_request: 6264
rollout: full
---

## zh-CN

修复点消息里的小按钮时误打开回复串的问题：例如“显示翻译”这种很小的链接，手指稍微点偏（点在图标上或链接下方几像素）时，以前会打开这条消息的回复串而不是翻译。现在消息里所有可点的元素（翻译开关、任务标签、表情回应、回复数、已保存标记、附件、引用卡片、任务列表、回复预览等）点中或点在旁边一点点，都只执行它自己的操作；只有点在消息的空白文字区域才会打开回复串。另外，只有一两条回复的回复串现在和网页一样从顶部开始显示，上方不再留出一大片空白。

## en

Fixed taps on small controls in a message opening its reply thread: a finger landing on the icon or just under a small link such as "Show translation" used to open the thread instead of translating. Every control in a message (translation toggle, task chip, reactions, the replies badge, the Saved badge, attachments, quoted and artifact cards, task lists, reply previews) now gets the tap when it lands on it or just beside it; only the rest of the message opens the thread. A reply thread with only a reply or two now starts at the top, as on the web, instead of under a screen of blank space.

## ja

メッセージ内の小さな操作をタップしたときに返信スレッドが開いてしまう問題を修正しました。「翻訳を表示」のような小さなリンクで、アイコンやリンクのすぐ下を押すと翻訳ではなくスレッドが開いていました。メッセージ内のすべての操作（翻訳の切り替え、タスクチップ、リアクション、返信数バッジ、保存済みバッジ、添付ファイル、引用・アーティファクトカード、タスク一覧、返信プレビュー）は、その上またはすぐ近くを押せばその操作だけが実行され、スレッドはそれ以外の場所を押したときだけ開きます。また、返信が 1〜2 件しかないスレッドは Web 版と同じく上から表示され、上部に大きな空白が残らなくなりました。
