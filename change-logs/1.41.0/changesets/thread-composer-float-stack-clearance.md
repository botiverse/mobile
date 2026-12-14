---
type: fixed
area: ui
platforms: [android, ios, desktop]
rollout: full
---

## zh-CN

对齐了会话输入框上方的浮动提示叠放顺序：输入态文字行、Worker 状态行与失败提示行现全部计入输入框上方浮层栈，与浮动提及卡同时出现时状态行贴近输入框、提及卡叠在其上方且不重叠；「回到底部」等跳转胶囊与页面 Toast 也会自动避让浮动提及卡。

## en

Aligned the floating stack above the conversation composer with web: typing lines, Worker status lines, and failed-turn lines now all report into the composer float stack so a floating mention card stacks cleanly above them without overlap, and bottom jump pills ("Back to bottom") and toasts now clear the floating mention card.

## ja

会話入力欄の上に重なるフローティング要素の並び順を Web 版と揃えました。入力中表示、Worker ステータス行、送信失敗行もフローティングスタックに反映され、メンション確認カードと同時表示されても重ならず、最下部へ戻るピルやトーストもメンション確認カードを避けて表示されます。
