---
type: improved
area: performance
platforms: [android, ios, desktop]
rollout: full
pull_request: 7023
---

## zh-CN

优化频道任务列表和消息下方任务列表的回复数加载：打开大型频道任务列表时，改为仅为当前可见任务按需拉取回复数，并在刷新与同步过程中保留已获取的计数，显著加快大频道任务列表打开速度，同时兼容旧版服务端。

## en

Improved reply-count loading for channel task lists and in-message task lists: opening large channel task lists now fetches reply counts on demand for visible tasks only while preserving known counts across refreshes, speeding up large-channel loads and remaining compatible with older servers.

## ja

チャンネルのタスク一覧とメッセージ下のタスク一覧における返信数の読み込みを最適化しました。タスクが多いチャンネルを開く際、表示中のタスクのみオンデマンドで返信数を取得し、再読み込み時も取得済みの件数を維持することで表示を高速化しつつ、旧バージョンのサーバーにも互換対応します。
