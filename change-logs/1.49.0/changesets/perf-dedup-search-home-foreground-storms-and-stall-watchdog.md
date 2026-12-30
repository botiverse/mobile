---
type: improved
area: performance
platforms: [android, ios, desktop]
rollout: full
pull_request: 7293
---

## zh-CN

优化切回前台与打开搜索页时的后台请求风暴，并补充 Android 页面内主线程卡顿监测：打开搜索页时直接复用已加载的首页数据不再重复冷拉，合并切回前台短时间内的重复侧边栏排序与更新状态检查（并移出主线程），同时在前景页面增加低开销主线程卡顿看门狗以捕获静态页卡顿落点。

## en

Reduced redundant foreground and Search-open refresh storms and added Android in-screen main-thread stall monitoring: Search now reuses the live Home store instead of cold-fetching a duplicate snapshot, burst sidebar-order and app-update status checks on resume are coalesced (with update status checks moved off the main thread), and a foreground-only main-thread watchdog records bounded stack samples when a static screen stalls.

## ja

フォアグラウンド復帰時および検索画面表示時の重複リクエストを削減し、Android の画面内メインスレッド停滞監視を追加しました。検索画面は読み込み済みのホームデータを再利用して重複取得を避け、復帰直後のサイドバー順・アップデート状態チェックを統合（メインスレッド外で実行）し、フォアグラウンド表示中のみ動作する軽量ウォッチドッグで静的画面のフリーズ原因を記録します。
