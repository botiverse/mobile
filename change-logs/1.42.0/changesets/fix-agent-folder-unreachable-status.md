---
type: fixed
area: agents
platforms: [android, ios, desktop]
rollout: full
---

## zh-CN

当 Agent 因目录不可访问（如失效的符号链接、未挂载磁盘或权限问题）无法启动并暂停自动唤醒时，状态现在会明确显示「无法访问目录」与对应排查说明，不再误提示为找不到运行时，并在修复目录后可直接手动重试恢复。

## en

When an agent fails to start because its folder on the computer is unreachable (such as a broken symlink, unmounted drive, or folder permissions), its status now shows "Folder unreachable" with dedicated paused-wake guidance instead of a missing-runtime error, and lets you retry once the folder is reachable.

## ja

エージェントのフォルダーにアクセスできないこと（リンク切れ、未マウントのドライブ、権限など）が原因で起動に失敗し自動起動が一時停止された際、ランタイム未検出の誤った案内ではなく「フォルダーにアクセスできません」と専用の案内が表示されるようになり、フォルダーを復旧したあと手動で再試行して再開できるようになりました。
