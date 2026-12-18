---
type: fixed
area: agents
platforms: [android, ios, desktop]
pull_request: 7035
rollout: full
---

## zh-CN

修复启动智能体遇到 504 超时等非 4xx 传输失败、但实时状态已显示智能体上线运行时的过期报错残留问题：若上线状态先于 504 返回，将本次启动协调为成功不再弹出错误；若 504 先返回而上线状态随后到达，智能体主页顶部的启动失败横幅会自动清除且后续离线也不再重现，同时保留停止智能体与复制诊断信息失败的横幅不被上线状态误清，并补齐全部 8 种语言文案。

## en

Fixed stale agent Start failure notices when a Start request hits a 504 timeout or other non-4xx transport failure even though live activity reports the agent running: if live running activity arrives before the 504 settles, Start reconciles as succeeded without showing an error; if the 504 settles first, the Agent Profile Start error notice clears automatically once live activity comes online and does not reappear if the agent later goes offline, while Stop and diagnostic-copy failures remain visible until dismissed across all 8 languages.

## ja

エージェントの起動リクエストが 504 タイムアウトなどの非 4xx 通信エラーになってもリアルタイム状態で稼働中（オンライン／作業中／思考中）となった場合の古いエラー表示を修正しました。稼働状態が先に届いた場合は起動成功として処理しエラーを表示せず、504 が先に返った場合も稼働状態の受信時に起動エラー通知を自動で消去し、後からオフラインになっても再表示しません。停止失敗や診断情報のコピー失敗通知はオンライン状態になっても維持され、全 8 言語に対応しています。
