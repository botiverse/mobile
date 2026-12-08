---
type: improved
area: thread
platforms: [android, ios, desktop]
rollout: full
---

## zh-CN
- 优化从会话内打开回复串或跳转另一会话时的滑动流畅度：消除了切页滑动期间消息行与行内控件的逐帧位置重算、避免了旧会话收起键盘动画带动新会话逐帧重排，并减少了离开会话上多余的消息行与静态图片重绘。

## en
- Improved slide transition smoothness when jumping from one conversation to another or opening a reply thread by eliminating redundant per-frame layout tracking on message rows and inline controls during the slide, preventing the outgoing page's keyboard hide animation from resizing the incoming conversation on every frame, and avoiding unnecessary redraws on idle message rows and static images on the covered conversation.

## ja
- 会話内から返信スレッドや別の会話へ切り替える際のスライドの滑らかさを改善しました。スライド中にメッセージ行や行内コントロールで発生していた毎フレームの位置再計算と、遷移元のキーボード収納アニメーションによる新画面の毎フレーム再レイアウトを抑止し、背面会話の不要な再描画も削減しました。
