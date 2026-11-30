---
type: changed
area: thread
platforms: [android, ios, desktop]
pull_request: 6237
rollout: full
---

## zh-CN
- 别人看等某人处理的卡片（提问、建频道、借用账号等）时，头部状态只写“等待中”，标题不再被挤窄；“等 **某某** 回答”放到卡片底部原来放按钮的那一行，从行首开始，名字加粗、完整显示，过长时换行（“回答”等固定字整体换到下一行，不会拆开），点名字可打开对方资料卡。被请求的人看到的卡片不变。

## en
- On a card waiting on someone else (a question, a channel to create, an account request…), the header now says just "Waiting", so a long title keeps its width; "Waiting on **{person}** to answer" sits in the card's last row, where the buttons would be, starting at the row's start, the full name in bold and wrapping instead of being cut off (the words around it move to the next line whole); tapping the name opens their profile. The card looks the same for the person it asks.

## ja
- 他のメンバーを待っているカード（質問、チャンネル作成、アカウントのリクエストなど）では、ヘッダーのステータスを「回答待ち」だけにし、長いタイトルが狭くならないようにしました。「**{person}** の回答を待っています」はボタンがあった最下行の先頭から表示し、名前は太字で省略せず折り返し（前後の決まった文言は途中で改行しません）、タップするとプロフィールを開きます。依頼された本人のカードは変わりません。
