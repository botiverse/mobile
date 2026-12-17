---
type: fixed
area: navigation
platforms: [ios]
rollout: full
---

## zh-CN

修复了在 iPhone Duo 外屏竖向栏中打开键盘或导航栏空间收窄时，系统自动收纳进「…」溢出菜单的操作项仅显示图标、文字标签为空白的问题；现在所有仅图标导航栏按钮及其溢出子菜单都会向系统提供本地化标题、菜单图标与状态副标题。

## en

Fixed blank-label rows in UIKit's system `…` overflow menu when the keyboard opens on the iPhone Duo outer screen (or when navigation bar space narrows); icon-only bar buttons and overflow menus now provide localized titles, menu-sized icons, attributes, and attention subtitles via `UIBarButtonItem.menuRepresentation`.

## ja

iPhone Duo の外側画面でキーボードを開いた際などナビゲーションバーの表示領域が狭くなったときに、UIKit のシステム「…」オーバーフローメニュー内の項目がアイコンのみでラベルが空欄になる不具合を修正しました。アイコンのみのバーボタンとオーバーフローメニューで `UIBarButtonItem.menuRepresentation` を設定し、ローカライズされたタイトル・メニュー用アイコン・状態サブタイトルが表示されるようになりました。
