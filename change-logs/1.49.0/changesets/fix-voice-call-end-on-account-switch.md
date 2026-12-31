---
type: fixed
area: voice
platforms: [android, ios, desktop]
rollout: full
pull_request: 7301
---

## zh-CN

切换账号或退出登录时，现在会立刻挂断进行中的 Agent 语音通话并关闭通话卡片（含已结束或失败的通话卡片），并使用切换前账号的令牌通知服务端结束通话。

## en

Active Agent voice calls are now hung up and call cards (including ended or failed cards) are dismissed immediately on account switch or sign-out, stopping the server call with the outgoing account's token.

## ja

アカウントの切り替えやサインアウト時に、進行中の Agent 音声通話を即座に切断して通話カード（終了・失敗カードを含む）を閉じ、切り替え前アカウントのトークンでサーバー側の通話を終了するようになりました。
