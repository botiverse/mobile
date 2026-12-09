---
type: improved
area: thread
platforms: [android, ios, desktop]
rollout: full
pull_request: 6659
---

## zh-CN
- 优化从首页列表打开会话时的切页流畅度：会话滑入期间首页不再整体重绘（选中状态和首页的离开处理改到滑入完成后进行），频道和私信在首屏就带上首页列表中已知的发言权限，输入栏不再在滑动中途二次挂载。

## en
- Improved transition smoothness when opening a conversation from the Home list: Home no longer redraws itself while the conversation slides in (the selected row and Home's own hide work now wait until the slide settles), and channels and DMs open with the posting permission Home already knows, so the composer no longer mounts a second time mid slide.

## ja
- ホームの一覧から会話を開く際の切り替えの滑らかさを改善しました。会話がスライドインする間にホーム全体が再描画されなくなり（選択状態とホーム側の非表示処理はスライド完了後に行います）、チャンネルと DM はホームが把握している投稿権限を最初の表示から反映するため、スライド途中で入力欄が再度マウントされなくなりました。
