---
type: fixed
area: ui
platforms: [android, ios, desktop]
rollout: full
---

## zh-CN

修复了会话输入框上方浮层（状态胶囊、输入态/Worker/失败提示行与浮动提及卡）遮挡最后一条消息的问题：空闲时保持原本的 16dp 底部留白（零多余空白），有浮层显示时按当前激活浮层的总高度动态补足列表底部可滚动余量，确保滑到底部时最新消息始终清晰位于最高浮层上方；同时在向上翻阅历史消息时保持 0 像素跳动。

## en

Fixed floating overlays above the conversation composer (status chips, typing/Worker/failed-turn lines, and floating mention prompt cards) covering the newest message: idle conversations keep the standard 16dp bottom spacing with zero extra blank gap, while active overlays dynamically expand the list's scrollable bottom clearance so the newest message always rests cleanly above the highest overlay without causing any scroll jump when reading history.

## ja

会話入力欄の上部に重なるフローティング要素（ステータスチップ、入力中・Worker・送信失敗行、メンション確認カード）が最新メッセージを隠してしまう問題を修正しました。非表示時は従来の 16dp の余白のみを保ちつつ、浮動要素が表示されている間はその合計高さぶんリスト下部のスクロール余白を動的に確保し、履歴を遡って閲覧中のスクロール位置がずれないようにしました。
