---
type: fixed
area: computers
platforms: [ios, android]
rollout: full
---

## zh-CN

- 修复电脑异步操作轮询遇到不可恢复的请求拒绝时持续空等的问题，遇到此类错误时立即结束等待。

## en

- Stop polling asynchronous Computer operations immediately when the server refuses the poll with a non-transient 4xx status (preserving retries for 408 and 429).

## ja

- コンピューターの非同期操作のポーリングが一時的でない 4xx エラーで拒否された際、不要に待機し続けず即座に終了するようにしました（408/429 は再試行を維持）。
