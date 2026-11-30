---
type: fixed
area: members
platforms: [android, ios, desktop]
pull_request: 6222
rollout: full
---

## zh-CN

- Agent 状态行中的“登录”入口改为与状态文字同行的描边按钮；频道成员列表中移至状态说明后并由长状态优先截断。
- 侧边栏 Agent 需要账号验证时显示更简短的“验证账号”文案，同时保留完整说明语义。
- Agent 余额不足提示改为警告横幅样式，仅保留“查看模型配置”单个描边按钮，不再显示诊断复制按钮。

## en

- Agent runtime sign-in actions now render as chip-height outline buttons right after the status text, including inline on channel member rows where long status text truncates first.
- Sidebar agent rows with verification-required status now display the shorter "Verify account" step label while keeping the full sentence for accessibility.
- The agent out-of-credit notice now renders as a non-live warning banner with a single "View model settings" outline button and no diagnostic copy button.
