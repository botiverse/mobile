---
type: improved
area: activity
platforms: [android, ios, desktop]
rollout: full
---

## zh-CN

返回「动态」或「待回答」页面触发数据拉取时，若请求耗时超过 500 毫秒，顶栏标题位现会原位显示「更新中…」（不挤动布局，保留未读数副标题），快速拉取与后台静默对账保持静默不闪烁，避免页面看起来像卡住。

## en

Returning to Activity or To answer now surfaces the in-place "Updating…" header status when a foreground refresh takes longer than 500 ms over already-shown rows (preserving the unread count subtitle with zero layout shift), while fast refreshes and routine background reconciles stay quiet.

## ja

「アクティビティ」または「未回答」画面に戻った際の再取得が 500 ミリ秒を超える場合、ヘッダーのタイトル位置に「更新中…」をそのまま表示するようにしました（レイアウトは動かず未読数のサブタイトルも維持されます）。素早い更新や通常のバックグラウンド同期では表示されません。
