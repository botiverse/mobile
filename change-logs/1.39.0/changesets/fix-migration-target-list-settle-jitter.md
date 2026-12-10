---
type: fixed
area: agents
platforms: [android, ios]
rollout: full
---

## zh-CN
- 修复从「迁移 Agent」卡片打开迁移弹窗后，电脑列表在加载用量和可迁移检查时反复抖动的问题：每返回一个结果，列表都会重新滚动定位到已选电脑。现在打开时只定位一次，全部结果返回后再校正一次，期间保持当前位置。

## en
- Fixed the computer list in the Move Agent dialog (opened from a "Move agent" card) shaking while usage and eligibility checks loaded: it scrolled back to the selected computer after every reply. It now centers the selection once when it opens and once more when everything has loaded, and holds its position in between.

## ja
- 「エージェントを移動」カードから開いた移動ダイアログで、使用量や移動可否のチェックを読み込む間、コンピューター一覧が繰り返し揺れる問題を修正しました。結果が返るたびに選択中のコンピューターへスクロールし直していました。今後は開いたときに一度、すべて読み込んだ後にもう一度だけ中央に合わせ、その間は位置を保ちます。
