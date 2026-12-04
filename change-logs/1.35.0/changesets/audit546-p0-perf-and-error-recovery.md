---
type: fixed
area: performance
platforms: [android, ios, desktop]
rollout: full
---

## zh-CN
- 优化侧边服务器抽屉的滑动流畅度，避免拖动过程中触发不必要的整页重排，并在抽屉收起时隐藏离屏无障碍焦点，避免读屏软件误聚焦到屏幕外控件。
- 降低大服务器下的主线程开销与冗余请求：任务列表在服务端查询模式下不再重复执行客户端全量排序与频道扫描，且分页加载时不再反复触发任务计数刷新；消息页过滤非生命周期实时事件时不再在主线程重复反序列化。
- 修复搜索等二级页面状态写入线程隔离告警；为服务器邀请页的加载或加入失败补充「重试」按钮，并修复应用更新页报错后下方更新日志区域仍一直显示加载遮罩的问题。

## en
- Improved server drawer swipe smoothness by avoiding unnecessary full-screen recomposition while dragging, and hid off-screen drawer controls from screen readers when the drawer is closed.
- Reduced main-thread overhead and duplicate network requests on large servers: the Tasks screen no longer runs redundant client-side sorting or channel scans in server-query mode and avoids repeated task-count refetches during pagination, while conversation screens now filter unrelated realtime events before dispatching work onto the main thread.
- Fixed main-thread store-write threading violations when opening secondary screens such as Search, added a Retry action for recoverable failures on the server invite join screen, and stopped the app update screen from showing an infinite loading cover below error banners.

## ja
- サーバー選択ドロワーのドラッグ時の滑らかさを改善し、スライド中の不要な画面全体の再描画を削減するとともに、ドロワーを閉じている際に画面外のコントロールがスクリーンリーダーにフォーカスされないようにしました。
- 大規模サーバーでのメインスレッド負荷と重複リクエストを軽減しました。タスク画面のサーバークエリモードで不要なクライアント側ソートやチャンネル走査を省略し、ページ読み込み時のタスク件数の連続再取得を防止したほか、会話画面で無関係なリアルタイムイベントをメインスレッドに送る前に除外するようにしました。
- 検索などのセカンダリ画面を開いた際のスレッド隔離違反を修正し、サーバー招待参加画面の読み込み・参加失敗時に「再試行」ボタンを追加、さらにアプリ更新画面でエラー表示後に更新履歴エリアのローディング表示が残り続ける不具合を修正しました。
