---
type: fixed
area: performance
platforms: [android, ios, desktop]
rollout: full
---

## zh-CN
- 优化在消息页和回复串中弹出或收起键盘时的流畅度，减少后台覆盖页面和消息列表在键盘动画过程中的无效重绘与卡顿。

## en
- Improved keyboard open/close animation smoothness in channels and reply threads by eliminating redundant per-frame recompositions and layout work on covered stack pages and message timelines.

## ja
- チャンネルや返信スレッドでキーボードを開閉する際のアニメーションの滑らかさを改善し、背面ページやメッセージ一覧の不要な再構成・再レイアウトによるカクつきを軽減しました。
