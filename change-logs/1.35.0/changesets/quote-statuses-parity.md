---
type: improved
area: chat
platforms: [android, ios, desktop]
rollout: full
---

## zh-CN
- 引用回复现在会同步展示原消息的删除、隐藏、不可查看与修改状态：原消息被删除或仅对自己隐藏时，引用块会以不可点击的弱化提示行显示「该消息已删除」（不再露出服务端占位文本、作者、时间或跳转入口）；无权限查看或仅含 `msg=` 锚点时显示「无法查看这条消息」；引用的片段被编辑移除时保留原消息作者与跳转并显示「引用的内容已修改」，整条消息引用被编辑时自动更新为最新摘要。会话打开期间，被引用的原消息发生实时编辑或删除时，当前会话内引用它的回复会自动刷新。

## en
- Quote replies now reflect the current status of the referenced message across REST reads, `/resolved-quotes` hydration, and live updates: deleted or hidden original messages render as a single non-clickable muted line ("This message was deleted") with no author, excerpt, or jump target; unavailable quotes and bare `> msg=<id>` blocks render "You can't view this message"; passage quotes whose quoted text was edited out keep the author and jump action while displaying "The quoted text was edited"; and whole-message quotes of edited messages update to the server's current excerpt. Open conversations automatically refresh loaded replies quoting a message when it is edited or deleted in real time.

## ja
- 引用返信で元のメッセージの削除・非表示・閲覧不可・編集ステータスを反映するようになりました。元のメッセージが削除または自分のみ非表示になった場合、作成者・抜粋・ジャンプ先を表示せずクリック不可の「このメッセージは削除されました」行を表示します。閲覧できない引用や `> msg=<id>` のみのブロックには「このメッセージは表示できません」を表示し、引用箇所が編集で変更された場合は作成者とジャンプを維持しつつ「引用された内容は編集されました」と表示します。会話を開いている最中に元のメッセージがリアルタイムで編集・削除された場合、そのメッセージを引用している返信も自動で更新されます。
