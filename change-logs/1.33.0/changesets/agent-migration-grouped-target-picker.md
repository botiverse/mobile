---
type: changed
area: agents
platforms: [android, ios, desktop]
pull_request: 6223
rollout: full
---

## zh-CN

- 迁移 Agent 选择目标计算机时改为按分组展示（你的 Computer、其他人的 Computer、云端、不能迁到这里），并常驻搜索框、排序菜单（推荐、额度多、Agent 少、名称，记住选择）和运行时筛选菜单。
- 目标行展示其他人的计算机归属人名称、运行时图标（未登录时带斜线标注）以及服务端返回的可迁性原因或告警说明，兼容旧版服务端无该接口时的本地降级判定。

## en

- Grouped the Move Agent target computer picker into sections (Your computers, Other people's computers, Cloud, Can't move here) with a persistent toolbar featuring search, a persisted sort menu (Recommended, Most usage, Fewest agents, Name), and a multi-select runtime filter.
- Target rows now show owner names on others' computers, runtime marks (with signed-out runtimes struck through), and server-computed eligibility reasons or warnings with graceful fallback for older servers.
