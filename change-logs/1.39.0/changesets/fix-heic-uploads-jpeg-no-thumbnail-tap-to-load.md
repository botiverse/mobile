---
type: fixed
area: thread
platforms: [android, ios]
rollout: full
---

## zh-CN
- HEIC / HEIF 照片现在无论从哪里发送（从其他 App 分享到 Raft、从“文件”选择、拖入，或勾选“原图”发送）都会先转成 JPEG 再上传：保持照片原尺寸（最长边最多 4096 像素）、方向正确且不含位置信息，因此会生成缩略图，网页端也能正常显示。
- 消息中没有缩略图的大图（超过 2 MB）不再自动下载原图，改为显示带文件名和大小的图片卡片，点击后再加载。

## en
- HEIC / HEIF photos are now converted to JPEG before upload wherever they are sent from (shared into Raft from another app, picked from Files, dropped in, or sent with "Original image"): the photo keeps its size (up to 4096 px on the long edge), its orientation, and drops location data, so it gets a thumbnail and shows on the web.
- In messages, a large image (over 2 MB) with no thumbnail no longer downloads its original automatically; it shows as an image tile with its name and size and loads when tapped.

## ja
- HEIC / HEIF の写真は、どこから送信しても（他のアプリから Raft に共有、「ファイル」から選択、ドラッグ＆ドロップ、「元の画像」で送信）アップロード前に JPEG に変換されるようになりました。写真のサイズ（長辺最大 4096 px）と向きを保ち、位置情報は含まれないため、サムネイルが生成され Web でも表示されます。
- メッセージ内でサムネイルのない大きな画像（2 MB 超）は元画像を自動でダウンロードせず、ファイル名とサイズを表示した画像タイルとして表示し、タップすると読み込みます。
