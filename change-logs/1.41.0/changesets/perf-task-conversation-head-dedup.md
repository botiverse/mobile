---
type: improved
area: tasks
platforms: [android, ios, desktop]
pull_request: 6930
rollout: full
---

## zh-CN

优化任务会话打开与切换时的流畅度：减少打开任务时对任务头部信息的重复构建与不必要的重绘，在点击指派人时再加载排序候选列表，并在消息首次加载完成时保持任务头部稳定显示，不再因加载态切换而闪动或重建。

## en

Improved responsiveness when opening and switching task conversations by eliminating duplicate task header builds and redundant redraws during message updates, deferring assignee list sorting until the picker opens, and keeping the task header mounted across loading-to-messages transitions without rebuilding it.

## ja

タスク会話を開いたり切り替えたりする際の応答性を改善しました。メッセージ更新時のタスクヘッダーの重複構築や不要な再描画を省き、担当者候補の並び替えをピッカーを開いた時に遅延させ、読み込み中からメッセージ表示への切り替わり時もタスクヘッダーを破棄・再構築せずに維持するようにしました。
