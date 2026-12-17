---
type: fixed
area: thread
platforms: [android, ios]
rollout: full
---

## zh-CN

修复实时推送到达的引用回复消息在执行「复制 Markdown」、多选「复制 Markdown」、「选择文字」及「引用」时误带出 `(quoted message unavailable)` 占位文本的问题；这些操作现在统一使用当前读者已解析的引用原文。

## en

Fixed Copy Markdown (single, in-place, and multi-select), Select Text, and Quote actions on live quote-reply messages so they use the reader's hydrated quote text instead of the neutral `(quoted message unavailable)` broadcast placeholder.

## ja

リアルタイム配信された引用返信メッセージに対して「Markdown をコピー」（単体・本文選択・複数選択）、「テキストを選択」、「引用」を実行した際に、プレースホルダーの `(quoted message unavailable)` ではなく閲覧者向けに復元された引用テキストが使われるようになりました。
