---
type: improved
area: agents
platforms: [android, ios, desktop]
pull_request: 7033
rollout: flag
flag: reminder_runs_v0
---

## zh-CN

优化智能体定时提醒运行记录文案与排版：延迟执行跨日时显示原定日期与时间（如「原定 12月17日 23:02」）；时长统一按整单位展示（分钟、小时+分钟、天+小时，不再出现小数小时）；到点未响的提醒仅展示调度规则而不显示已过去的「下次」时间；每小时与每天间隔直接显示为「每小时」「每天」；中日文日期统一为「12月16日」格式；运行记录中的任务徽章保留完整编号仅截断右侧标题，并补齐全部 8 种语言文案。

## en

Polished Agent Profile reminder run copy and layout behind `reminder_runs_v0`: late runs due on another day now name that date alongside the time (e.g. "due Dec 17, 23:02"); durations display in whole units (minutes, hours and minutes, or days and hours) rather than decimal hours; missed reminders show their schedule alone without a past "next" time; exact hourly and daily intervals read "Hourly" and "Every day"; Chinese and Japanese dates use the unified month/day style ("12月16日"); and run task chips keep their full ref intact while truncating only the title beside them across all 8 languages.

## ja

`reminder_runs_v0` 下のエージェントのリマインダー実行履歴の表示と文言を改善しました。遅延実行が別日に予定されていた場合は予定日と時刻を併記し、遅延や間隔の長さは小数時間ではなく整数単位（分、時間と分、日と時間）で表示します。未実行のリマインダーでは過去の「次回」時刻を省いてスケジュールのみを表示し、1 時間・1 日間隔は「毎時」「毎日」と表記します。また、日付表記を「12月16日」形式に統一し、タスクチップは番号を省略せずタイトルのみを切り詰めるよう全 8 言語で整えました。
