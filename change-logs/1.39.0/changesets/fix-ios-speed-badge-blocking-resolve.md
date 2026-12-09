---
type: internal
area: messaging
platforms: [ios]
rollout: full
---

## zh-CN
- iOS 视频播放器的长按倍速提示文案改为在后台线程解析并按界面语言缓存，不再在每次创建播放器时于主线程阻塞读取四条带参数的字符串；修复共享 iosTest 在 RaftVideoPlayerDormantIosTest 中卡死 20 分钟的问题。

## en
- The iOS video player's long-press speed pill texts now resolve off the main thread and are cached per UI language, instead of four blocking formatted-string reads on the main thread every time a player is composed; this fixes shared iosTest hanging for 20 minutes in RaftVideoPlayerDormantIosTest.

## ja
- iOS 動画プレーヤーの長押し倍速ピルの文言を、プレーヤーを構成するたびにメインスレッドで引数付き文字列を 4 回ブロッキングで読むのではなく、バックグラウンドで解決して UI 言語ごとにキャッシュするようにしました。共有 iosTest が RaftVideoPlayerDormantIosTest で 20 分間止まる問題を修正します。
