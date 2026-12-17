---
type: fixed
area: settings
platforms: [android, ios]
rollout: full
---

## en

Fixed a freeze and out-of-memory crash when expanding large Orphaned Joint Channels, Archived Channels, or Archived Agents lists on Server Profile by lazily virtualizing rows directly into the page list.

## zh-CN

修复了在服务器信息页展开包含大量条目的「无本地成员的跨服频道」「已归档频道」或「已归档 Agent」列表时卡顿或内存溢出闪退的问题，现在这些折叠列表按可见区域懒加载渲染。

## ja

サーバー情報ページで件数の多い「孤立した共同チャンネル」「アーカイブ済みチャンネル」「アーカイブ済みエージェント」を展開した際にフリーズやメモリ不足でクラッシュする問題を修正し、表示領域のみ遅延レンダリングするようにしました。
