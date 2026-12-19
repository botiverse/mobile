---
type: fixed
area: search
platforms:
  - android
  - ios
  - desktop
pull_request: PR_NUMBER
rollout: full
---

## zh-CN

按相关度搜索（默认排序）范围太大时，服务器会改为按最新排序返回，而且可能一次还没把消息搜完。现在搜索页会像按最新排序时一样，说明已经搜到哪个时间点并提供「继续搜索」；还没找到结果时显示「暂时还没有找到」，而不是误显示「没有结果」。

## en

When a search sorted by relevance (the default) is too broad, the server answers newest first and may not have gone through all the messages yet. The search page now handles this like a search sorted by newest: it says how far back it has searched and offers "Continue searching", and shows "No matches yet" instead of wrongly saying "no results".

## ja

関連度順（既定）の検索で範囲が広すぎる場合、サーバーは新しい順で結果を返し、まだすべてのメッセージを検索し終えていないことがあります。この場合も新しい順の検索と同じく、どこまでさかのぼって検索したかを表示して「検索を続行」を表示し、誤って「結果なし」と表示する代わりに「まだ一致する結果はありません」と表示するようになりました。
