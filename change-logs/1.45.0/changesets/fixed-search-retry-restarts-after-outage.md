---
type: fixed
area: search
platforms: [android, ios, desktop]
pull_request: 7151
rollout: full
---

## zh-CN

搜索加载更多结果失败时，现在会说明原因并提供“重试”；搜索服务短暂不可用后，重试会从头重新搜索，不再一直失败。

## en

When search can't load more results, it now says why and offers Retry, and a retry after a temporary search outage starts over instead of failing again.

## ja

検索で続きの結果を読み込めなかったとき、理由と「再試行」を表示するようになりました。検索が一時的に利用できなくなった後の再試行は、失敗を繰り返さず最初から検索し直します。
