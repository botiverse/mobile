---
type: changed
area: thread
platforms: [android, ios, desktop]
rollout: full
---

## zh-CN
优化回复串与任务对话下拉面板的「回到顶部」交互，并在 iOS 端补齐系统状态栏轻点回顶：回复串下拉面板移除右下角独立「Jump to this message」文字链接，整块原消息预览改为可点击（带按压反馈且不拦截内部交互元素），并在发送者行最右侧新增 `chevrons-up` 图标按钮；任务对话仅在下拉面板标题行最右侧新增同款 `chevrons-up` 按钮（首行任务头与待建任务页保持不变，任务头卡片整体不整卡可点），点击后收起面板并滚动回对话顶部；iOS 端在打开频道、私信、回复串或任务对话时，轻点状态栏会自动收起已展开的下拉面板并将对话滚回顶部。

## en
Refined jump-to-top actions in reply-thread and task pull-down panels, and added iOS status-bar tap scroll-to-top for open conversations: the reply-thread pull-down removes the standalone bottom-right "Jump to this message" text link, makes the original message preview block clickable (with a subtle pressed state that preserves child interactions), and adds a `chevrons-up` icon button at the far right of the sender line; the task conversation pull-down adds the same `chevrons-up` button ("Back to the top") at the far right of its title row (pull-down only, not on the first-row task head or pending task page, with the card body staying non-clickable) to close the panel and scroll back to the top; on iOS, tapping the status bar while viewing a channel, DM, reply thread, or task closes any open pull-down panel and scrolls the conversation to its top.

## ja
リプライスレッドおよびタスク会話のプルダウンパネルにおける「先頭へ戻る」操作を改善し、iOS のステータスバータップによる先頭スクロールに対応しました。リプライスレッドのプルダウンでは右下の「Jump to this message」テキストリンクを廃止し、元メッセージのプレビュー領域全体をタップ可能にしたうえで（押下フィードバック付き、子要素のタップは維持）、送信者行の右端に `chevrons-up` アイコンボタンを配置しました。タスク会話ではプルダウンパネルのタイトル行右端にのみ同じ `chevrons-up` ボタン（「最上部に戻る」）を追加し（先頭行のタスクヘッドや保留中タスクページには表示せず、カード全体は非クリッカブルを維持）、タップでパネルを閉じて先頭へスクロールします。iOS ではチャンネル・DM・リプライスレッド・タスクを開いているときにステータスバーをタップすると、開いているプルダウンを閉じて会話の先頭へスクロールします。
