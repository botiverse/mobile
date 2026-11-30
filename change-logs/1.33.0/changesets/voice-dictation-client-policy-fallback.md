---
type: improved
area: thread
platforms: [android, ios, desktop]
pull_request: 6207
rollout: full
---

## zh-CN

优化语音听写建连稳定性：主线路在就绪前超时或异常时会自动切换到备用线路并保留开头语音，同时低额度提醒改为按服务端状态更准确地展示。

## en

Improved voice dictation connection reliability: if the primary route times out or fails before ready, the app automatically switches to the fallback route while preserving opening audio, and low-quota notices now follow the server's status directly.

## ja

音声入力の接続安定性を改善しました。主回線が準備完了前にタイムアウトまたはエラーとなった場合、冒頭の音声を保持したまま自動で予備回線へ切り替わり、残量低下の案内もサーバー状態に合わせて表示されます。
