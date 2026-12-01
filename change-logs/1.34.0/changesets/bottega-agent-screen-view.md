---
type: added
area: agents
platforms: [android, ios, desktop]
rollout: flag:agent_runtime_oar_bottega
pull_request: 6288
---

## zh-CN
- 在 `agent_runtime_oar_bottega` 开关启用时，Bottega Agent 的「动态」页新增「屏幕」视图，按窗口卡片展示模型在最新一步看到的屏幕内容、Token 占用条、未携带窗口数与 256 KB 截断提示，并支持每 10 秒轮询、切后台暂停与异构载荷容错。

## en
- Behind the `agent_runtime_oar_bottega` flag, Bottega agents now offer a Screen view in Activity showing the latest step's window cards, prompt token budget meter, omitted-window count, and 256 KB line-cut notices, with 10-second polling while open, background pause, and schema-mismatch resilience.

## ja
- `agent_runtime_oar_bottega` フラグが有効な場合、Bottega エージェントの「アクティビティ」タブに「画面」ビューを追加しました。最新ステップのウィンドウカード、トークン予算メーター、省略ウィンドウ数、256 KB 超過時の省略表示、10 秒ごとのポーリングとバックグラウンド一時停止に対応しています。
