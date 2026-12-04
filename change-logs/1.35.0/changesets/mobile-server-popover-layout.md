---
type: fixed
area: navigation
platforms: [android, ios]
rollout: full
---

## zh-CN
- 修复手机端服务器切换面板在安装较多第三方应用时的布局挤压问题：1–5 个服务器按实际数量完整展示（不裁切行），6 个及以上时服务器列表在自身内部滚动并固定展示 4.5 行以露出半行滚动提示；面板底部应用网格不再平铺全部已安装应用，最多只占满单行 4 格的剩余空位（其余应用通过「应用」入口访问，且在「编辑导航栏」中仍可自由添加）；面板顶部始终停留在状态栏下方，整块内容超出可用视口时整体滚动。

## en
- Fixed the phone Server Switcher popover layout when many third-party Apps are installed: 1–5 servers always render at their full unclipped row height, and 6+ servers scroll internally at 4.5 rows with a half-row scroll cue; the bottom places grid no longer tiles every installed App and fills at most the remaining slots of a single 4-column row (all Apps remain accessible via the Apps tile and pickable in Edit navigation bar); the panel stops below the status bar and scrolls as one piece when taller than the available viewport.

## ja
- サードパーティアプリを多数インストールした環境で、モバイル版サーバー切替ポップオーバーの表示が圧迫される不具合を修正しました。サーバーが 1〜5 件のときは実際の件数分の高さをそのまま切らずに表示し、6 件以上では内部スクロールに切り替えて 4.5 行（5 行目の半分をスクロールの目印として表示）に固定します。下部のプレイスグリッドは全インストール済みアプリを並べるのをやめ、1 行 4 列の空き枠に収まる分だけ表示します（他のアプリは「アプリ」から開け、「ナビゲーションバーを編集」からも引き続き追加できます）。パネル上端は常にステータスバーの下で止まり、表示領域を超える場合はパネル全体がスクロールします。
