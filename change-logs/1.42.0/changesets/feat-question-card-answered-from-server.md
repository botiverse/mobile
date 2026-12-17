---
type: added
area: thread
platforms: [android, ios]
rollout: flag
---

## zh-CN

当来自其他服务器的成员在跨服共享频道中回答指名给自己的 `question:ask` 提问卡片时，移动端现已支持渲染新的跨服回答记录行消息键（`answeredLineFrom`、`answeredMoreFrom`、`wroteLineFrom`、`skippedLineFrom`）：以常规字重显示作答者与来源服务器名称（超过 80 个 Unicode 码位时按省略号截断），并仅对所选选项加粗。

## en

When someone from another server answers a named `question:ask` action card in a joint channel, mobile now renders the new cross-server record-line message keys (`answeredLineFrom`, `answeredMoreFrom`, `wroteLineFrom`, and `skippedLineFrom`) with the answerer and remote server name in plain weight (clipping server names beyond 80 code points with an ellipsis) and only the chosen option emphasized.

## ja

共同チャンネルで他サーバーの参加者が自分宛ての `question:ask` アクションカードに回答した際、新しい他サーバー向け記録行メッセージキー（`answeredLineFrom`、`answeredMoreFrom`、`wroteLineFrom`、`skippedLineFrom`）をモバイルで正しく描画するようになりました。回答者名とサーバー名は通常ウェイト（サーバー名が 80 コードポイントを超える場合は省略記号付きで切り詰め）で表示し、選択された回答のみ強調表示します。
