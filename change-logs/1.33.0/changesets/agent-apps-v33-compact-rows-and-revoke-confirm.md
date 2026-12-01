---
type: changed
area: apps
platforms: [android, ios]
pull_request: 6220
rollout: full
---

## zh-CN

- 智能体资料页的「应用」页改为紧凑的账户表格（「{agent} 可以使用的应用」/「每个应用使用哪个账户」）：每个应用显示图标、可点击的名称和账户说明（团队账户、某人的账户、你的账户或以自身身份登录），只有账户需要登录或已停用时才显示提醒标记。
- 从智能体收回 MCP 应用前会先弹出确认（「从 {agent} 收回 {app}？」），收回失败时错误留在原处可重试；普通应用的收回确认标题和按钮文案也在 8 种语言中统一。

## en
- Updated the Agent profile Apps tab to the compact account table layout (`Apps {agent} can use` / `Which account each app uses`), showing each App's logo, clickable homepage name, account summary (`Team account`, `{Owner}'s account`, `Your account`, or `Signs in as itself`), and attention badges only when an account needs sign-in or is disabled.
- Added a confirmation dialog before revoking an MCP App from an Agent (`Revoke {app} from {agent}?`), keeping revoke errors inline for retry, and aligned the ordinary App revoke confirmation title and action label across all 8 locales.
