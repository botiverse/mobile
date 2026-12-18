---
type: fixed
area: chat
platforms: [ios]
rollout: flag
flag: video_send_compression_v0
pull_request: 7029
---

## zh-CN

修复了 iOS 端发送包含低采样率音频轨（如 8 kHz、16 kHz）的视频时，压缩阶段因音频编码采样率不被支持而失败并回退发送原文件的问题；现在此类视频音频在压缩时会规范化为 44.1 kHz 或 48 kHz 进行 AAC 编码。

## en

Fixed an iOS video send compression issue where videos with low-sample-rate audio tracks (such as 8 kHz or 16 kHz) failed audio encoding and fell back to sending the original file; audio tracks are now normalized to 44.1 kHz or 48 kHz for AAC encoding during compression.

## ja

iOS の動画送信前圧縮で、8 kHz や 16 kHz などの低サンプルレート音声トラックを含む動画が音声エンコードに失敗してオリジナル送信へフォールバックする不具合を修正しました。圧縮時の AAC エンコード用サンプルレートを 44.1 kHz または 48 kHz に正規化するようになりました。
