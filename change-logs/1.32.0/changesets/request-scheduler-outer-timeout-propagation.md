---
type: fixed
area: sync
platforms: [android, ios, desktop]
rollout: full
---

## zh-CN
- 修复外层请求超时取消后，后续网络请求仍被误启动并产生 0 毫秒超时记录的问题。

## en
- Fixed outer request timeouts converting coroutine cancellation into ordinary errors and triggering phantom zero-duration timeout spans on subsequent requests.

## ja
- 外側のリクエストタイムアウトによるキャンセルが通常エラーに変換され、後続リクエストで 0ms のタイムアウト記録が発生する問題を修正しました。
