---
type: fixed
area: messaging
platforms: [android, ios, desktop]
pull_request: 7035
rollout: full
---

## zh-CN

将系统通知文本中的「 · 」分隔符绑定到前一个词（使用不换行空格），确保长系统通知自动折行时在圆点之后换行，不再出现新行以「·」开头的情况。

## en

Bound " · " separators in system notice text to the preceding word with a no-break space so wrapped system notice lines always break after the dot rather than starting a line with "·".

## ja

システム通知テキスト内の「 · 」区切り文字を直前の語句にノーブレークスペースで結び付け、長いシステム通知が折り返された際に行頭が「·」で始まらないようにしました。
