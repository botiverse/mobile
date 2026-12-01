---
type: improved
area: agents
platforms: [android, ios, desktop]
rollout: full
pull_request: 6287
---

## zh-CN
- 迁移 Agent 弹窗在打开时会读取该 Agent 当前运行中的 Worker 列表并展示非阻塞警告横幅，说明迁移将中止其当前轮次并随 Agent 迁移工作目录与未完成消息；批量迁移确认弹窗新增「运行中的 Worker」检查项与「警告」状态展示（不阻塞确认）。

## en
- The Move Agent dialog now checks for running Workers when opened and displays a non-blocking warning banner explaining that moving stops their current turn while carrying over their directories and unfinished messages; the batch migration confirmation dialog now renders the `workers_running` check with a `warning` status without blocking confirmation.

## ja
- エージェント移行ダイアログを開く際に実行中の Worker を確認し、移行によって現在のターンが終了する一方でディレクトリと未完了メッセージが移行される旨の非ブロッキング警告バナーを表示します。一括移行確認ダイアログでも「実行中の Worker」チェック項目と「注意」ステータス（確認をブロックしない）を表示します。
