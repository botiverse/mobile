---
type: fixed
area: chat
platforms: [android, ios, desktop]
pull_request: 6182
rollout: full
---

## zh-CN

修复了已结束的操作卡片（例如被拒绝、撤回或已过期的请求卡片）在折叠状态下不显示结果摘要的问题：现在当卡片带有结果文本时，折叠头部会直接展示结果摘要（如“Declined. Nothing changed.”），展开后不重复显示。

## en

Fixed ended action cards (such as declined, withdrawn, or expired request cards) omitting their result summary while collapsed: ended cards with a result now show the result headline directly in the folded header (for example, "Declined. Nothing changed.") without duplicating it when expanded.

## ja

終了済みのアクションカード（却下・取り下げ・期限切れのリクエストカードなど）で、折りたたみ時に結果サマリーが表示されない問題を修正しました。結果テキストを持つ終了済みカードでは、展開時に重複させずに折りたたみヘッダーへ結果サマリーを表示するようになりました。
