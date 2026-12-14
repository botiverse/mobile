---
type: improved
area: ui
platforms: [android, ios, desktop]
pull_request: 6843
rollout: full
---

## zh-CN

提升了动态、输入框候选面板与智能体详情页的首帧响应体验：动态列表在本地已有缓存快照时会立即展示频道和私信动态，无需等待首页列表上下文计算完成；在频道和私信输入框输入 `@` 或 `#` 时会即时筛选并展示本地已知的成员与频道候选，后台静默补全全量名单并无感合并；智能体详情页现已同步读取本地标签页顺序，并在左右滑动切换子标签页时直接渲染相邻标签内容，不再闪出全屏“加载中…”。

## en

Activity now renders cached snapshots immediately on the first frame instead of waiting for Home list decorations to finish computing, typing `@` or `#` in the composer immediately filters and displays locally known members and channels while full remote candidates finish loading silently in the background, and Agent profile pages now read local tab order synchronously and keep adjacent tabs rendered throughout horizontal swipe gestures without showing a full-screen loading spinner.

## ja

アクティビティ、入力欄の候補パネル、およびエージェント詳細画面の初期表示と操作感を改善しました。アクティビティはホーム一覧の読み込み完了を待たずにローカルキャッシュ済みスナップショットを即座に表示し、入力欄で `@` や `#` を入力した際もローカルで既知のメンバーやチャンネル候補を即座に絞り込んで表示しつつバックグラウンドで全件を静かに統合します。また、エージェント詳細画面ではローカルのタブ順序を同期的に読み込み、左右スワイプ中も隣接タブの内容をそのまま描画して全画面の「読み込み中…」スピナーが表示されないようにしました。
