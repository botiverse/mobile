---
type: improved
area: computers
platforms: [android, ios, desktop]
rollout: full
---

## zh-CN
- 在批量迁移智能体进度弹窗中，当没有待开始的后续迁移项时（例如只剩最后一项正在迁移），隐藏「本次迁移后停止」按钮与对应说明（`botiverse/slock#18071`）。
- 为版本过旧被拒绝连接的计算机重装提示补充 `slock.computer.version_notice` 遥测上报（`botiverse/slock#18135`）：每次会话每台计算机仅在首次展示时上报 `shown`，并在复制安装命令成功或打开安装指南时上报 `action`（`copy_command` / `install_guide`），仅对 `reinstall` 层级生效且仅在 `machine_id` 为 UUID 格式时附带。

## en
- Hid the Stop button and stop note in the agent migration batch progress dialog when no queued moves remain to hold back (such as on the final running move) (`botiverse/slock#18071`).
- Added `slock.computer.version_notice` telemetry for the refused-Computer reinstall notice (`botiverse/slock#18135`), recording `shown` once per session per Computer and `action` (`copy_command` on successful clipboard write, `install_guide` on opening the guide) for the `reinstall` tier only, with `machine_id` included only when UUID-shaped.

## ja
- エージェント一括移行の進行ダイアログで、待機中の移行が残っていないとき（最後の移行を実行中の場合など）は停止ボタンと注記を非表示にしました（`botiverse/slock#18071`）。
- バージョン制限で接続を拒否されたコンピューターの再インストール通知に `slock.computer.version_notice` テレメトリを追加しました（`botiverse/slock#18135`）。`reinstall` ティアに限り、セッションごとにコンピューター単位で初回表示時に `shown` を記録し、インストールコマンドのコピー成功時（`copy_command`）およびインストールガイドを開いたとき（`install_guide`）に `action` を記録します（`machine_id` は UUID 形式のときのみ付与）。
