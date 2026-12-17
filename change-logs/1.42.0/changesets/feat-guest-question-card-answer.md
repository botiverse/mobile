---
type: added
area: thread
platforms: [android, ios]
rollout: flag
---

## zh-CN

在开启服务端开关 `question_card_guest_answer_v0` 的频道（含跨服共享频道及其回复主题）中，当 `question:ask` 提问卡片指名某位访客或跨服成员回答时，移动端现已为该被指名用户启用交互式作答按钮；非本人、面向频道任意成员（`anyone`）的提问卡片、其他类型的操作卡片以及已归档频道中的卡片仍保持只读拦截，实际权限仍以服务端校验为准。

## en

In channels with the server flag `question_card_guest_answer_v0` enabled (including joint channels and their reply threads), `question:ask` action cards that name a specific guest or peer-server participant now enable interactive answer buttons for that addressee on mobile. Cards addressed to someone else or to anyone, non-question action cards, and cards in archived channels remain view-only; the server remains authoritative on every submission.

## ja

サーバーフラグ `question_card_guest_answer_v0` が有効なチャンネル（共同チャンネルおよび返信スレッドを含む）において、特定のゲストまたは他サーバー参加者を宛先に指定した `question:ask` アクションカードの回答ボタンをモバイルでも操作できるようになりました。他の人宛て・全員（`anyone`）宛ての質問カード、質問以外のアクションカード、およびアーカイブ済みチャンネルのカードは引き続き閲覧専用となり、最終的な権限判定はサーバー側で行われます。
