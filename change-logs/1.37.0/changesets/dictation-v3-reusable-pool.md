---
type: improved
area: composer
platforms: [android, ios]
rollout: flag
---

## zh-CN
- 在功能开关 `dictation_reusable_permit_v0` 下上线移动端语音听写第二阶段提速：为已开启的服务器在内存中缓存 1 小时可复用 WebSocket 令牌并维持单条 50 秒自动回收的预热长连接，按下听写时直接发送带语种和上下文的 `start` 帧并上报白名单客户端耗时指标；登出、切换账号、鉴权失效、修改个人词库、退出/删除服务器或关闭开关时立即失效并释放，服务端返回 `voice_dictation_reusable_disabled` 时平滑回退到单次令牌。

## en
- Added mobile voice dictation Phase 2 reusable 1-hour WebSocket token and warm-stream pool behind `dictation_reusable_permit_v0`: caches memory-only reusable permits and keeps a single 50-second recycled standby WebSocket ready per active server so tapping dictation sends per-utterance `language` and `context` directly on `start` and reports whitelisted client timing frames (`metrics`), with immediate invalidation on sign-out, account switch, session clear, personal dictionary updates, server leave/delete, or flag-off and smooth fallback to single-use permits when `voice_dictation_reusable_disabled` is returned.

## ja
- フィーチャーフラグ `dictation_reusable_permit_v0` のもとでモバイル音声入力のフェーズ 2（1 時間再利用可能 WebSocket トークンとウォーム接続プール）を実装しました。メモリ内のみで再利用可能トークンと 50 秒で自動回収される待機 WebSocket を保持し、開始時に発話ごとの `language` と `context` を `start` フレームで直接送信してクライアント計測フレーム（`metrics`）を報告します。サインアウト、アカウント切替、セッション失効、個人辞書の変更、サーバー退出・削除、フラグ無効化時には即時破棄され、`voice_dictation_reusable_disabled` 応答時は単発トークンへ滑らかにフォールバックします。
