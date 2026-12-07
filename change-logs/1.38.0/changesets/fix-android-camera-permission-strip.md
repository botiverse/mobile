---
type: fixed
area: messaging
platforms: [android]
rollout: full
---

## zh-CN
- 修复 Android 端在未手动授予相机权限时点击「拍照上传」直接报错（无法拉起系统相机）的问题：移除 LiveKit 依赖合并进清单但音频通话未使用的 `android.permission.CAMERA` 声明，使系统相机拍照恢复免权限拉起，并为附件选择器启动失败补充诊断日志。

## en
- Fixed Android photo capture ("Take photo") failing immediately with a generic attachment upload error when the Camera permission had not been manually granted: stripped the unused `android.permission.CAMERA` permission merged from the LiveKit AAR so `ActivityResultContracts.TakePicture` can launch the system camera without a runtime camera grant, and added diagnostic logging for picker launch failures.

## ja
- Android でカメラ権限を手動付与していない場合に「写真を撮る」でシステムカメラを起動できずエラーになる不具合を修正しました。LiveKit 依存ライブラリから混入していた未使用の `android.permission.CAMERA` 宣言をマニフェストから除外して権限不要で撮影できるようにし、ピッカー起動失敗時の診断ログを追加しました。
