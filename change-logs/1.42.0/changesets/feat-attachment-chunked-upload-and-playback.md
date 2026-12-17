---
type: added
area: chat
platforms: [android, ios]
rollout: flag
---

## zh-CN

对齐服务端大文件分片续传与视频播放副本协议（按服务端能力开关灰度启用）：大文件上传支持并发分片直传、断网/重选同字节续传（移动端基于文件名、字节大小与首段 SHA-256 匹配，不依赖临时副本 mtime）、进程内并发上传防互取消保护、以及退出登录清理；离开会话或普通协程取消时保留服务端分片会话与本地续传键以便续传，保留会话在以下三种条件下释放：1）用户主动移除/丢弃附件或清理草稿时立即取消；2）同频道后续上传遇到配额拒绝（`FILE_UPLOAD_QUOTA_EXCEEDED`）或同文件名字节不匹配时自动取消本设备非进行中的旧会话并重试一次；3）服务端 6 小时会话 TTL 到期自动回收。视频内联及全屏播放按 `variant=playback` 优先请求转码播放副本，服务端未开启或副本未就绪时自动回退原文件。

## en

Added server-capability-gated support for resumable chunked large-file uploads and `variant=playback` video playback renditions: large attachments now upload in concurrent byte-range parts with process-level in-flight session protection, same-bytes resume (`fileName` + `sizeBytes` + head SHA-256, omitting `fileLastModifiedMs` on mobile picker temp copies), and sign-out resume-key purging. Leaving a thread or generic coroutine cancellation preserves the resumable server session and local resume key; preserved sessions are released by: (1) immediate cancellation on explicit attachment removal, draft discard/clear, or batch compensation; (2) stale-session release on a subsequent upload in the same channel hitting `FILE_UPLOAD_QUOTA_EXCEEDED` or a same-file bytes mismatch (cancelling only non-in-flight local-device sessions before retrying once); or (3) the server's 6-hour session TTL expiry. Inline and full-screen video players prefer ready `variant=playback` copies with automatic fallback to originals when the server flag is off or a copy is pending.

## ja

サーバー機能フラグに応じて、大容量ファイルの再開可能なチャンク分割アップロードと `variant=playback` による動画再生コピー取得に対応しました。大容量添付は並列パート送信、プロセス内実行中セッション保護、同一バイト再開（モバイルでは `fileLastModifiedMs` を送らずファイル名・サイズ・先頭 SHA-256 で照合）、サインアウト時の再開キー削除を行います。スレッド離脱や一般的なコルーチンキャンセル時はサーバーセッションとローカル再開キーを保持し、保持されたセッションは（1）添付の明示的な削除・破棄または下書きクリア時の即時キャンセル、（2）同一チャンネルでの後続アップロードが `FILE_UPLOAD_QUOTA_EXCEEDED` またはバイト不一致に遭遇した際の非実行中ローカルセッション自動解放と1回リトライ、（3）サーバー側の6時間セッション TTL 満了のいずれかで解放されます。インラインおよび全画面動画再生では再生コピーが未準備またはフラグ無効時に自動でオリジナルへフォールバックします。
