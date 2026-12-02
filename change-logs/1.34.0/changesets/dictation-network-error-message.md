---
type: improved
area: voice
platforms: [android, ios, desktop]
pull_request: 6305
rollout: full
---

## zh-CN
- 语音输入因网络异常失败时（如无法连接、开始听写时网络中断，或录音中途断线且整段补传也因网络失败），提示现会明确显示「网络异常，请稍后重试。」；麦克风权限、每日额度、设备不可用等其他原因仍保留各自原有的提示。

## en
- When voice dictation fails because of a network error (such as failing to connect, losing connectivity when starting dictation, or dropping mid-recording when the fallback upload also fails over the network), the notice now clearly says "Network error. Try again in a moment." Other errors keep their existing messages.

## ja
- 音声入力がネットワークエラーで失敗したとき（接続できない、開始時に通信が途切れる、途中で切断され録音全体の再アップロードも通信エラーで失敗するなど）に、「ネットワークエラーが発生しました。しばらくしてからもう一度お試しください。」と明示するようにしました。マイク権限・利用上限・機器エラーなど他の原因のメッセージは従来どおりです。
