---
type: improved
area: thread
platforms: [android, ios, desktop]
rollout: full
pull_request: 6388
---

## zh-CN
- 优化在任务较多的服务器中打开频道和回复串的流畅度：减少打开页面和转场动画期间与任务状态相关的重复计算，并避免不包含任务引用或 @ 提及的普通消息被连带重绘。

## en
- Made opening channels and reply threads smoother in servers with many tasks by reducing repeated task-status work during page transitions and avoiding unnecessary redraws of messages without task references or mentions.

## ja
- タスク数が多いサーバーでチャンネルや返信スレッドを開く際の動きを滑らかにしました。画面遷移中のタスクステータスの再計算を抑え、タスク参照やメンションを含まないメッセージの不要な再描画を防ぎます。
