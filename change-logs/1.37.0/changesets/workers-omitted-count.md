---
type: improved
area: agents
platforms: [android, ios, desktop]
rollout: flag
---

## zh-CN
- Agent 详情页的 Workers 列表在达到快照上限被裁剪时，会将未显示的 Worker 数量一并计入标题与标签计数，并在列表末尾提示「另有 N 个未显示」，避免误显示为当前没有 Worker。

## en
- When an agent's Workers snapshot is capped, the Agent Detail Workers panel now includes omitted Workers in the tab and section counts and shows a muted "N more not shown" line instead of appearing empty.

## ja
- エージェント詳細の Workers 一覧が上限で省略された場合、タブおよび見出しの件数に省略分を含め、一覧末尾に「ほか N 件は表示されていません」と表示して空と誤認されないようにしました。
