---
type: fixed
area: thread
platforms: [ios]
rollout: full
---

## zh-CN
- 修复 iOS 端选择或查看 `.heic` / `.heif` 等系统格式图片时发送前预览与图片加载显示空白占位的问题，通过系统 ImageIO 原生解码并按展示尺寸下采样渲染。

## en
- Fixed iOS pre-send image previews and image views showing a blank placeholder for `.heic` / `.heif` (and AVIF/TIFF) photos by decoding them natively through Apple ImageIO with orientation correction and display-size downsampling.

## ja
- iOS で `.heic` / `.heif` などの画像を選択・表示した際に送信前プレビューや画像表示が空白のプレースホルダーになる問題を修正し、Apple ImageIO によるネイティブデコードと表示サイズに応じたダウンサンプリングに対応しました。
