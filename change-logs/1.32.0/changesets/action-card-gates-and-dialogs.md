---
type: fixed
area: thread
platforms:
  - android
  - ios
  - desktop
rollout: full
---

## zh-CN

- 补齐动作卡片前端权限门控（归档频道、访客、未加入频道、`agent:create` 管理员权限、`seats:add` 所有者权限与本人发起请求），无权限时统一折叠为「仅查看」并隐藏计费/增购按钮。
- `agent:create` 动作卡片现在会完整保留并预填 `hosting: "antiproton"`（云端托管）与 `model` 推荐模型，并在创建请求中携带卡片绑定信息。
- `channel:create` 与 `channel:add_member` 动作卡片点击后先打开可编辑确认弹窗（支持修改频道信息或移除待添加成员），不再直接静默提交。

## en

- Added front-end action card read-only permission gates (archived channels, guests, unjoined channels, `agent:create` owner/admin requirement, `seats:add` owner-only requirement, and own requests), folding unauthorized cards as "View only" and hiding billing/seat-add actions.
- Preserved and prefilled `hosting: "antiproton"` and `model` on `agent:create` action cards, forwarding action-card binding metadata on submit.
- Routed `channel:create` and `channel:add_member` action cards through editable confirmation dialogs instead of executing immediately on tap.

## ja

- アクションカードのフロントエンド権限ゲート（アーカイブ済みチャンネル、ゲスト、未参加チャンネル、`agent:create` の管理者権限、`seats:add` のオーナー限定、自身の送信リクエスト）を揃え、権限がない場合は「閲覧のみ」として折りたたみ、課金・シート追加ボタンを非表示にしました。
- `agent:create` アクションカードで `hosting: "antiproton"` と `model` のプリフィルを保持し、作成リクエストにカード紐付け情報を引き継ぐようにしました。
- `channel:create` と `channel:add_member` アクションカードをタップ時に即実行せず、編集・確認ダイアログを経由するようにしました。
