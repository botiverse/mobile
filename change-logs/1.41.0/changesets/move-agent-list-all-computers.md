---
type: changed
area: agents
platforms: [android, ios, desktop]
pull_request: 6935
rollout: full
---

## zh-CN

移动 Agent 时的目标 Computer 列表现在默认显示全部 Computer，不再自动按当前运行时筛选隐藏未安装该运行时的设备；缺少运行时的 Computer 会直接标明不可选原因，你仍可随时按运行时筛选。

## en

The Move Agent target list now shows every Computer by default instead of hiding Computers without the agent's runtime. Computers missing the required runtime appear as unselectable with the reason shown, and the runtime filter remains available whenever you want to narrow the list.

## ja

エージェント移動時の移行先コンピューター一覧で、既定のランタイム絞り込みを外し、すべてのコンピューターを表示するようにしました。必要なランタイムがないコンピューターは理由付きで選択不可として表示され、必要に応じてランタイムで絞り込めます。
