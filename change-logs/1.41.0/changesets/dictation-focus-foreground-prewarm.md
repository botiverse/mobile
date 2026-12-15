---
platforms: [android, ios]
category: improved
featureFlag: voice_dictation_v1
rollout: full
---

## zh-CN

优化移动端首次语音听写连接速度：对于此前使用过语音听写的设备，在消息或反馈输入框获得焦点，以及应用从后台切回前台且当前存在可编辑输入框时，按需预热一次仅连接 Raft 的空闲听写 WebSocket（不提前开启 Soniox 会话、无循环续租、空闲 50 秒或退回后台时自动关闭）；从未使用过听写的设备仍保持零预热请求与零连接。

## en

Improved first-utterance voice dictation connection latency on mobile: for devices that have previously used dictation, focusing an editable composer or returning the app to the foreground while an editable composer is active now prewarms a Raft-only reusable WebSocket once (without starting a Soniox stream before mic press, with no renewal loop, and with automatic close after 50 s idle or on background). Devices that have never used dictation continue making zero prewarm requests and opening zero sockets.

## ja

モバイル版における初回音声入力の接続速度を改善しました。これまでに音声入力を使用したことがある端末では、編集可能な入力欄にフォーカスしたとき、およびアプリがバックグラウンドからフォアグラウンドへ復帰したときに編集可能な入力欄がアクティブである場合、Raft サーバーのみに接続する待機用 WebSocket を 1 回だけ事前ウォームアップします（マイク押下前に Soniox ストリームは開始せず、自動更新ループも行わず、50 秒間の未使用またはバックグラウンド移行時に自動クローズします）。音声入力を一度も使用していない端末では、これまで通り事前リクエスト・接続は一切発生しません。
