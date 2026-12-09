---
type: fixed
area: browser
platforms: [android, ios, desktop]
rollout: full
---

## zh-CN
- 修复应用内浏览器中连续两次使用 Raft 登录（例如在 Stamp 登录后立即触发二次认证）在 10 秒内被误判为冷却期拦截的问题：成功批准登录不再触发 10 秒冷却锁定；静默跳过授权成功后仅在 10 秒内回退为展示原生确认弹窗（含 1 秒防误触保护），防止循环静默授权的同时允许合法连续认证顺利完成。

## en
- Fixed consecutive "Log in with Raft" flows in the in-app browser (such as signing in to Stamp and immediately re-authenticating for an approval step) being blocked by the 10-second cooldown: approved sign-ins no longer arm the lockout, while silent consent-skip arms a separate 10-second quiet window that falls back to the native sign-in sheet (with its 1-second tapjacking guard) to prevent silent-skip loops without blocking multi-step sign-ins.

## ja
- アプリ内ブラウザで「Raft でログイン」を 10 秒以内に連続実行した際（Stamp ログイン直後の再認証など）にクールダウンで誤ってブロックされる不具合を修正しました。承認完了時には 10 秒ロックを設定せず、確認スキップ成功後は 10 秒間のみネイティブ確認シート（1 秒の誤操作防止ガード付き）へフォールバックすることで、無限スキップを防ぎつつ連続認証を完了できるようにしました。
