---
type: fixed
area: thread
platforms: [ios, android]
pull_request: 6808
rollout: full
---

## zh-CN

在 iOS 上通过系统相册选择器添加图片或视频时，不再提前要求授予相册读写权限，即使相册权限为拒绝、受限或仅所选照片也能正常选图；当照片或相机系统权限被拒时，提示会直接说明前往系统设置开启对应权限并提供「去设置」入口，不再误报为附件上传没有权限。

## en

Picking photos or videos on iOS no longer asks for Photo Library read-write permission up front, so choosing media works even when Photos access is denied, restricted, or limited. When Photos or Camera access is denied, the notice now explains which system permission is needed and offers an Open settings action instead of reporting an attachment upload permission error.

## ja

iOS でシステムの写真ピッカーから画像や動画を選ぶ際に写真ライブラリの権限を事前に要求しないようにし、写真へのアクセスが拒否・制限・選択した写真のみの状態でも選べるようになりました。写真やカメラの権限が拒否されている場合は、添付ファイルのアップロード権限エラーではなく、システム設定で該当権限を許可する案内と「設定を開く」ボタンを表示します。
