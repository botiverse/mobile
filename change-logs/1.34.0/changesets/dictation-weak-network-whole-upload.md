---
type: improved
area: voice
platforms: [android, ios, desktop]
pull_request: 6281
rollout: flag:dictation_http_fallback_v0
---

## zh-CN
- 语音听写在网络不稳时不再丢字：连接失败或录音中途断线时可以继续说完，松开后整段录音会重新上传并转写，替换已出的半句文字。上传失败时会显示「重试转写」，录音只在内存里保留 3 分钟，不写入设备。

## en
- Voice dictation no longer loses words on a weak connection: if it can't connect or the connection drops while you talk, keep talking, and when you let go the whole recording is uploaded again and transcribed, replacing the partial text. If that upload fails, "Retry transcription" appears; the recording is kept only in memory for 3 minutes and never saved on the device.

## ja
- 通信が不安定でも音声入力の内容が失われにくくなりました。接続できないときや話している途中で接続が切れたときも話し続けられ、指を離すと録音全体をもう一度アップロードして文字に変換し、途中までのテキストを置き換えます。アップロードに失敗した場合は「変換を再試行」が表示されます。録音はメモリ内に 3 分間だけ保持され、端末には保存されません。
