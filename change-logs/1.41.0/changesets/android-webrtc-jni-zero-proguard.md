---
platforms: [android]
category: fixed
featureFlag: codex_realtime_voice_v0
rollout: partial
---

## zh-CN

修复了 Android 正式发布包在发起 Agent 实时语音通话时立即闪退的问题（补齐 WebRTC M150 原生库 `JNI_OnLoad` 依赖的 `org.jni_zero` 混淆保活规则）。

## en

Fixed an immediate crash when starting an Agent voice call on minified Android release builds by keeping the WebRTC M150 `org.jni_zero` JNI package in R8 rules.

## ja

難読化された Android リリースビルドでエージェント音声通話を開始した直後にクラッシュする問題を修正しました（WebRTC M150 の `org.jni_zero` パッケージを R8 保持ルールに追加）。
