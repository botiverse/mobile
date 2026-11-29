---
type: fixed
area: composer
platforms: [ios, android, desktop]
rollout: full
---

## zh-CN
修复了语音听写进行中点击发送按钮仍需转圈等待的问题：无论麦克风仍处于听写状态还是停麦后正在后台精修，点击发送都会遵循所见即所发立即送出输入框当前可见内容（0ms 等待、无转圈），同时立即停麦、以 `submit` 关闭听写连接、清除待定下划线并丢弃后续延迟到达的文本或精修帧；点击停止麦克风或松手结束听写仍完整保留 300ms 尾音采集与后台精修体验。

## en
Fixed tapping Send during active voice dictation showing a spinner and waiting up to 1 second before dispatching: tapping Send while dictation is listening or refining in the background now dispatches the visible composer content immediately (WYSIWYG, 0ms wait, zero spinner), stopping the microphone right away, closing the dictation WebSocket cleanly with `submit`, clearing any provisional underline, and dropping late transcript or refinement frames. Tapping Stop or releasing push-to-talk continues to preserve the 300ms post-roll and background refinement flow.

## ja
音声ディクテーション中に送信ボタンをタップした際にスピナーが表示されて最大 1 秒待機する問題を修正しました。マイク録音中・停止後のバックグラウンド精修中のいずれであっても、送信タップ時は入力欄に表示されている内容を即座に送信（WYSIWYG・待機時間 0ms・スピナーなし）し、マイクを即時停止して `submit` 理由で WebSocket を正常終了し、未確定の点線下線を消去して遅延到着フレームを破棄します。通常の停止ボタン操作や長押し解除時の 300ms ポストロールとバックグラウンド精修は引き続き維持されます。
