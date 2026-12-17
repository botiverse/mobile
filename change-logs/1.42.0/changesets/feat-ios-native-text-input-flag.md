---
type: added
area: composer
platforms: [ios]
rollout: flag
---

## zh-CN

在 iOS/iPadOS 接入默认关闭的特性开关 `mobile_ios_native_text_input_v0`（支持在诊断页本地 ForceOn/ForceOff），开启后为输入框启用 Compose Multiplatform 原生文本输入（`usingNativeTextInput(true)`），用于验证与灰度支持 iPad Apple Pencil 随手写（Scribble）；关闭时输入行为保持完全不变。

## en

Added the default-OFF `mobile_ios_native_text_input_v0` feature flag (with process-local Diagnostics ForceOn/ForceOff override) on iOS/iPadOS to opt text fields into Compose Multiplatform's native text input (`usingNativeTextInput(true)`) for iPad Apple Pencil Scribble testing and gradual rollout, with zero behavior change when disabled.

## ja

iOS/iPadOS にデフォルトオフの機能フラグ `mobile_ios_native_text_input_v0`（診断画面のローカル ForceOn/ForceOff 対応）を追加し、有効時に Compose Multiplatform のネイティブテキスト入力（`usingNativeTextInput(true)`）を使って iPad の Apple Pencil スクリブルを検証・段階展開できるようにしました。オフ時の挙動は従来通りです。
