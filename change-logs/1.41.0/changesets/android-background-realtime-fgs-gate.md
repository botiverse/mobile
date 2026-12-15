---
type: fixed
area: stability
platforms: [android]
rollout: full
---

## zh-CN

优化了 Android 在后台时的实时连接与功耗表现：在支持 Google 推送（FCM）且未启用前台常驻连接服务的设备上，切换离开应用后实时连接会短暂保持 60 秒（方便切出查看验证码或复制链接后无缝返回），超过 60 秒仍在后台时会自动断开连接并在返回应用时立即恢复同步；同时在已有推送服务的 Android 设备上隐藏了不再起作用的旧版“在后台保持连接”开关，无 Google 服务设备与直装版的手动保活选项保持不变。

## en

Reduced Android background battery and CPU usage: on Android devices with Google push notifications (FCM) and no active foreground keep-alive service, the realtime connection now stays open for a 60-second grace period after leaving the app (so quick switches to copy a link or check a 2FA code stay instant) and then disconnects cleanly until you return. The Settings › Notifications screen now also hides the unused non-foreground-service background connection toggle on Google Play Services devices while preserving the no-Play-services and direct-install foreground service options.

## ja

Android のバックグラウンド動作時のバッテリー消費と CPU 負荷を軽減しました。Google プッシュ通知（FCM）が利用できフォアグラウンド常駐サービスが有効でない端末では、アプリを離れてから 60 秒間の猶予期間だけリアルタイム接続を維持し（二段階認証コードの確認やリンクのコピーなど短時間の切り替えでは切断されません）、60 秒経過後もバックグラウンドのままの場合は接続をクリーンに閉じて復帰時に即座に再同期します。また、Google Play 開発者サービス搭載端末の通知設定画面から使われなくなった旧バックグラウンド接続トグルを非表示にし、Play サービス非搭載端末や直接インストール版向けの前景サービス設定はそのまま維持しました。
