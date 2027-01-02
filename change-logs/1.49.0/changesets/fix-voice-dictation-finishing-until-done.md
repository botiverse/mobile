---
type: fixed
area: chat
platforms: [android, ios, desktop]
rollout: full
pull_request: 7316
---

## zh-CN

修复语音输入停止录音后，在多句转写尚未全部返回前麦克风按钮就提前切回空闲状态的问题，现在会保持整理中提示直到整段转写完成。

## en

Fixed the voice dictation button returning to idle early before trailing sentences finish arriving after stopping; the finishing indicator now stays active until transcription completes.

## ja

音声入力の録音を停止したあと、後続の文の文字起こしが完了する前にマイクボタンが早く待機状態へ戻ってしまう問題を修正し、文字起こしが完了するまで仕上げ中表示を維持するようにしました。
