---
type: fixed
area: settings
platforms: [android]
rollout: full
pull_request: 6292
---

## zh-CN
- 修复 Android 应用内增量更新在准备安装包期间切离「检查更新」页面时，中断更新流程并在安装器弹出后误记一次更新失败的问题。

## en
- Fixed an Android in-app delta update issue where leaving the Check for updates screen while an update was being prepared interrupted installation and logged a false failure when the installer opened.

## ja
- Android のアプリ内差分アップデートで、更新の準備中にアップデート画面から離れた際にインストール処理が中断され、インストーラー起動後に誤って更新失敗が記録される問題を修正しました。
