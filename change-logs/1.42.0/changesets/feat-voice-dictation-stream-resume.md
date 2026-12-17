---
type: improved
area: composer
platforms: [android, ios]
rollout: flag
---

## zh-CN

- 在服务端功能开关 `dictation_stream_resume_v0` 下对齐原生移动端语音听写断线续传协议（`clientPolicy.streamResume` 远程急停开关、单次 `v: 2` 令牌透传 `resumeToken`、按 `from_ms` 水位线重放未确认音频与至少 5 秒 `ready` 等待、断线重连非阻塞提示条覆盖全部 8 种语言、重连中停止即时转 HTTP 全量兜底并携带 `X-Holt-Supersedes-Session` / `X-Holt-Resume-Token` / `X-Holt-Resume-Attempts` 头，以及 `slock.composer.voice_dictation_session` 的 7 项客户端续传遥测字段）。

## en

- Aligned native mobile voice dictation with the WebSocket disconnect-resume protocol behind the server-scoped `dictation_stream_resume_v0` flag: fail-closed `clientPolicy.streamResume` remote kill switch, optional single-use `v: 2` permit `resumeToken` forwarding (never logged or traced), bounded ring replay from `from_ms` with a >= 5 s `ready` wait, non-blocking reconnecting banner across all 8 locales with strict banner priority, immediate HTTP fallback handoff on Stop while reconnecting (`X-Holt-Supersedes-Session`, `X-Holt-Resume-Token`, `X-Holt-Resume-Attempts`), and the 7 client resume telemetry fields on `slock.composer.voice_dictation_session`.

## ja

- サーバー側の機能フラグ `dictation_stream_resume_v0` のもとで、ネイティブモバイル音声入力の WebSocket 切断時レジュームプロトコルに対応しました。フェイルクローズの `clientPolicy.streamResume` リモートキルスイッチ、単発 `v: 2` パミットでの `resumeToken` 転送（ログ・トレース非出力）、`from_ms` からのリングバッファ再送と 5 秒以上の `ready` 待機、全 8 ロケールの非ブロッキング再接続バナー、再接続中の停止時における HTTP フォールバック即時切替（`X-Holt-Supersedes-Session` / `X-Holt-Resume-Token` / `X-Holt-Resume-Attempts` ヘッダー付与）、および `slock.composer.voice_dictation_session` の 7 項目のレジュームテレメトリ項目を追加しました。
