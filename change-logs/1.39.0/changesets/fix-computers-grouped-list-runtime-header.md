---
type: fixed
area: settings
platforms: [android, ios, desktop]
rollout: full
---

## zh-CN
- 修复计算机页列表视图在手机上分组时，运行时表头（Claude / Codex / Grok…）夹在「N 台 Computer 需要处理」和第一个分组之间、下面留出一段空白、看起来像一个空分区的问题；宽屏上这行表头也离数值太远、空格让列看起来没对齐。现在任何宽度都不再显示这行表头：每台电脑的用量格自带运行时图标和名称，也只列出它自己有的运行时，宽屏排成一行，手机上按宽度和系统字号换行（横屏时避开刘海和侧边栏）；顶部数量行里的「N 台需要处理」可直接点开「需要处理」筛选，不再在工具栏下面重复一行「N 台 Computer 需要处理」；第一个分组标题紧接在工具栏下方。

## en
- Fixed the Computers page's grouped List view on a phone showing the runtime header (Claude / Codex / Grok…) between "N computers need attention" and the first group, over a blank band that looked like an empty section; on a wide window the header sat far above the values and blank cells made its columns look misaligned. There is no header row at any width now: each computer's usage cells carry their runtime's icon and name, and only the runtimes it has, in one row on a wide window and wrapping on a phone to fit its width and system font size (clear of a landscape phone's cutout or side bar). The counts line's "N need attention" opens the Needs attention filter, so there is no second "N computers need attention" line under the toolbar, and the first group title sits right under the toolbar.

## ja
- コンピューターページのリスト表示をスマートフォンでグループ化したとき、ランタイムの見出し行（Claude / Codex / Grok…）が「要対応のコンピューター N 台」と最初のグループの間に挟まり、下に空白ができて空のセクションのように見えていた問題を修正しました。ワイド画面でも見出し行が値から離れすぎ、空のセルで列がずれて見えていました。どの幅でも見出し行は表示せず、各コンピューターの使用量セルにランタイムのアイコンと名前を付け、そのコンピューターにあるランタイムだけを並べます。ワイド画面では 1 行に、スマートフォンでは幅とシステムの文字サイズに合わせて折り返します（横向きではノッチやサイドバーを避けます）。上部の件数行の「N 台要対応」をタップすると「要対応」で絞り込まれるため、ツールバーの下に同じ件数の行を重ねて表示しません。最初のグループ見出しはツールバーのすぐ下に表示されます。
