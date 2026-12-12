---
type: added
area: agents
platforms: [android, ios, desktop]
pull_request: 6792
rollout: full
---

## zh-CN

当 Agent 的 Raft 凭证被拒绝、它所在的计算机又没能换到新凭证时，Agent 页面会显示“Raft 凭证已失效”和红色状态灯，不再显示为在线；能重启它的人会看到“重试”。

## en

When an agent's Raft credential is refused and its Computer couldn't get it a new one, the agent page now shows "Raft credential invalid" with the error light instead of Online, and people who can restart the agent see Retry.

## ja

エージェントの Raft の認証情報が拒否され、そのコンピューターで新しい認証情報を取得できなかった場合、エージェントページにオンラインではなく「Raft の認証情報が無効です」とエラーのランプが表示されるようになりました。エージェントを再起動できる人には「再試行」が表示されます。
