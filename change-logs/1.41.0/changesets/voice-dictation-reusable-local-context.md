---
type: improved
area: voice
platforms: [android, ios, desktop]
rollout: flag:dictation_reusable_permit_v0
---

## zh-CN

在语音听写 v3 复用连接（`dictation_reusable_permit_v0`）上同步附带当前会话最近消息的轻量上下文（`start.context.text`，最多 6 条、每条 ≤ 100 字符、总计 ≤ 500 字符，严格校验服务器边界并过滤已删/系统/发送失败/通话记录与代码块、裸链接），零额外网络请求即可改善中英混说语音转写准确率。

## en

Reusable voice dictation streams (`dictation_reusable_permit_v0`) now include a compact, zero-latency snippet of recent visible messages in the current conversation (`start.context.text`: up to 6 messages, ≤ 100 code points each, ≤ 500 total, strictly scoped to the active server with deleted/system/failed/call-record rows, fenced code blocks, and bare URLs stripped) to improve bilingual speech recognition accuracy.

## ja

再利用可能な音声入力ストリーム（`dictation_reusable_permit_v0`）の開始時に、現在の会話の直近メッセージから軽量なコンテキスト（`start.context.text`：最大 6 件・各 100 文字以内・合計 500 文字以内、サーバー境界を厳密に検証し削除済み・システム・送信失敗・通話記録やコードブロック・URL を除外）をゼロ遅延で送信し、音声認識精度を向上させました。
