---
type: added
area: chat
platforms: [android, ios]
rollout: flag
---

## zh-CN

对齐服务端大文件分片续传与视频播放副本协议（按服务端能力开关灰度启用）：大文件上传支持并发分片直传、断网/重选同字节续传、旧会话自动清理与退出登录清理；视频内联及全屏播放按 `variant=playback` 优先请求转码播放副本，服务端未开启或副本未就绪时自动回退原文件。

## en

Added server-capability-gated support for resumable chunked large-file uploads and `variant=playback` video playback renditions: large attachments now upload in concurrent byte-range parts with same-bytes resume, stale session cleanup, and sign-out resume-key purging, while inline and full-screen video players prefer ready playback copies with automatic fallback to originals when the server flag is off or a copy is pending.

## ja

サーバー機能フラグに応じて、大容量ファイルの再開可能なチャンク分割アップロードと `variant=playback` による動画再生コピー取得に対応しました。大容量添付は並列パート送信・同一バイト再開・古いセッションの自動キャンセル・サインアウト時の再開キー削除を行い、インラインおよび全画面動画再生では再生コピーが未準備またはフラグ無効時に自動でオリジナルへフォールバックします。
