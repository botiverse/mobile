---
type: fixed
area: ui
platforms: [android, ios, desktop]
rollout: full
---

## zh-CN

优化了会话输入框上方状态行与浮动提及卡的层级与列表让位逻辑：空闲时列表保持原本的 16dp 底部留白（零多余空白），有状态行（状态胶囊、输入态/Worker/失败提示行）时动态补足列表底部可滚动余量并在翻阅历史消息时保持 0 像素跳动；频道外提及卡作为纯浮层固定紧贴输入框上方浮出，同时出现时直接盖住状态行（仅显示提及卡，关闭后状态行立即恢复原位）且不推动消息列表，底部回底按钮与提示条仍清晰避让提及卡。

## en

Refined the bottom status row and floating mention prompt card above the conversation composer: idle conversations keep the standard 16dp bottom spacing with zero extra blank gap, while active status rows (status chips, typing/Worker/failed-turn lines) dynamically expand the list's scrollable bottom clearance without any scroll jump when reading history. Floating mention prompt cards pin directly above the composer as a pure overlay covering the status row (showing only the mention card until dismissed, then immediately restoring the status row) and the last message without shifting the list, while jump controls and toasts stay clear above the card.

## ja

会話入力欄の上部に表示されるステータス行とフローティングメンションカードの重なり順およびリスト余白の挙動を調整しました。非表示時は従来の 16dp の余白のみを保ちつつ、ステータス行（ステータスチップ、入力中・Worker・送信失敗行）が表示されている間はその高さぶんリスト下部のスクロール余白を動的に確保し、履歴閲覧時のスクロール位置をずらしません。メンション確認カードは入力欄のすぐ上に固定表示される純粋なオーバーレイとしてステータス行（表示中はカードのみ見え、閉じると即座に復帰）と最新メッセージの上に重なりリストを動かさず、下部ジャンプボタンやトーストはカードの上側に避けて表示されます。
