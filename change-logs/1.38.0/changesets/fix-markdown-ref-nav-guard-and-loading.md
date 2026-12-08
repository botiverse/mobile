---
type: fixed
area: messaging
platforms: [android, ios, desktop]
rollout: full
---

## zh-CN
- 修复弱网下点击消息内联任务/频道引用（如 `#wg-live:#71`）时缺少可见加载态且在切后台/打开相册选择器后仍被静默跳页的问题：加载中的任务引用芯片现在会同步置灰（底色、状态块与文字）并在芯片内贴合展示加载动画，覆盖所有需要联网解析的引用与任务打开路径；当页面切后台、打开附件/图片选择器、操作输入框或打开其他浮层时，立即取消在途跳转并校验前台可见状态，确保加载未完成且未真实跳转前绝不改动底层会话与路由。

## en
- Fixed inline task and conversation reference chips (such as `#wg-live:#71`) missing clear busy feedback on slow networks and silently pushing the target conversation after pausing to a photo picker or interacting with the composer: busy task chips now dim their box, status pixel, and label with a glued inline spinner across every network-resolving reference and task open path, and leaving the foreground, starting an attachment/photo picker, interacting with the composer, opening another overlay, or disposing the route immediately cancels in-flight opens and guards navigation so underlying route and conversation state never changes until the user actually navigates on screen.

## ja
- 低速回線下でメッセージ内のタスク・チャンネル参照チップ（`#wg-live:#71` など）をタップした際に読み込み表示が分かりにくく、写真ピッカー起動やバックグラウンド遷移後に遅れて別会話へ自動遷移してしまう不具合を修正しました。読み込み中のタスクチップは背景・ステータスドット・文字をディム表示しつつ内包スピナーを表示し、ネットワーク解決が必要な全参照パスを網羅しました。あわせてバックグラウンド遷移、添付・写真ピッカー起動、入力欄操作、別シート表示、画面破棄時に進行中の参照オープンを即座にキャンセルし、画面遷移が実際に完了するまで背後のルートや会話状態が変わらないよう保護しました。
