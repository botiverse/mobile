---
type: changed
area: home
platforms: [android, ios, desktop]
pull_request: 6341
rollout: full
---

## zh-CN
- 首页侧边栏的未读提示现在和网页一致：
  - 你还没加入的频道有新消息时，行尾会显示一个灰色小点（之前什么都不显示）。
  - 已静音频道的灰色未读数现在同时显示频道未读数和有新回复的消息列数（例如「5 · 消息列 1」），和未静音时的粉色徽标一样；之前只显示其中一个数字。
  - 已静音的私信即使有人 @ 你，也保持安静：未读数为灰色、名字不加粗，@ 标记照常显示；之前被 @ 时会变成粉色徽标。

## en
- Unread marks in the Home sidebar now match the web:
  - A channel you haven't joined shows a small grey dot when it has new messages (before, it showed nothing).
  - A muted channel's grey count now shows both its unread messages and its threads with new replies (for example "5 · thread 1"), like the pink badge of an unmuted channel; before, it showed only one of the two numbers.
  - A muted direct message stays quiet even when you're @mentioned: the count stays grey and the name isn't bold, and the @ marker still shows. Before, a mention turned it into the pink badge.

## ja
- ホームのサイドバーの未読表示を Web と同じにしました。
  - 参加していないチャンネルに新着メッセージがあると、行の端に小さな灰色の点を表示します（これまでは何も表示されませんでした）。
  - ミュートしたチャンネルの灰色の件数に、未読メッセージ数と新しい返信があるスレッド数の両方を表示します（例:「5 · スレッド 1」）。ミュートしていないチャンネルのピンクのバッジと同じです。これまではどちらか一方の数だけでした。
  - ミュートしたダイレクトメッセージは、@メンションされても目立たないままです。件数は灰色、名前は太字にならず、@マークは引き続き表示されます。これまではメンションされるとピンクのバッジになっていました。
