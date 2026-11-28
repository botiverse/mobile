---
type: added
area: ui
platforms: [android, ios, desktop]
rollout: full
pull_request: 6099
---

## zh-CN
- 首页侧栏新增多选模式与底部浮动批量操作栏（`HomeSidebarSelectionBar`）：支持从会话「移至分组」子菜单选择「多选」或从分组头部菜单选择「选择会话」进入。
- 支持行级复选框与分组头三态复选框（折叠分组显示「· N 项已选」），并支持批量移至分组 / 新建分组（带撤销提示）、批量标记已读、批量置顶 / 取消置顶以及批量退出频道（带确认弹窗与不可退出会话提醒）。

## en
- Added Home sidebar multi-select mode and floating bulk selection bar (`HomeSidebarSelectionBar`), accessible from a conversation's Move to section menu ("Select several") or a section header menu ("Select conversations").
- Added per-row checkboxes, tri-state section header checkboxes (with collapsed `· N selected` indicator), bulk Move to section / New section with Undo toast, bulk Mark as read, bulk Pin / Unpin, and conditional bulk Leave confirmation with skipped-item warning.

## ja
- ホームサイドバーに複数選択モードとフローティング一括操作バー（`HomeSidebarSelectionBar`）を追加しました。会話の「セクションに移動」メニューの「複数選択」またはセクションヘッダーメニューの「会話を選択」から開始できます。
- 行ごとのチェックボックスとセクション見出しの 3 状態チェックボックス（折りたたみ時は「· N 件選択中」を表示）に加え、セクションへの一括移動／新規セクション作成（取り消しトースト付き）、一括既読、一括ピン留め／解除、確認ダイアログ付きのチャンネル一括退出に対応しました。
