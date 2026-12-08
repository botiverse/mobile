---
type: improved
area: ui
platforms: [android, ios, desktop]
rollout: full
---

## zh-CN
- 弹出框、菜单、面板和整页提示的空白处不再被读屏（TalkBack / VoiceOver）当成“按钮”读出，里面的文字也会逐条读出；点空白处仍不会点到下面的内容，拖动、滚动和返回手势不变。这些“挡住点击”的地方统一改用设计系统的 `raftTapSink`。

## en
- Blank space on popovers, menus, panels and full-screen notices is no longer announced as a "button" by TalkBack / VoiceOver, and the text inside is read item by item; a tap there still does not reach what is underneath, and drags, scrolls and back swipes are unchanged. These tap blockers now all use the design system's `raftTapSink`.

## ja
- ポップオーバー、メニュー、パネル、全画面の案内の空白部分が TalkBack / VoiceOver で「ボタン」と読み上げられなくなり、中のテキストも項目ごとに読み上げられるようになりました。空白部分をタップしても下の内容には届かず、ドラッグ・スクロール・戻るスワイプの動作は変わりません。これらのタップ遮断はデザインシステムの `raftTapSink` に統一しました。
