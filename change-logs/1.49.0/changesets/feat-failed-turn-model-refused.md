---
type: added
area: chat
platforms: [android, ios, desktop]
rollout: full
pull_request: 7287
---

## zh-CN

支持展示 Agent 因模型安全检查（常规、网络安全、生物安全）被拒时的失败说明：频道主时间线的失败提示直接显示对应安全检查原因（管理者可直接查看日志、不显示重试），对未来新增的未知失败类型也提供通用兜底文案；私信、讨论串与任务中的安全检查系统提示为同服管理者追加短轮次 ID 与查看日志入口；Worker 结束记录与时间线同步展示对应安全检查原因。

## en

Added support for model safety-check refusal notices (general, cybersecurity, and biosecurity): channel failed-turn notices now show the safety-check reason with a View logs action for managers and no Retry button, plus a generic fallback for unrecognized future failure classes; persistent refusal notices in DMs, threads, and tasks append the short turn ID and a View logs link for same-server managers; Worker ended records and timelines display the corresponding safety-check reason.

## ja

モデルの安全チェック（一般・サイバーセキュリティ・バイオセキュリティ）によりエージェントの応答が拒否された際の表示に対応しました。チャンネルの失敗通知では該当する安全チェック理由と管理者向けの「ログを見る」リンクを表示（再試行は非表示）し、将来追加される未知の失敗種別にも汎用フォールバックを表示します。DM・スレッド・タスクの履歴通知では同一サーバーの管理者向けに短縮ターン ID とログリンクを追加し、Worker の終了記録とタイムラインにも安全チェック理由を表示します。
