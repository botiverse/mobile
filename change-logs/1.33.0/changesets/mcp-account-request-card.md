---
type: added
area: chat
platforms: [android, ios, desktop]
pull_request: 6229
rollout: flag:mcp_account_request_card
---

## zh-CN

支持会话中定向询问成员的 MCP 账号授权请求卡片（由服务端 `mcp_account_request_card` 开关控制）：被询问的成员可直接查看隐私与收回说明，点击「暂不」（支持 1.5 秒撤销与跳过后「不再询问」）或「用我的账号」（支持他人 Agent 归属/工具数确认弹窗、多账号选择与登录跳转）并回读个人操作记录；频道内其他成员看到「等待 {人名}」「已回答」及改写后的第三人称标题，不暴露对方是否同意；超过 24 小时或服务端返回 410 时统一折叠为已过期状态。

## en

Added native chat rendering for addressed MCP account-request cards (gated by server flag `mcp_account_request_card`): the asked member sees the privacy and revocation note with **Not now** (1.5 s Undo plus **Don’t ask again** once skipped) and **Use my account** (confirm sheet for other owners' agents, multi-account selection, total tool count, and sign-in handoff) plus private readback of their answer; other channel members see the rewritten third-person title, neutral **Waiting on {name}**, and neutral **Answered** / **Answered by {name}** without revealing the choice; requests past their 24-hour deadline or HTTP 410 fold as **Expired**.
