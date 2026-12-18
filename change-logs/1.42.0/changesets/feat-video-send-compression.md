---
type: added
area: chat
platforms: [android, ios]
rollout: flag
---

## zh-CN

在 `video_send_compression_v0` 开关后新增客户端 H.264 视频发送前压缩能力（支持 Diagnostics 本地开关覆写）：发送视频前按服务端下发的 `videoCompression` 配置（默认 1080p H.264 + AAC MP4）自动评估码率与分辨率，已在目标规格内的短视频、HDR 视频或压缩后体积未减小的视频自动回退发送原文件；编码失败或 30 秒无进展超时均 fail-open 回退原文件不阻断上传；压缩后的大视频无缝衔接分片直传并携带准确的 `videoEncoding` / 文件名 / MIME / 字节大小，编辑区附件芯片展示「等待压缩」与「压缩中 X%」进度；重试时若本地临时压缩文件已丢失自动回退重压并更换幂等键，上传完成、主动移除、退出登录或失去服务器权限时自动清理本地临时压缩文件。

## en

Added client-side H.264 video compression before sending behind `video_send_compression_v0` (with Diagnostics local ForceOn/ForceOff override support). Eligible videos are inspected against the server-advertised `videoCompression` profile (1080p H.264 + AAC MP4) before upload using Media3 Transformer on Android and AVAssetReader/AVAssetWriter on iOS; already-small videos, HDR sources, larger outputs, encoder errors, and 30 s stalls fail open to the original file. Compressed outputs seamlessly feed into direct/chunked uploads with accurate `videoEncoding`, `.mp4` filename, `video/mp4` content type, and size, while composer chips display localized compression queue/progress states across all 8 locales. Missing temp outputs on retry automatically recover with a fresh `clientRequestId`, and temp files are cleaned up on completion, cancellation/removal, sign-out, and server access loss.

## ja

`video_send_compression_v0` フラグ配下で、送信前のクライアント側 H.264 動画圧縮を追加しました（Diagnostics のローカル ForceOn/ForceOff 上書きに対応）。Android は Media3 Transformer、iOS は AVAssetReader/AVAssetWriter を用いてサーバー配信の `videoCompression` プロファイル（1080p H.264 + AAC MP4）に沿って圧縮し、すでに十分小さい動画・HDR ソース・圧縮後にサイズが減らない出力・エンコード失敗・30 秒無進捗タイムアウトはすべて自動でオリジナル送信へフォールバックします。圧縮後のファイルは正確な `videoEncoding`・ファイル名・MIME・サイズでダイレクト／チャンクアップロードへシームレスに連携し、コンポーザーチップに 8 言語対応の圧縮待ち・圧縮進捗を表示します。リトライ時に一時ファイルが欠落している場合は新しい `clientRequestId` で自動復旧し、完了・削除・サインアウト・サーバー権限喪失時に一時ファイルを自動削除します。
