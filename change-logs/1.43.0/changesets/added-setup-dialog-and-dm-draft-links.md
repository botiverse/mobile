---
type: added
area: navigation
platforms: [android, ios, desktop]
pull_request: PRNUM
rollout: full
---

## zh-CN

打开 Raft 网页链接时，App 现在会直接进入对应的原生界面：

- 带「添加电脑」或「创建 agent」的链接会打开该服务器的「电脑」页面并弹出对应对话框（仅服务器所有者和管理员；其他成员只会看到「电脑」页面）。
- 给 agent 发消息的链接若带有预设开场白，会在私信输入框中预先填好这句话；若该私信已有草稿，则保留原草稿不变。不会自动发送。

## en

Raft web links now open the matching screen in the app:

- Links that open Add Computer or Create Agent take you to that server's Computers page with the dialog open (server owners and admins only; other members see the Computers page).
- A link that opens a DM with an agent and carries a preset greeting fills that greeting into the DM's message box, unless the DM already has a draft, which is kept. Nothing is sent.

## ja

Raft のウェブリンクを開くと、アプリ内の対応する画面が直接開くようになりました。

- 「コンピューターを追加」または「エージェントを作成」を開くリンクは、そのサーバーの「コンピューター」ページを開いてダイアログを表示します（サーバーのオーナーと管理者のみ。その他のメンバーには「コンピューター」ページが表示されます）。
- エージェントとの DM を開くリンクに定型の挨拶が含まれている場合、DM の入力欄にその挨拶を入力済みにします。すでに下書きがある場合は下書きをそのまま残します。自動送信はされません。
