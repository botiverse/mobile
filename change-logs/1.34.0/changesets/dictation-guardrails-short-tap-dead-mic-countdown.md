---
type: improved
area: voice
platforms: [android, ios, desktop]
pull_request: 6306
rollout: full
---

## zh-CN
- 语音输入新增三项防误触与状态提示（与网页端对齐）：
  - 按住或点击开始后不足 0.5 秒就停止且未识别出文字时，会按误触静默忽略，不再触发报错或冗余转写。
  - 若麦克风持续 3.5 秒没有收到任何声音，会自动停止听写并明确提示检查麦克风静音状态或切换输入设备。
  - 当接近单次录音时长或今日听写额度上限的最后 60 秒时，输入框上方会显示实时剩余秒数倒计时。

## en
- Voice dictation adds three safeguards and status indicators matching the web app:
  - Stopping in under 0.5 seconds with no transcribed text is silently ignored as an accidental tap without showing errors or running extra transcription.
  - If the microphone produces no sound for 3.5 seconds at the start of a recording, dictation stops automatically and warns you to check whether the microphone is muted or try another input device.
  - In the final 60 seconds before a recording or daily dictation limit is reached, a live countdown shows the remaining seconds above the composer.

## ja
- 音声入力に Web 版と同じ 3 つの誤操作防止・状態表示を追加しました：
  - 開始から 0.5 秒未満で停止し文字も変換されていない場合は誤タップとして静かに無視し、エラー表示や不要な文字起こしを行いません。
  - 録音開始から 3.5 秒間マイクから音声が検出されない場合は自動で停止し、ミュート設定の確認や別の入力デバイスの使用を案内します。
  - 1 回の録音上限または本日の利用上限まで残り 60 秒を切ると、入力欄の上に残り秒数のカウントダウンを表示します。
