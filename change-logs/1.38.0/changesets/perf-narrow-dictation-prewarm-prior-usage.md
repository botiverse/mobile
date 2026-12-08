---
type: improved
area: thread
platforms: [android, ios, desktop]
rollout: full
---

## zh-CN
- 优化语音输入可复用凭据（`dictation_reusable_permit_v0`）预热触发范围：仅在设备本地曾使用过语音输入时才在打开会话或反馈输入页后自动预热凭据与热连接；未使用过语音输入的设备打开页面时不再请求凭据或建立空闲 WebSocket，并在首次点击麦克风（或桌面悬停/聚焦）时并行预热并记录本地非隐私标记，兼顾零空闲开销与首次连接速度。

## en
- Narrowed passive `dictation_reusable_permit_v0` prewarming on conversation and feedback composer mount to devices that have previously initiated voice dictation via a local-only non-PII marker (`raft:voice-dictation:used:v1`). Never-used devices now mint zero reusable permits and open zero idle warm WebSockets on screen open, while first-time mic taps (and desktop hover/focus interactions) immediately warm in parallel with microphone permission/start so first-time dictation stays fast.

## ja
- 音声入力の再利用可能トークン（`dictation_reusable_permit_v0`）の事前ウォームアップ対象を、端末内で過去に音声入力を利用したことがあるユーザーに限定しました。未利用端末では会話画面やフィードバック入力画面を開いてもトークン発行や待機 WebSocket 接続を行わず、初回のマイクタップ（およびデスクトップのホバー／フォーカス）時にマイク権限確認と並行してウォームアップすることで、無駄な接続を抑えつつ初回接続の速さを維持します。
