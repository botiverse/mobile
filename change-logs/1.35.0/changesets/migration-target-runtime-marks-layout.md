---
type: fixed
area: agents
platforms: [android, ios, desktop]
rollout: full
pull_request: 6380
---

## zh-CN
- 修复「迁移 Agent」计算机列表里同一品牌运行时图标重复显示的问题（按品牌合并去重，并隐藏已弃用运行时图标，仅在待迁移 Agent 自身使用该已弃用运行时时保留显示）；每行最多展示 5 个图标并以 `+N` 收起其余项，且信息放不下时将「Agent 数 · 内存 · 磁盘」整段换行展示，不再截断内存和磁盘信息。

## en
- Fixed duplicate runtime brand marks in the Move Agent computer picker by collapsing runtimes per brand and hiding deprecated runtimes (except when the migrating agent itself uses that runtime); capped row marks at 5 plus `+N` and wrapped the agents, memory, and disk info cleanly onto the next line when narrow instead of truncating it.

## ja
- エージェント移行先のコンピューター一覧で同一ブランドのランタイムアイコンが重複表示される問題を修正し、非推奨ランタイムを非表示にしました（移行対象エージェント自身が使用している場合を除く）。アイコン表示を最大 5 個と `+N` にまとめ、幅が狭いときはエージェント数・メモリ・ディスク情報を省略せず次の行へ折り返します。
