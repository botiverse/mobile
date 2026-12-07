---
type: improved
area: messaging
platforms: [android, ios]
rollout: full
---

## zh-CN
- 移除移动端智能体语音通话及 LiveKit 原生音频 SDK 依赖，显著减小安装包体积；保留语音输入转文字（Voice Dictation）及麦克风能力不受影响。
- 加固 Android 拍照上传附件：在清单 `<queries>` 中声明 `ACTION_IMAGE_CAPTURE` 查询、为 `TakePicture` 显式附加 `ClipData` 与 URI 读写授权标记，并在启动失败时补充无个人信息的诊断信息（处理器数量、权限状态与脱敏错误信息）。

## en
- Removed mobile Agent Voice calls and the native LiveKit audio SDK dependency on Android and iOS, reducing app binary size while keeping speech-to-text voice dictation fully intact.
- Hardened Android photo attachment capture by declaring an `ACTION_IMAGE_CAPTURE` `<queries>` entry, attaching explicit `ClipData` and read/write URI grant flags to `TakePicture` intents, and enriching failure diagnostics with non-PII handler count, permission status, and sanitized error details.

## ja
- Android / iOS のエージェント音声通話機能および LiveKit ネイティブ音声 SDK 依存を削除し、アプリ容量を削減しました（音声入力によるテキスト変換機能はそのまま維持されます）。
- Android の写真撮影アップロードを強化しました。マニフェストの `<queries>` に `ACTION_IMAGE_CAPTURE` を追加し、`TakePicture` インテントに `ClipData` と URI 読み書き権限フラグを明示付与するとともに、起動失敗時の非 PII 診断ログを拡充しました。
