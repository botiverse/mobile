---
type: improved
area: activity
platforms: [android, ios, desktop]
rollout: full
pull_request: 6877
---

## zh-CN

优化已关注主题的实时同步：未关注主题的新回复不再触发全量关注列表重载，已读后移出未读列表的关注主题会在会话内记忆并在有新回复时直接快速同步。

## en

Improved live sync for followed threads: replies in unfollowed threads no longer trigger full followed-list reloads, and followed threads that drop off the unread list after being read are remembered during the session so new replies sync directly without extra round-trips.

## ja

フォロー中スレッドのリアルタイム同期を改善しました。未フォローのスレッドへの返信でフォロー一覧全体を再読み込みしないようになり、既読後に未読一覧から外れたフォロー中スレッドもセッション内で記憶して、新しい返信を無駄な往復なしで素早く同期します。
