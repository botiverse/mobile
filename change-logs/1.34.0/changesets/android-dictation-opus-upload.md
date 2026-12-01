---
type: improved
area: voice
platforms: [android]
rollout: flag:voice_dictation_opus_upload_v0
---

## zh-CN
- Android 语音听写改为上传 Opus 压缩音频，上行流量约为原来的十分之一，弱网下开口后更快出字。设备不支持 Opus 编码或语音服务暂不支持时，自动改用原来的方式上传，听写照常可用。

## en
- Voice dictation on Android now uploads Opus-compressed audio, using about a tenth of the upload data, so words appear sooner on weak connections. If the device can't encode Opus or the voice service doesn't accept it yet, dictation uploads audio the previous way and keeps working.

## ja
- Android の音声入力で、音声を Opus に圧縮してアップロードするようになりました。送信データ量はおよそ 10 分の 1 になり、通信が弱い環境でも話し始めてから文字が出るまでが速くなります。端末が Opus に対応していない場合や音声サービスがまだ受け付けない場合は、これまでの方式で送信し、音声入力はそのまま使えます。
