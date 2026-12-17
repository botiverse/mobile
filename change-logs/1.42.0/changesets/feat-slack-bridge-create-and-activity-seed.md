---
type: added
area: chat
platforms: [android, ios, desktop]
pull_request: 6981
rollout: full
---

## zh-CN

新建频道时现在可直接绑定已连接的 Slack 频道，创建频道与连接 Slack 失败时支持仅重试连接而不重复建频道；从「动态」点开 Slack 桥接回复串时，来自 Slack 的回复会立即显示，不再等待接口返回后才出现。

## en

You can now connect a Slack channel directly while creating a new Raft channel (with retry-only recovery if Slack pairing fails after creation), and Slack-bridged replies now appear immediately when opening a thread from Activity.

## ja

新しいチャンネルを作成する際に、接続済みの Slack チャンネルをそのまま紐づけられるようになりました（接続のみ失敗した場合はチャンネルを再作成せず再試行できます）。また、アクティビティから Slack 連携スレッドを開いたときに、Slack からの返信がすぐに表示されるようになりました。
