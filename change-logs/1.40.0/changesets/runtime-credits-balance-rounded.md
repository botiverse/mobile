---
type: fixed
area: computers
platforms: [android, ios, desktop]
pull_request: 6744
rollout: full
---

## zh-CN

电脑页运行时用量卡片上的余额不再显示一长串小数。余额大于等于 1 时向下取整并加千分位（例如 62,495 credits），小于 1 时最多保留两位有效数字（例如 0.51 credits），数字不会比实际剩下的多。

## en

The credits balance on a runtime's usage card no longer shows a long run of decimals. A balance of 1 or more is rounded down to a whole number with digit grouping (for example 62,495 credits); below 1 it keeps at most two significant digits (for example 0.51 credits), so it never reads more than is left.

## ja

ランタイムの使用量カードのクレジット残高に、長い小数が表示されなくなりました。1 以上の残高は切り捨てて整数にし、桁区切りを付けて表示します（例：62,495 credits）。1 未満は有効数字 2 桁までを表示します（例：0.51 credits）。実際の残りより多く表示されることはありません。
