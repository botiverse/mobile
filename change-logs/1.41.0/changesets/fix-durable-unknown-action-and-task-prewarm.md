---
type: improved
area: thread
platforms: [android, ios, desktop]
rollout: full
pull_request: 6937
---

## zh-CN

优化从本地缓存打开频道和会话时的首帧稳定度：当消息携带旧版缓存尚未支持的卡片或系统通知格式时，缓存不再跳过该条消息留出空位，而是先按普通文本展示并在联网刷新后补齐卡片样式，减少联网后的整行插入跳动；同时本地首帧现已直接还原已存的 `@` 提及信息，并在渲染前预热本地缓存的频道任务列表，减少任务标签后出现带来的行高跳动。

## en

Improved first-frame stability when opening cached channels and conversations: messages carrying card or system-notice metadata formats not yet stored in the local cache are now kept as ordinary messages instead of being skipped as holes until the network refresh completes, reducing mid-list insertion jumps. Cached first frames also now preserve stored mentions and pre-warm locally cached channel tasks before rendering to avoid post-open task-chip height shifts.

## ja

ローカルキャッシュからチャンネルや会話を開く際の初期表示の安定性を改善しました。ローカルキャッシュで未対応のカードやシステム通知形式を含むメッセージも、欠落させずに通常メッセージとして先に表示してからオンライン更新でカード表示を補完するようになり、読み込み後の行挿入による画面のガタつきを抑えます。また、保存済みのメンション情報を初回フレームに反映し、キャッシュ済みのチャンネルタスク一覧を描画前に読み込むことで、タスクチップ表示時の高さ変化も軽減しました。
