---
type: improved
area: thread
platforms: [android, ios, desktop]
rollout: full
---

## zh-CN
- 优化语音输入时的发送体验：当说话已停顿且文字已稳定、或处于连接中／已手动停止状态时，点击发送保持 0ms 所见即所发；当麦克风仍在收音且存在未确认词、800ms 内检测到人声（归一化 RMS >= 0.022）或 600ms 内刚收到有效文字更新时，点击发送会立即停止收音（0ms post-roll）并最多短暂等待 700ms 补齐尾词后再发送。等待期间麦克风切换为中性收尾转圈、发送按钮原地切为紧凑转圈并防重复触发，按 Esc、再次点按麦克风、手动编辑或切换会话会立即取消发送并保留当前文字。

## en
- Improved voice dictation submission with conditional short-wait flush: sending while settled, idle, connecting, or already stopped stays a 0 ms synchronous WYSIWYG send, while sending mid-utterance (active live mic with uncommitted provisional text, normalized raw RMS >= 0.022 within 800 ms, or an effective transcript update within 600 ms) immediately stops capture with 0 ms post-roll and waits up to 700 ms for tail words before dispatching the latest composer text. During the short wait, the mic exits active recording into its neutral finishing ring, the Send button swaps in place to a compact spinner with "Finishing dictation…" semantics and double-tap protection, WS/fallback errors are suppressed cleanly, and Esc, mic re-tap, manual edits, or conversation switches cancel the send while keeping text in the composer.

## ja
- 音声入力中の送信体験を改善しました。発話が落ち着いて確定済みの場合や、接続中・手動停止済みの状態では従来どおり 0ms で即時送信を維持しつつ、マイク収音中に未確定テキストがある・800ms 以内に音声（正規化 RMS >= 0.022）を検出・600ms 以内に有効な文字更新を受け取った場合は、0ms ポストロールで即座に録音を終了して最大 700ms まで末尾の語句を待ってから最新の入力内容で送信します。待機中はマイクがニュートラルな仕上げリングへ切り替わり、送信ボタンはその場でコンパクトなスピナー（「仕上げ中…」）になって二重送信を防止します。Esc、マイク再タップ、手動編集、会話切替時には送信をキャンセルし、入力中のテキストをそのまま保持します。
