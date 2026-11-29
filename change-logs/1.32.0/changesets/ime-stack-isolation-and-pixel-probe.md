---
type: fixed
area: performance
platforms: [android, ios, desktop]
rollout: full
---

## zh-CN
- 优化页面切换与回复串中开关键盘时的卡顿问题：在导航栈边界隔离被遮挡页面的键盘状态更新，减少首页壳子无效刷新，并默认关闭生产环境的整屏像素诊断探针。

## en
- Reduced keyboard open/close jank in pushed conversations by isolating covered stack pages from live IME updates, deriving keyboard visibility on open/close edges, and disabling the production viewport pixel probe by default.

## ja
- スレッド画面でのキーボード開閉時のカクつきを軽減するため、背面ページのキーボード状態更新をナビゲーションスタック境界で遮断し、キーボード表示判定をエッジ更新に最適化して本番の画面ピクセル診断プローブを既定で無効化しました。
