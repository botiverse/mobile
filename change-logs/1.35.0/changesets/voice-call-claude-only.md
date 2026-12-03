---
type: changed
area: voice
platforms: [android, ios, desktop]
rollout: full
---

## zh-CN
- 智能体语音通话入口现仅对 Claude 运行时智能体显示，非 Claude 运行时的智能体在私聊顶部栏与资料页不再展示通话按钮；若旧状态触发呼叫，服务端返回的 `unsupported_runtime` 拒绝将清晰提示该智能体无法接听通话。

## en
- Agent voice call buttons in DM headers and agent profiles are now shown only for agents on the Claude runtime; non-Claude runtimes hide the Call action and handle `unsupported_runtime` refusals cleanly if invoked from stale state.

## ja
- エージェント音声通話ボタンは Claude ランタイムのエージェントにのみ表示されるようになりました（DM ヘッダー・エージェントプロフィール）。非対応ランタイムでは通話ボタンを非表示にし、古い状態から発信された場合も `unsupported_runtime` エラーを適切に表示します。
