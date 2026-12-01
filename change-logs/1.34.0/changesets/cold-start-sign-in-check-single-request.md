---
type: improved
area: auth
platforms: [android, ios, desktop]
pull_request: 6293
rollout: full
---

## zh-CN
- 启动时确认登录状态只发一次请求，所有用到账号信息的地方共用它的结果；网络慢时首页更快可以点进对话。
- 在后台放了很久、回来时网络还没恢复的情况下，不再每个请求各自重试刷新登录，一次失败由排队的请求共用，网络恢复后再刷新。

## en
- At launch the app checks your sign-in with a single request that everything needing your account shares, so on a slow network Home is ready for taps sooner.
- After a long time in the background with the network still down, requests no longer each retry refreshing your sign-in: one failed attempt answers the queued requests, and the refresh is tried again once the network is back.

## ja
- 起動時のサインイン確認を 1 回のリクエストにまとめ、アカウント情報を使う箇所はその結果を共有するようにしました。回線が遅いときでも、ホームから会話を開けるようになるまでが短くなります。
- 長時間バックグラウンドにあった後、ネットワークがまだ戻っていない状態では、リクエストごとにサインインの更新を再試行しなくなりました。1 回の失敗結果を待機中のリクエストで共有し、ネットワークが戻ってから改めて更新します。
