---
type: fixed
area: computers
platforms: [android, ios, desktop]
pull_request: 6744
rollout: full
---

## zh-CN

电脑页运行时用量卡片上的余额不再显示一长串小数。余额大于等于 1 时四舍五入到整数并加千分位（例如 62,496 credits，和 Codex 命令行里显示的是同一个数），小于 1 时最多保留两位有效数字并向下取（例如 0.51 credits），不会显示成 0。

## en

The credits balance on a runtime's usage card no longer shows a long run of decimals. A balance of 1 or more is rounded to the nearest whole number with digit grouping (for example 62,496 credits, the same number the Codex CLI shows); below 1 it keeps at most two significant digits, rounded down (for example 0.51 credits), so it never reads 0.

## ja

ランタイムの使用量カードのクレジット残高に、長い小数が表示されなくなりました。1 以上の残高は四捨五入して整数にし、桁区切りを付けて表示します（例：62,496 credits。Codex CLI と同じ数です）。1 未満は有効数字 2 桁までを切り捨てて表示します（例：0.51 credits）。0 と表示されることはありません。
