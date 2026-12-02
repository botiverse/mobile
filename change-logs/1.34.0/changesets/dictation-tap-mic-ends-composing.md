---
type: fixed
area: voice
platforms: [android, ios, desktop]
pull_request: 6346
rollout: flag:dictation_http_fallback_v0
---

## zh-CN
- 语音听写在网络不稳、松开后仍在上传转写时，再点一次麦克风会立即结束这次转写：已显示的文字原样保留，稍后返回的结果不会再改动输入框，并开始新的录音。

## en
- When dictation is still uploading a recording for transcription after a weak connection, tapping the microphone again now ends that transcription right away: the text already shown stays as it is, a result that arrives later no longer changes the composer, and a new recording starts.

## ja
- 通信が不安定で、指を離した後も録音のアップロードと文字変換が続いているときにもう一度マイクをタップすると、その変換がすぐに終了するようになりました。表示済みのテキストはそのまま残り、後から届いた結果で入力欄が書き換わることはなく、新しい録音が始まります。
