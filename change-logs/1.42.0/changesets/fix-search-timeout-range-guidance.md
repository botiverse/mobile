---
type: fixed
area: search
platforms: [android, ios, desktop]
pull_request: 6957
rollout: full
---

## zh-CN

在频道内搜索超时时，不再只显示通用加载失败提示，而是直接显示「搜索超时」并引导通过「时间」筛选添加或缩小日期范围后重试；加载更多结果遇到此类超时也会弹出相同提示；通用搜索超时则会提示添加频道或发送者筛选，或按最新排序后重试。

## en

Timed-out channel searches now show "Search timed out" with guidance to add or narrow the Time filter instead of a generic load failure, including a brief notice when loading more results hits the same timeout; general search timeouts now suggest adding a channel or sender filter or sorting by newest before retrying.

## ja

チャンネル内検索がタイムアウトした際に汎用エラーではなく「検索がタイムアウトしました」と表示し、「期間」フィルターで日付の範囲を指定または絞り込んで再試行するよう案内します。追加読み込み時のタイムアウトでも同様に案内を表示し、一般的な検索タイムアウトではチャンネルや送信者での絞り込みや新しい順への並べ替えを案内します。
