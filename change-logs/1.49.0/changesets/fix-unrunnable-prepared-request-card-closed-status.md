---
type: fixed
area: thread
platforms: [android, ios, desktop]
rollout: full
pull_request: 7304
---

## zh-CN

修复了部分无法继续执行的请求卡片（例如相关对象已归档、迁移或权限变更）在时间线中误显示为「已过期」的问题，现在会正确显示为「已关闭」并展示具体原因说明；真正超时的请求卡片仍保留「已过期」状态。

## en

Fixed prepared request cards that can no longer be carried out (for example, because the target was archived or moved, or permissions changed) showing as "Expired"; they now show as "Closed" with the reason shown on the card, while cards that timed out still show as "Expired".

## ja

対象のアーカイブや移動、権限の変更などにより実行できなくなったリクエストカードが「期限切れ」と誤表示されていた問題を修正し、理由の説明とともに「終了」と表示するようにしました。タイムアウトしたカードは引き続き「期限切れ」と表示されます。
