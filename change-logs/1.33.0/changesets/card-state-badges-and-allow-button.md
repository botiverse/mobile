---
type: fixed
area: chat
platforms: [android, ios, desktop]
pull_request: 6226
rollout: full
---

## zh-CN

优化消息卡片、链接预览卡片与操作卡片的窄屏排版：同一行同时包含状态徽章与按钮时自动换行以免按钮挤压状态文字，单行详情中的过长状态徽章优先收缩并保留后置信息及全文提示框；已停用应用的「允许 {App}」操作改为线框按钮，并与托管运行时「用 {model} 重试」按钮共用名称优先截断，空间不足时仅截断应用或模型名称并保留完整辅助描述与提示框。

## en

Improved narrow-width layout for action cards, App link cards, and message cards: rows containing a button now wrap when needed so buttons stay intact beside long state badges, single-line details rows shrink long state badges without crushing trailing details and show the full text in a tooltip, and the declined-app "Allow {App}" action now uses an outline button sharing name-only truncation with hosted-runtime "Retry with {model}" so only the app or model name truncates while keeping surrounding words intact and preserving the full tooltip and accessible name.
