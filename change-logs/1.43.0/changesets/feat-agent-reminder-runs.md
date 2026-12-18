---
type: added
area: agents
platforms: [android, ios, desktop]
pull_request: 7032
rollout: flag
flag: reminder_runs_v0
---

## zh-CN

在智能体主页的「提醒」页面中新增定时提醒执行记录与状态展示（由服务端特性开关 `reminder_runs_v0` 控制，默认关闭）：开启后可查看每条提醒最近一次是否准时执行（准时/延迟补响及跳过次数/到点未响/尚未运行）、最近 7 天已触发的一次性提醒与 Reminder App 提示，在分组版智能体主页中还可点进单条提醒查看按天分组的 30 天运行历史及每次执行后创建的任务，并支持创建者与服务器管理员从对话中的提醒系统通知直接跳转查看（纯只读），同时补齐全部 8 种语言文案。

## en

Added read-only reminder run status and execution history on Agent Profiles behind the default-OFF server flag `reminder_runs_v0`: when enabled, each built-in reminder shows whether it ran on time, ran late (with skipped slots), missed its slot, or hasn't gone off yet, alongside a 7-day fired one-time reminders section and Reminder App notes. In the grouped Agent Profile layout, tapping a reminder opens a day-grouped 30-day run history (20 runs per page) listing tasks created by each turn, and reminder system notices open that reminder directly for the agent's creator and server owners or admins, localized across all 8 languages.

## ja

エージェントプロフィールの「リマインダー」画面に、デフォルトオフのサーバーフラグ `reminder_runs_v0` で制御される閲覧専用の実行状況・履歴表示を追加しました。有効時には各リマインダーの定刻実行・遅延補完（スキップ回数含む）・未実行・未発火の状態、直近 7 日間の実行済み単発リマインダー、および Reminder App の案内を確認でき、グループ版プロフィールでは個別リマインダーから日別の 30 日間実行履歴（1 ページ 20 件）と各ターンで作成されたタスク一覧を閲覧できます。作成者およびサーバーオーナー／管理者は会話内のリマインダー通知から直接詳細画面へ移動でき、全 8 言語に対応しています。
