---
type: improved
area: performance
platforms: [android, ios]
rollout: full
---

## zh-CN

- 减少从搜索页点击结果进入会话时的转场卡顿：离开首页壳层时保持底部标签栏的隐藏状态，不再随键盘收起在转场动画中途重新弹出和触发布局重算，返回搜索页时再平稳恢复；同时避免搜索页主体因键盘显隐边缘触发多余重组。

## en

- Reduced navigation stutter when opening a conversation from Search while the keyboard is dismissing: the departing app shell now keeps an already-hidden bottom tab bar frozen until the shell returns instead of restoring it mid-push, and the Search panel observes keyboard dismissal off-composition so IME dismissal no longer recomposes the search results list during the transition.

## ja

- 検索画面からキーボードが閉じる途中で会話を開く際の画面遷移のカクつきを軽減しました。遷移中のアプリシェルでは非表示のボトムタブバーを復帰するまで固定して途中の再表示と再レイアウトを防ぎ、検索パネル側もキーボード非表示の監視をコンポジション外で行うようにしています。
