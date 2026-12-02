---
type: fixed
area: voice
platforms: [android, ios, desktop]
rollout: full
---

## zh-CN
- 修复语音听写协议与弱网整段补传的多项边界问题，使新听写内核与共享协议规范完全对齐：
  - 录音开始后的协议错误不再导致该节点整次会话禁用 Opus，预连接阶段的 Opus 拒绝改为 10 分钟后自动恢复。
  - 整段补传请求补齐 W3C `traceparent` 链路追踪头，并在补传 permit 申请时透传 `supersedesSessionId`（兼容旧服务端 400 自动降级重试）。
  - 整段补传严格校验 `200` 响应字段，同时在遇到 Wi-Fi 认证页等非 JSON 响应时继续保留录音供稍后重试；对 `404`/`415`/`400` 等永久性错误不再展示无效的「重试转写」，并解析 `429` 的 `Retry-After`。
  - 弱网音频缓存对齐 2.5 MiB Opus / 6 MiB PCM16 上限、PCM16 2 字节对齐及容器头拦截，同时保留录音触顶时自动停麦并上传已有片段的体验。
  - 死麦检测同时识别非零音频电平，避免误判静音；`ready` 帧解析保留服务端 `session_id` 与归一化 `trace_id`。

## en
- Fixed the remaining voice dictation protocol and weak-network fallback edge cases so `:dictation-core` matches the shared dictation test vectors with zero remaining known diffs:
  - Post-ready `protocol_error` frames no longer disable Opus for the origin, and pre-ready Opus refusals now expire after 10 minutes so server upgrades recover automatically.
  - Whole-utterance HTTP fallback uploads now include W3C `traceparent` headers and pass `supersedesSessionId` when minting HTTP permits (with automatic retry without it on older servers returning 400).
  - HTTP `200` dictation responses now validate required JSON fields strictly while still keeping audio retryable for non-JSON bodies such as captive-portal HTML; permanent `404`/`415`/`400` errors stop offering futile retries, and `429` responses parse `Retry-After`.
  - Retained audio buffers now enforce the 2.5 MiB Opus / 6 MiB PCM16 wire caps, 2-byte PCM16 alignment, and container-header rejection while preserving graceful stop-and-upload of the captured prefix at recording caps.
  - Dead-mic detection now treats positive finite audio levels as live audio, and `ready` frames retain server `session_id` and normalized `trace_id`.

## ja
- 音声入力プロトコルおよび弱回線時の整段アップロードの境界ケースを修正し、`:dictation-core` を共有テストベクターと完全に一致させました（残存差分 0 件）：
  - `ready` 後の `protocol_error` でオリジンの Opus が無効化されないようにし、`ready` 前の Opus 拒否キャッシュも 10 分で自動失効するようになりました。
  - 整段アップロードに W3C `traceparent` ヘッダーを付与し、HTTP パーミット発行時に `supersedesSessionId` を送信します（未対応サーバーの 400 時は自動で省略して再試行）。
  - `200` 応答の JSON スキーマを厳密に検証しつつ、Wi-Fi キャプティブポータルなどの非 JSON 応答では録音を再試行用に保持します。`404`/`415`/`400` などの恒久エラーでは再試行を提示せず、`429` の `Retry-After` も解釈します。
  - 録音保持バッファを 2.5 MiB Opus / 6 MiB PCM16 上限、PCM16 の 2 バイト境界、コンテナヘッダー拒否に揃えつつ、録音上限到達時に取得済み音声を安全にアップロードする動作を維持しました。
  - 無音検知で正のオーディオレベルを有効な音声として扱い、`ready` フレームの `session_id` と正規化済み `trace_id` を保持します。
