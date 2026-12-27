---
type: added
area: tasks
platforms: [android, ios, desktop]
pull_request: 7253
rollout: flag:task_dependencies_write
---

## zh-CN

支持任务依赖关系（「在其后开始」与「在其前完成」）：任务头部属性区展示可点击跳转的前置/后置任务芯片，可在开启功能开关后通过「添加」或顶部菜单「添加依赖」搜索添加前置任务并支持移除与冲突提示；存在未完成前置任务时，任务卡片与列表行会显示「在 #N 之后 / 在 N 个任务之后」标记，且状态菜单会禁用「进行中」并说明原因；同时支持任务历史记录与依赖变更系统通知的多语言展示。

## en

Added task dependencies ("Starts after" and "Comes before"): the task head now shows clickable dependency chips with removal controls and, when enabled, a searchable dependency picker from both "Starts after" and the overflow menu with inline refusal feedback. Tasks with unfinished prerequisites show an "After #N" / "After N tasks" badge on board cards and compact list rows and hold the "In Progress" status option with the reason, while task history events and dependency conversation notices render in all supported locales.

## ja

タスクの依存関係（「この後に開始」「この前に完了」）を追加しました。タスクヘッダーにタップして開ける依存タスクチップと削除ボタンを表示し、機能フラグ有効時は「この後に開始」行と `⋯` メニューの「依存タスクを追加」から検索して追加でき、エラー時は理由を表示します。未完了の前提タスクがある間は、カード・一覧行に「#N の後 / N 件の後」バッジを表示し、ステータスメニューの「進行中」を理由付きで無効化します。履歴イベントや会話内の依存関係通知も全言語でローカライズされます。
