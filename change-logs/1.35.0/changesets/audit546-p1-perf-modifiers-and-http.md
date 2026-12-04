---
type: improved
area: ui
platforms: [android, ios, desktop]
rollout: full
pull_request: 6427
---

## zh-CN
- 优化消息流滚动与抽屉、浮层交互时的流畅度与响应速度
- 重复进入刚访问过的频道或回复串时不再重复拉取全量频道任务列表，并改为并行刷新多服务器通知设置

## en
- Improved scroll and interaction smoothness across message streams, drawers, and overlays
- Avoided redundant full channel-task reloads when reopening recently visited channels or threads, and refreshed multi-server notification levels concurrently

## ja
- メッセージ一覧やドロワー、オーバーレイ操作時のスクロールと応答の滑らかさを改善
- 直前に開いたチャンネル・スレッドを再訪した際の全件タスク再取得を省き、複数サーバーの通知設定を並列取得するよう改善
