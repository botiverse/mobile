---
type: improved
area: thread
platforms: [android, ios, desktop]
rollout: full
pull_request: 6922
---

## zh-CN

- 同一时间仅允许一个内联或预览中的音视频播放：开始播放新的音频或视频时，会自动暂停其他正在播放的音视频。
- 从消息内联视频点击「在预览中打开」时，会自动暂停内联播放器并无缝继承当前播放进度和播放状态进入全屏预览；关闭预览返回时，内联视频会同步停留在预览离开时的位置并保持暂停。

## en

- Only one inline or preview audio/video player now plays at a time: starting playback on another audio or video automatically pauses whichever one was playing before.
- Opening an inline video in full-screen preview pauses the inline player and continues from its current position and play state; closing the preview returns the inline video to the preview's position, paused.

## ja

- インラインまたはプレビュー内の音声・動画は同時に 1 つだけ再生されるようになりました。別の音声や動画を再生すると、再生中のメディアは自動的に一時停止されます。
- メッセージ内の動画からプレビューを開くと、インライン再生を一時停止して現在の再生位置と再生状態を引き継ぎます。プレビューを閉じると、インライン動画もプレビュー終了時の位置に一時停止状態で戻ります。
