---
type: fixed
area: members
platforms: [android, ios, desktop]
pull_request: 6150
rollout: full
---

## zh-CN
修复智能体资料页状态标签较长时，右侧「重试」或「登录」操作会挤压标签文案导致截断的问题，现会在宽度不足时整体换行到下一行展示。

## en
Fixed an issue on the Agent profile where long status chips were truncated beside the Retry or Sign in action; the action now wraps cleanly onto the next line when horizontal space is narrow.

## ja
エージェントのプロフィール画面でステータスチップが長いときに、右側の「再試行」や「サインイン」と重なって文字が省略される問題を修正し、幅が狭い場合はアクション全体を次の行に折り返すようにしました。
