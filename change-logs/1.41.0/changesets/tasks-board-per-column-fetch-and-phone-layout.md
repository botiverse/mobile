---
type: fixed
area: tasks
platforms: [android, ios]
pull_request: 6914
rollout: full
---

## zh-CN

修复了手机端任务看板中列计数与空状态不一致（例如标题显示「待办 1」但内容却显示「暂无待办任务」）的问题：看板模式现与 Web 端保持一致，按各状态列分别拉取与分页加载任务（每列每次 20 条），加载中显示轻量的加载提示而非误闪空状态；同时将看板列宽调整为 232dp（在手机屏幕上自然露出一列半以提示横向滑动），收紧空列与折叠列的静止高度，并统一了英文空状态文案中的状态名大小写（如 `No Todo tasks`）。

## en

Fixed a mismatch in the Tasks board where a status column could show a non-zero count (such as `Todo 1`) alongside an empty state (`No todo tasks`): Board mode now fetches and paginates each status column independently (20 tasks per column) and shows a subtle loading indicator while a column is fetching. Board column width is also aligned to 232dp so phones naturally show ~1.5 columns as a horizontal scroll cue, empty and collapsed column cards wrap snugly at the top, and English empty-state copy now capitalizes status names (e.g. `No Todo tasks`).

## ja

モバイル版タスクボードで列の件数と空表示が食い違う問題（例：「未着手 1」と表示されているのに「未着手のタスクはありません」と表示される）を修正しました。ボード表示では各ステータス列ごとに独立してタスクを取得・ページング（1列あたり20件）し、読み込み中は空表示ではなく控えめな読み込み表示を出します。あわせて列幅を 232dp に調整して横スクロールの手がかりとして約1.5列が見えるようにし、空列や折りたたみ列の高さをコンパクトに収め、英語の空状態コピーのステータス名表記（`No Todo tasks` など）を統一しました。
