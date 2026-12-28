---
area: search
type: fixed
platforms: [android, ios, desktop]
rollout: full
---

## zh-CN

修复消息搜索失败时在存在其他匹配分组（如频道、成员或成果）的情况下不显示错误提示且残留旧结果的问题，并支持显示「结果可能不全」提示与词过长错误说明。

## en

Fixed message search failures being hidden or leaving stale results when channels, people, or artifacts also matched, added the partial-results notice when `mayLackMessages` is returned, and surfaced a clear non-retryable message when a search word is too long.

## ja

チャンネル・メンバー・アーティファクトなど他のグループが一致したときにメッセージ検索の失敗や古い結果が残る問題を修正し、結果が不完全な可能性がある場合の案内と長すぎる検索語のエラー表示に対応しました。
