---
type: fixed
area: voice
platforms: [ios]
rollout: full
pull_request: 7294
---

## zh-CN

恢复 iOS 语音听写的原始宽带录音模式（`.record` + `.measurement`），避免开启通话模式语音处理后蓝牙耳机切到窄带及回声消除压低轻辅音导致的识别准确率下降。

## en

Restored iOS voice dictation capture to raw wideband recording (`.record` + `.measurement`) to prevent Bluetooth HFP narrowband switching and full-duplex voice-chat DSP from degrading dictation recognition accuracy.

## ja

iOS の音声入力を元のワイドバンド録音設定（`.record` + `.measurement`）に戻し、通話モードの音声処理や Bluetooth HFP 狭帯域切替による認識精度低下を解消しました。
