---
type: improved
area: voice-call
platforms: [android, ios]
rollout: full
pull_request: 6916
---

## zh-CN

优化了 Agent 语音通话悬浮卡片体验：实时字幕现支持保留最多 200 轮完整多行对话并在固定高度区域内平滑滚动，默认自动跟随最新字幕，上滑翻看历史时暂停自动滚底并提供“回到底部”按钮一键回到最新内容；同时统一了收起后的悬浮卡片样式（改为容器圆角而非胶囊圆角），手机端收起为贴合屏幕右边缘的圆角矩形标签（支持沿边缘拖拽与轻触展开），平板宽屏收起为右下角紧凑圆角卡片（内置静音与挂断操作），并在麦克风异常、通话结束或出错以及再次点击“通话”入口时自动展开。

## en

Improved the floating Agent voice call card: live captions now retain up to 200 unclamped multi-turn lines in a fixed-height scrollable area that auto-follows the latest speech, pauses auto-follow when you scroll up to read earlier turns, and offers a compact "Back to bottom" button to jump back; collapsed call surfaces now use unified container rounding instead of a pill shape—docking as a draggable right-edge rounded-left tab on compact phones and a compact bottom-right corner card with mute and hang-up controls on wide tablets—and automatically expand when the microphone is blocked, the call ends or fails, or you tap Call again.

## ja

エージェント音声通話のフローティングカードを改善しました。リアルタイム字幕は最大 200 ターンまでの全文を折り返し表示のまま固定高さのスクロール領域で閲覧できるようになり、通常は最新の発話に自動追従し、過去の履歴へ上スクロールすると追従を一時停止して「最下部に戻る」ボタンからいつでも最新へ戻れます。また、折りたたみ時の外観をピル型からコンテナ角丸に統一し、スマートフォンでは右端に吸着してドラッグできるタブ、タブレットなどのワイド画面ではミュート・通話終了ボタンを備えた右下のコンパクトカードとして表示され、マイク異常や通話終了・エラー時、または通話ボタンを再度押した際に自動で展開されます。
