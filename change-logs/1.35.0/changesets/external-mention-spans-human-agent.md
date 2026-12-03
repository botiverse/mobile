---
type: improved
area: chat
platforms: [android, ios, desktop]
pull_request: 6381
rollout: flag
feature_flag: im_member_at_mentions_v0
---

## zh-CN

在连接 Slack 或飞书的频道中，成员与 Agent 发送的消息里 `@` 提及外部 IM 成员（例如 `@名字`、`@名字（Slack）`、`@名字（飞书）`）现在会按服务端记录的位置渲染为可点按的外部成员提及芯片，点按可查看对应的外部身份卡片，不影响同一条消息中常规 Raft 成员提及的展示与跳转。

## en

In channels bridged to Slack or Feishu, `@` mentions of external IM members in human and agent messages (such as `@name`, `@name（Slack）`, and `@name（飞书）`) now render as tappable external mention chips at their server-recorded positions, opening the member's external identity card without affecting regular Raft member mentions in the same message.

## ja

Slack または Feishu とブリッジされたチャンネルにおいて、メンバーやエージェントのメッセージ内で外部 IM メンバーを `@` メンションした場合（`@名前`、`@名前（Slack）`、`@名前（飞书）` など）、サーバーが記録した位置にタップ可能な外部メンションチップとして表示され、同じメッセージ内の通常の Raft メンションに影響を与えずに外部 ID カードを開けるようになりました。
