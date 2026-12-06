---
type: improved
area: media
platforms: [android, ios]
rollout: full
---

## zh-CN
- 支持签名缩略图能力头（`X-Raft-Media-Capabilities: signed_thumbnails_v1`），按附件 ID 稳定缓存缩略图与光栅预览字节，并在签名过期（403）或直传异步缩略图就绪时自动单次批量续签，覆盖消息列表、文件标签页与灯箱预览。

## en
- Advertise `X-Raft-Media-Capabilities: signed_thumbnails_v1`, cache attachment thumbnail and raster preview bytes stably by attachment ID across signed URL rotations, and automatically refresh expired signed thumbnails or newly ready direct-upload thumbnails once in a single batch across messages, Files tab, and Lightbox.

## ja
- `X-Raft-Media-Capabilities: signed_thumbnails_v1` に対応し、添付ファイル ID 単位でサムネイル・ラスタープレビューを安定キャッシュするとともに、署名期限切れ（403）やダイレクトアップロード後のサムネイル生成完了時にメッセージ一覧・ファイルタブ・ライトボックスで自動的に 1 回バッチ再取得するようになりました。
