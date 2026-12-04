---
type: improved
area: resilience
platforms: [android, ios, desktop]
rollout: full
pull_request: 6415
---

## zh-CN
- 新增服务端主库短暂不可用（`503 primary_unavailable`）时的优雅降级与自动恢复能力：只读请求按 `Retry-After` 与随机抖动有限重试（`replica_conflict` 静默重试一次且不弹出故障横幅），写入请求不盲目重试并保留输入框内容，不触发登录过期或自动退出；应用顶部展示统一的恢复提示横幅，并通过单一轻量探测在恢复后自动清除；退出登录遇到主库不可用时会立即清除本机登录态并回到登录页，同时在内存中有限重试服务端退出确认。

## en
- Added graceful degradation and automatic recovery for temporary primary database unavailability (`503 primary_unavailable`): safe read requests retry with bounded `Retry-After` + jitter (with single silent retry and no banner for `replica_conflict`), writes are never blindly retried and composer input is preserved, sessions are never refreshed or logged out due to 503s, a global app-level notice banner clears automatically via a single lightweight recovery probe that pauses in the background, and Settings › Log out clears the local session immediately while retrying server sign-out confirmation in memory.

## ja
- プライマリデータベースの一時的な利用不可（`503 primary_unavailable`）に対するグレースフルデグラデーションと自動復旧を追加しました。安全な読み取りは `Retry-After` とジッター付きで上限付き再試行し（`replica_conflict` はバナーを表示せず1回のみサイレント再試行）、書き込みは盲目的に再試行せず入力内容を保持し、503 による認証期限切れや自動ログアウトを行いません。アプリ全体で復旧バナーと単一の軽量プローブによる自動クリアを行い、設定のログアウト時はローカルセッションを即時クリアしつつメモリ内でサーバー確認を再試行します。
