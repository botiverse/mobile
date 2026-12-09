---
type: fixed
area: settings
platforms: [android, ios, desktop]
rollout: full
---

## zh-CN
- 修复计算机页列表视图在手机上分组时，运行时表头（Claude / Codex / Grok…）夹在「N 台 Computer 需要处理」和第一个分组之间、下面留出一段空白、看起来像一个空分区的问题：手机宽度放不下所有运行时列时不再显示这行表头，每台电脑的用量格自带运行时图标和名称，也只列出它自己有的运行时；顶部数量行里的「N 台需要处理」可直接点开「需要处理」筛选，不再在工具栏下面重复一行「N 台 Computer 需要处理」；第一个分组标题紧接在工具栏下方。平板或横屏放得下时仍是一行固定在所有分组上方的表头，每台电脑的用量格与表头列对齐。

## en
- Fixed the Computers page's grouped List view on a phone showing the runtime header (Claude / Codex / Grok…) between "N computers need attention" and the first group, over a blank band that looked like an empty section. When the phone is too narrow for every runtime column, there is no header row: each computer's usage cells carry their runtime's icon and name, and only the runtimes it has. The counts line's "N need attention" opens the Needs attention filter, so there is no second "N computers need attention" line under the toolbar, and the first group title sits right under the toolbar. A tablet or landscape window with room for every column keeps one header pinned above all groups, with every computer's cells in its columns.

## ja
- コンピューターページのリスト表示をスマートフォンでグループ化したとき、ランタイムの見出し行（Claude / Codex / Grok…）が「要対応のコンピューター N 台」と最初のグループの間に挟まり、下に空白ができて空のセクションのように見えていた問題を修正しました。すべてのランタイム列が収まらない幅では見出し行を表示せず、各コンピューターの使用量セルにランタイムのアイコンと名前を付け、そのコンピューターにあるランタイムだけを並べます。上部の件数行の「N 台要対応」をタップすると「要対応」で絞り込まれるため、ツールバーの下に同じ件数の行を重ねて表示しません。最初のグループ見出しはツールバーのすぐ下に表示されます。タブレットや横向きなど全列が収まる幅では、すべてのグループの上に固定された見出し行と、その列にそろった各コンピューターのセルを表示します。
