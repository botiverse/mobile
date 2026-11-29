---
type: fixed
area: settings
platforms: [android, ios, desktop]
rollout: full
---

## zh-CN
修复了「设置 › 反馈」工单详情中点击非图片附件（例如电脑诊断 `.zip` 压缩包）无响应的问题：非图片附件现按文件类型显示对应图标与下载提示，点击后通过已鉴权的反馈附件接口下载并调用系统保存/分享流程（Android 保存至下载目录并提供打开按钮、iOS 调起存储到「文件」与分享菜单、桌面端弹出保存对话框），同时保留图片附件直接打开图片预览器的原有行为，并在下载或导出失败时给出明确错误反馈。

## en
Fixed feedback ticket detail attachments so non-image files (such as Computer diagnostics `.zip` archives) are clickable and download/save/share instead of being silently rejected by the image viewer: non-image attachments now display the matching file type icon, size, and download cue, fetch bytes through the authenticated feedback proxy with loading/error feedback, and hand off to the platform save/export flow (Android Downloads with Open action toast, iOS Files export + Share, Desktop Save panel), while image attachments continue opening in the image viewer.

## ja
「設定 › フィードバック」のチケット詳細で、画像以外の添付ファイル（コンピューター診断 `.zip` アーカイブなど）をタップしても無反応になる問題を修正しました。画像以外の添付ファイルにはファイル種別に応じたアイコンとダウンロード表示を付け、認証済みプロキシ経由で取得してプラットフォームの保存・共有フロー（Android のダウンロード保存と開くトースト、iOS の「ファイル」保存・共有、デスクトップの保存ダイアログ）へ引き渡します。画像添付ファイルは引き続き画像プレビューで開きます。
