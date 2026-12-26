---
type: added
area: composer
platforms: [android, ios, desktop]
pull_request: 7213
rollout: gated
flag: mention_nicknames_v0
---

## zh-CN

在 `mention_nicknames_v0` 开关下，输入框中的提及现在以浅底色昵称单元显示（底层文本、复制与发送仍保持 `@handle`），重名成员在输入框与已发送消息中都会在昵称后附带等宽小号账号名区分。

## en

Behind `mention_nicknames_v0`, mentions in the composer now render as light-highlighted nickname units while keeping `@handle` in stored, copied, and sent text, and shared nicknames show their monospace account handle in both the composer and sent messages.

## ja

`mention_nicknames_v0` フラグ有効時、入力欄のメンションが淡い背景のニックネーム単位で表示されるようになり（保存・コピー・送信テキストは `@handle` のまま）、同名のメンバーは入力欄と送信済みメッセージの両方でニックネームの後ろに等幅のアカウント名が添えられます。
