---
platforms:
  - android
  - ios
category: fixed
---

- zh-CN: 修复进入频道首帧时对话流内联回复串偶发未立即展开、需等待半秒后弹出的问题：在首页/Activity 或其他对话收到新回复（包括首条回复及未缓存父频道）时实时单调折叠进内联回复缓存，并在统一消息存储启用时于首帧直接从本地子线程记录补齐缺失或落后的内联回复预览，同时让响应式投影同步更新回复数与内联预览。
- en: Fixed inline thread replies in channel timelines occasionally rendering collapsed on Frame 1 and popping open half a second later: live replies arriving off-page (including first replies and uncached parent channels) now fold monotonically into the durable reply-window cache, unified local channel opens synthesize missing or stale inline previews directly from local child thread scopes, and reactive projections adopt reply-count and inline-reply advances.
- ja: チャンネルを開いた初フレームでインラインスレッドが展開されず約 0.5 秒後に遅れて表示される不具合を修正しました。別画面で受信した返信（初回返信や未キャッシュの親チャンネルを含む）を永続返信ウィンドウキャッシュへ単調マージし、統合メッセージストア有効時はローカルの子スレッドから不足分を初フレームで補完するほか、リアクティブ投影でも返信数とインラインプレビューの更新を反映します。
