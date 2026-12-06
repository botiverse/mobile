---
type: improved
area: performance
platforms: [android, ios]
rollout: full
---

## zh-CN

- 显著减少打开成员详情与进入会话转场时的首帧卡顿：将离线缓存读写与会话卡片预热完全移至后台处理，并在转场动画结束后再启动成员详情的后台刷新与较长的「创建的 Agent」和技能列表渲染，避免转场期间主线程阻塞。

## en

- Significantly reduced first-frame stutter when opening member profiles and entering conversations by keeping offline cache reads/writes and conversation card prewarming off the UI thread, and deferring background refreshes plus long created-agent and skill lists on member profiles until the slide transition settles.

## ja

- メンバー詳細画面や会話画面を開く際の初回フレームのカクつきを大幅に軽減しました。オフラインキャッシュの読み書きや会話カードの事前準備をバックグラウンド処理に移し、メンバー詳細のバックグラウンド更新および長めの作成済みエージェント・スキル一覧の描画を画面遷移アニメーション完了後に実行するようにしています。
