---
type: fixed
area: composer
platforms: [android, ios, desktop]
pull_request: 7230
rollout: gated
flag: mention_nicknames_v0
---

## zh-CN

修复在 `mention_nicknames_v0` 开关下，复制或剪切昵称与账号名不同的提及单元时剪贴板写入渲染昵称而非原始 `@handle`，导致粘贴后提及胶囊失效的问题。

## en

Fixed copying or cutting mention units under `mention_nicknames_v0` writing the rendered nickname instead of the raw `@handle` to the clipboard when a member's nickname differs from their handle, which caused pasted mentions to lose their pill and structured mention semantics.

## ja

`mention_nicknames_v0` フラグ有効時に、ニックネームとハンドルが異なるメンションをコピーまたはカットすると、元の `@handle` ではなく表示上のニックネームがクリップボードに書き込まれ、貼り付け後にメンションピルが失われる問題を修正しました。
