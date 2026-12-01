---
type: improved
area: network
platforms: [android, ios, desktop]
pull_request: 6296
rollout: full
---

## zh-CN
- 网络恢复或断线重连后，正在看的页面所需的内容（例如反馈列表、应用配置）会先加载，不再排在大量后台刷新请求后面等十几秒；重复的后台刷新请求会合并成一次。

## en
- After the network comes back or a dropped connection reconnects, what the page you're looking at needs (such as the feedback list or app configuration) loads first instead of waiting a dozen seconds behind a burst of background refreshes, and repeated background refreshes are merged into one.

## ja
- ネットワークの復旧後や切断からの再接続後は、表示中の画面に必要な内容（フィードバック一覧やアプリ設定など）を先に読み込むようにしました。大量のバックグラウンド更新の後ろで十数秒待つことはなくなり、重複したバックグラウンド更新は 1 回にまとめます。
