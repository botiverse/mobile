---
type: fixed
area: agents
platforms: [android, ios, desktop]
rollout: full
---

## zh-CN
- 修复 Agent 额度或限流暂停状态在等待时间到达后由客户端提前恢复为在线的问题，现在严格以服务端状态为准直到真正恢复。
- 为 Agent 活动日志中的暂停与恢复记录补齐 8 种语言本地化展示（含暂停原因与当时预计恢复时间）。

## en
- Fixed an agent's usage-limit or rate-limit paused status clearing prematurely on the client once the wait timestamp passed; the status now reflects the server's hold state until released.
- Localized delivery-hold Paused and Resumed entries in the agent activity log across all 8 languages, including the hold reason and reset time as of the entry.

## ja
- エージェントの利用上限やレート制限による一時停止状態が、待機時刻の経過後にクライアント側で先に解除されてしまう問題を修正しました。サーバー側で解除されるまで停止状態が維持されます。
- エージェントのアクティビティログに表示される一時停止・再開の記録を 8 言語でローカライズしました（理由および記録時点の解除予定時刻を含む）。
