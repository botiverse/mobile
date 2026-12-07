---
type: improved
area: messaging
platforms: [android, ios, desktop]
rollout: full
---

## zh-CN
- 对齐普通操作卡片的撤回与关闭状态展示（#triage:#790）：当点击已被 Agent 撤回或他人关闭的卡片收到 409 `CARD_WITHDRAWN` / `CARD_CLOSED` 时，直接按服务端返回的卡片状态重绘为已撤回/已关闭且不报错误或误提示成功；补齐非提问类普通卡片的「由某人关闭」与「Agent 撤回了这张卡片」8 语种文案。

## en
- Aligned plain Action Card withdrawn and closed redraw handling (#triage:#790): pressing, submitting, closing, or marking executed on a card that was withdrawn or closed now consumes the `metadata` attached to `409 CARD_WITHDRAWN` / `CARD_CLOSED` and redraws the ended card cleanly without an error banner or false success; added 8-locale "Closed by" and "Its agent withdrew this card" ended-line copy for plain cards.

## ja
- 通常アクションカードの取り下げ・クローズ表示を Web 版に揃えました（#triage:#790）。取り下げ済み・クローズ済みカードの操作で 409 `CARD_WITHDRAWN` / `CARD_CLOSED` が返った際、添付された `metadata` から即座に終了状態を再描画し、エラー表示や誤った成功通知を出さないようにしました。あわせて 8 言語のクローズ者・取り下げ説明文言を追加しました。
