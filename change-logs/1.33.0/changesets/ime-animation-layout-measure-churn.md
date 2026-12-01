---
type: improved
area: thread
platforms: [android, ios]
pull_request: 6210
rollout: full
---

## zh-CN
优化会话页键盘弹起/收起动画期间的布局与重组开销：在输入框未触及高度上限时复用测量约束跳过输入框子树逐帧重测，将底部锚定副作用的键盘/视口监听移入 `snapshotFlow` 消除逐帧重组与协程重建，空选区时不再逐帧写入选区视口状态，并跳过内容未溢出时的冗余列表滚底请求。

## en
Reduce layout and recomposition overhead during thread keyboard open/close animations by reusing stable composer measure constraints when unconstrained, observing keyboard/viewport inset changes inside `snapshotFlow` instead of restarting `LaunchedEffect` per frame, deferring in-place text-selection viewport state writes when idle, and skipping redundant tail scroll requests when all messages already fit above the keyboard.

## ja
スレッド画面のキーボード開閉アニメーション中のレイアウトおよび再コンポーズ負荷を軽減しました。入力欄が高さ上限に達していない場合は計測制約を再利用してサブツリーの毎フレーム再計測を省き、キーボード／ビューポート監視を `snapshotFlow` に移して毎フレームの `LaunchedEffect` 再起動を解消し、テキスト未選択時のビューポート状態更新と収まりきるリストへの冗長なスクロール要求を省略します。
