---
type: fixed
area: voice
platforms: [android, ios, desktop]
pull_request: 6356
rollout: full
---

## zh-CN
- 修复弱网与音频编码切换时的语音听写丢录音问题：
  - 连接在握手完成后、就绪前切到备用节点，或 Opus 编码被拒绝（含关闭码 4003）回退到 PCM 重连时，现在会重新签发一次性凭证，不再因复用旧凭证而失败。
  - 录音已就绪后遇到服务端临时错误（如上游不可用或未知错误）时，会平滑转入整段录音补传，不再直接中断丢失已录内容。
  - 整段录音补传在收到响应前遇到网络中断时，会自动改用备用地址重试一次；若备用地址提示旧凭证已使用，录音仍会保留供手动点击「重试转写」。

## en
- Fixed three recording-loss edge cases in voice dictation on weak networks and during codec fallback:
  - Switching to the fallback stream URL after a WebSocket handshake or redialing in PCM after an Opus rejection (including close code 4003) now mints a fresh single-use permit instead of reusing the spent one.
  - Recoverable server errors received after the stream is ready (such as upstream unavailable or unknown transient errors) now hand off to whole-utterance upload instead of dropping the recording.
  - Whole-utterance fallback uploads now retry once on a distinct fallback URL when a network drop happens before response headers arrive; if that retry is rejected because the permit was already spent, the recording stays available for manual retry.

## ja
- 通信が弱い環境や音声コーデック切り替え時に音声入力の録音が失われる問題を修正しました：
  - WebSocket 接続後に待機中フォールバック先へ切り替える場合や、Opus が拒否（クローズコード 4003 を含む）されて PCM で再接続する場合に、使用済みの認証トークンを再利用せず新しいトークンを発行するようになりました。
  - 録音準備完了後にサーバーの一時的なエラー（上流の一時停止や不明なエラーなど）が発生しても、録音を破棄せず整段アップロードへ引き継ぐようになりました。
  - 整段アップロードで応答受信前に通信が切れた場合、別のフォールバック URL へ 1 回だけ自動再試行します。トークン使用済みとして拒否された場合も、録音は手動の「変換を再試行」用に保持されます。
