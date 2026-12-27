---
type: improved
area: chat
platforms: [android, ios, desktop]
rollout: full
pull_request: 7247
---

## zh-CN

宽屏模式下预览文件与附件（`compose_file_preview`）现通过 Navigation 3 覆盖层场景（`RaftOverlaySceneStrategy`）以居中灯箱浮层展示在当前工作区之上：底层多栏工作区保持挂载可见且状态不丢失，按下返回、Esc、关闭或点击遮罩仅关闭灯箱；同时隔离了 iPad 宽屏分栏与外层原生导航栏，避免内嵌子栈覆盖外壳导航栏，窄屏手机则保持原有整窗与系统返回手势体验。

## en

On wide screens, file and attachment preview (`compose_file_preview`) now opens as a Navigation 3 lightbox overlay (`RaftOverlaySceneStrategy`) over the live multi-pane workspace: underlying panes stay mounted and preserve state behind a dark scrim while Back, Escape, Close, or scrim tap dismisses only the lightbox. Embedded wide panes on iPad are also isolated from the outer native navigation bar, while narrow phone screens keep full-window presentation and native back-swipe unchanged.

## ja

ワイド画面でのファイル・添付プレビュー（`compose_file_preview`）が Navigation 3 オーバーレイシーン（`RaftOverlaySceneStrategy`）によるライトボックス表示になり、背面のマルチペイン作業画面と状態を維持したまま戻る・Esc・閉じる・背景タップでプレビューのみを閉じられるようになりました。iPad ワイドペインと外側ネイティブナビゲーションバーの分離も行い、狭幅スマートフォンでは従来の全画面表示とスワイプ戻りを維持します。
