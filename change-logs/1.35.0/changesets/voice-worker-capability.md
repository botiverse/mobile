---
type: improved
area: voice
platforms: [android, ios, desktop]
rollout: full
---

## zh-CN
- 对齐智能体语音通话的 `voiceWorker` 能力判断（`botiverse/slock#18055`）：从服务端计算机列表实时解码 `voiceWorker` 字段（缺失默认 `false`），在私聊顶部栏与智能体资料页中，除 Claude 运行时外，运行于已开启语音 Worker 能力（`voiceWorker == true`）在线计算机上的任意运行时智能体均展示并支持发起语音通话；计算机列表实时刷新或同步变更时立即生效。

## en
- Aligned agent voice call eligibility with the live Computer `voiceWorker` capability (`botiverse/slock#18055`): decoded `voiceWorker` (defaulting to `false` when absent) from the server machine list and incremental sync rows so DM headers and agent profiles show the Call action for any runtime on an online Computer with `voiceWorker == true` (in addition to Claude), updating immediately on live machine list refreshes.

## ja
- エージェント音声通話の発信可否判定をコンピューターのライブ `voiceWorker` 機能に対応させました（`botiverse/slock#18055`）。サーバーのコンピューター一覧および差分同期から `voiceWorker`（未設定時は `false`）をデコードし、DM ヘッダーおよびエージェントプロフィールで Claude に加えて `voiceWorker == true` のオンラインコンピューター上の任意ランタイムでも通話ボタンを表示・更新するようにしました。
