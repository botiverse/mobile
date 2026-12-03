---
type: changed
area: thread
platforms: [android, ios, desktop]
rollout: full
---

## zh-CN
- `question:ask` 提问卡片过期后改为软过期：超过截止时间但仍处于待回答状态时，卡片显示「已过期」标识与可继续回答提示，同时保留回答选项、表单提交与关闭（×）按钮，并继续保留在「待回答」列表中；服务端已硬过期或非提问类操作卡片仍按原规则终止交互。

## en
- Question cards (`question:ask`) now use soft expiry: once past their deadline while still prepared, they show the "Expired" status and past-deadline note while keeping answer options, form submission, and close (`×`) active, and remain in the "To answer" list; stored-expired question cards and non-question action cards remain hard-ended as before.

## ja
- 質問カード（`question:ask`）にソフト期限切れを導入しました。期限を過ぎても未回答のカードは「期限切れ」ステータスと引き続き回答できる旨の案内を表示しつつ、回答選択肢・フォーム送信・クローズ（×）をそのまま利用でき、「回答待ち」一覧にも残ります。サーバー側で期限切れになった質問カードおよび質問以外のアクションカードは従来通り操作不可になります。
