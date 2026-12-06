---
type: improved
area: performance
platforms: [android, ios, desktop]
rollout: full
---

## zh-CN
- 进一步减少打开会话和回复串后的列表跳动：冷开会话前提前从本地磁盘预热已缓存的 App 链接卡片与 Artifact 摘要，首帧直接展示；宽屏回复串首帧即预留大纲侧栏宽度，避免正文折行重排；并减少卡片或图片加载时多余的二次位置调整。

## en
- Further reduced message-list layout jumps after opening conversations and reply threads: cached App link cards and Artifact summaries now load from disk before the first frame paints, wide reply threads reserve outline rail width up front to avoid text reflow, and redundant scroll re-adjustments when cards or media finish loading are avoided.

## ja
- 会話や返信スレッドを開いた直後のメッセージ一覧のレイアウト跳ねをさらに軽減しました。キャッシュ済みの App リンクカードや Artifact サマリーを初回描画前にローカルディスクから読み込み、ワイド画面の返信スレッドではアウトライン欄の幅を最初から確保して折り返し再配置を防ぎ、カードやメディア読み込み時の不要なスクロール再調整を減らしました。
