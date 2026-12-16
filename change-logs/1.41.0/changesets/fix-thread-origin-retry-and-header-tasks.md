---
version: 1.41.0
kind: fix
rollout: general
pull_request: 6948
---

## en

- Reopening a reply thread after an initial original-message load failure now retries fetching the original message instead of caching the error state, and the top bar keeps the thread's task list reachable even when the original message or its preview is unavailable.

## zh-CN

- 回复消息列首次拉取原消息失败后，退出重进会重新拉取原消息而不再保留失败缓存；原消息暂不可用或缺少预览时，顶栏仍会显示并可打开该消息列关联的任务列表。

## zh-TW

- 回覆訊息列首次拉取原訊息失敗後，退出重進會重新拉取原訊息而不再保留失敗快取；原訊息暫不可用或缺少預覽時，頂欄仍會顯示並可開啟該訊息列關聯的任務清單。
