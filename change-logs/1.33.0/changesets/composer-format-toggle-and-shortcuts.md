---
type: improved
area: composer
platforms: [android, ios, desktop]
pull_request: 6235
rollout: full
---

## zh-CN

升级消息输入框的格式工具栏与硬件键盘快捷键：加粗、斜体、删除线、行内代码与链接均支持再次点击取消格式（按消息实际渲染语法识别，支持局部取消、相邻合并及光标在边界进出），格式栏按钮会在光标或选区处于对应格式内时高亮显示按下状态，并在展开与收起状态下均支持 `⌘B` / `⌘I` / `⌘⇧X` / `⌘E` / `⌘⇧U`（非 Apple 设备为 `Ctrl` 组合）快捷键及快捷键面板展示。

## en

Upgraded the composer format bar and hardware keyboard shortcuts: Bold, Italic, Strikethrough, Code, and Link now toggle formats off as well as on (matching rendered Markdown spans, supporting partial-span removal, touching-span merges, and caret step-in/out), show a pressed state on the format bar when active, and respond to `⌘B` / `⌘I` / `⌘⇧X` / `⌘E` / `⌘⇧U` (`Ctrl` equivalents on non-Apple platforms) in both collapsed and expanded states as well as in the Keyboard shortcuts dialog.
