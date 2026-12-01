---
type: added
area: agents
platforms: [android, ios, desktop]
pull_request: 6191
rollout: flag:agent_migration_batch_v0
---

## zh-CN
在会话中支持原生批量迁移智能体卡片（`agent:migrate_batch`）：点击「检查并确认」可在原生确认页按顺序查看每项迁移的实时预检项与状态、提交确认或撤回卡片；迁移开始后，卡片会保持展开并显示「运行中」状态和「查看进度」按钮，可随时查看各项迁移进度或「此项完成后停止」。

## en
Added native support for batch agent migration cards (`agent:migrate_batch`) in conversations: tapping "Check and confirm" opens the native confirmation sheet showing each ordered move, live preflight checks, confirmation, and owner/admin withdrawal. While a batch is running, the card stays expanded with a "Running" status and a "View progress" button to monitor per-move progress or stop after the current move.

## ja
会話内でエージェントの一括移行カード（`agent:migrate_batch`）にネイティブ対応しました。「確認して承認」をタップすると、順番どおりの移行リストやリアルタイムの事前チェック結果の確認、承認、オーナー／管理者による取り下げをアプリ内で完結できます。移行の実行中はカードが展開されたまま「実行中」ステータスと「進捗を表示」ボタンが表示され、各項目の進捗確認や「この移行の後に停止」が行えます。
