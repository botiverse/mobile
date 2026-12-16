---
type: fixed
area: thread
platforms: [android, ios, desktop]
rollout: full
---

## zh-CN

优化会话从本地持久缓存恢复时的落后检测与定位稳定性：综合首页已知最新消息序号、动态预填充续接断层与回复串已知回复数识别本地缓存落后状态（自动排除跨服联合频道的序号对比），避免内容不足一屏的短对话触发无效阅读锚点重排，并补充内容行与预填充来源的打开定位观测维度。

## en

Improved stale-cache detection and anchor stability when reopening conversations from local durable cache: combined Home latest-message metadata, Activity seed append gaps, and known reply counts to detect behind-tail snapshots (skipping cross-server sequence comparison on joint channels), prevented redundant reading-anchor relayouts on short non-scrollable conversations, and added parallel content-row and seed-source open telemetry.

## ja

ローカル永続キャッシュから会話を再開する際の遅延検知とスクロール位置の安定性を改善しました。ホーム画面の最新メッセージ情報・アクティビティ先行表示の隙間・既知の返信数を組み合わせて古いキャッシュを検知し（ジョイントチャンネルでのサーバー間シーケンス比較は除外）、1画面に収まる短い会話での不要なアンカー再配置を防ぐとともに、コンテンツ行単位の移動量と先行表示ソースの計測項目を追加しました。
