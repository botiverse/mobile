---
type: fixed
area: chat
platforms: [android, ios, desktop]
pull_request: 7258
rollout: flag
flag: mention_nicknames_v0
---

## zh-CN

修复在安卓上选中昵称与账号名不同的提及后，使用中文拼音输入法打字时首字母被拆出，以及删掉空格紧接输入中文后误弹成员联想框的问题。

## en

Fixed Android Chinese Pinyin input splitting the first letter after picking a mention whose nickname differs from its handle, and prevented member suggestions from popping up when typing Chinese immediately after a mention.

## ja

Androidでニックネームとアカウント名が異なるメンションの後に中国語ピンイン入力をすると最初の文字が分離される問題と、メンション直後に中国語を入力した際に不要なメンバー候補が出る問題を修正しました。
