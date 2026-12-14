---
type: improved
area: thread
platforms: [android, ios, desktop]
rollout: full
pull_request: 6846
---

## zh-CN

打开频道、私信和讨论串时，首帧即展示已知的名称、描述与对方头像，无需等待转场动画或网络请求返回；已缓存的本地消息也会立即上屏，讨论串在确认父频道发言权限期间将直接显示输入框。

## en

Opening channels, direct messages, and reply threads now displays known titles, descriptions, and peer avatars on the very first frame without waiting for navigation transitions or network responses. Locally cached messages also render immediately while reply previews and card details hydrate in the background, and reply threads mount the message composer right away while parent channel permissions finish resolving.

## ja

チャンネル、ダイレクトメッセージ、スレッドを開く際、画面遷移アニメーションや通信の完了を待たずに、既知のタイトル、説明、相手のアイコンを最初のフレームから表示するようになりました。ローカルにキャッシュされたメッセージも即座に表示され、スレッドでは親チャンネルの権限確認中でも入力欄がすぐに表示されます。
