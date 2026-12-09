---
type: internal
area: telemetry
platforms: [android]
rollout: full
pull_request: 6659
---

## zh-CN
- 在 `mobile.frames.nav_transition` 页面切换帧率埋点中补充 `shell_recompositions` 与 `shell_tab_recompositions` 字段：记录过渡期间（从导航到滑入完成）应用外壳主体与外壳标签页的重组次数，用于在线上直接验证从首页打开会话时被覆盖的首页不再在滑动中重建。

## en
- Added `shell_recompositions` and `shell_tab_recompositions` attributes to `mobile.frames.nav_transition` spans: how many times the app shell's root body and its tab pages recomposed inside the transition window (navigate to settled slide), so production can verify directly that Home no longer rebuilds under a conversation sliding in.

## ja
- `mobile.frames.nav_transition` の画面遷移フレーム計測に `shell_recompositions` と `shell_tab_recompositions` 属性を追加しました。遷移中（ナビゲーションからスライド完了まで）にアプリシェル本体とシェルのタブページが再コンポーズされた回数を記録し、ホームから会話を開く際に覆われたホームがスライド中に再構築されないことを本番データで直接確認できるようにしました。
