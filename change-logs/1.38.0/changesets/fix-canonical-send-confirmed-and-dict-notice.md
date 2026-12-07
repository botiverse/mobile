---
type: fixed
area: messaging
platforms: [android, ios, desktop]
rollout: full
---

## zh-CN
- 修复开启统一消息存储后，本地发送消息确认写入 SQLite 时的两处校验失败（未允许的未知聚合字段集抛出 `IllegalArgumentException`，以及子线程回复 `replyMembership.parentScope` 填错父频道 ID 导致范围校验失败），并补齐本地确认消息的附件、@提及与成员状态字段。
- 加固语音输入个人词典首次提示横幅：在字典异步加载完成后复查已读状态防止竞态重弹，打开「设置 › 语音输入」时自动标记为已读，并补充展示、关闭与跳转设置的诊断日志。

## en
- Fixed two validation failures when committing confirmed local sends into the unified canonical V2 SQLite store: aligned unknown aggregate fields with the allowed V2 partial-fact set (`SenderDescription`, `Reactions`), corrected reply-thread `replyMembership.parentScope` to match `replyScope`, and populated attachments, mentions, and sender membership status from the HTTP send response.
- Hardened the one-time personal dictation dictionary composer notice by re-checking seen state after the async dictionary load completes, marking the notice seen when opening Settings › Voice dictation directly, and logging notice show/dismiss/open-settings transitions for diagnostics.

## ja
- 統合メッセージストア有効時に、ローカル送信確定の SQLite 書き込みで発生していた 2 件の検証エラー（許可外の未確定フィールド指定による `IllegalArgumentException`、および返信スレッドの `replyMembership.parentScope` 不一致）を修正し、送信レスポンスの添付ファイル・メンション・メンバー状態を正しく反映するようにしました。
- 音声入力の個人辞書初回案内バナーについて、非同期読み込み完了後の既読再確認と「設定 › 音声入力」画面を開いた際の自動既読化を追加し、表示・閉じる・設定を開く操作の診断ログを補完しました。
