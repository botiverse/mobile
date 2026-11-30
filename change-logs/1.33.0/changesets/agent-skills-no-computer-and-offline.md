---
type: improved
area: agents
platforms: [android, ios, desktop]
pull_request: 6234
rollout: full
---

## zh-CN

优化 Agent 详情页「技能」区块的状态说明：外部 Agent 或尚未分配 Raft Computer 的 Agent 不再发起无效请求或显示通用的「加载技能失败」，而是分别给出清晰的说明提示；当所属 Computer 离线导致读取失败时，明确提示该 Computer 已离线并保留重试按钮；将 Agent 迁移到其他 Computer 后会自动重新拉取技能列表。

## en

Improved the Skills section on Agent profiles: external agents and Raft agents without an assigned Computer now skip the skills request and show a clear explanation instead of a generic load failure, offline Computers explain that the Computer is offline while keeping Retry, and moving an agent to another Computer automatically reloads its skills.
