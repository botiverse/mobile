---
type: fixed
area: settings
platforms: [ios]
pull_request: 6245
rollout: full
---

## zh-CN
修复在 iOS（尤其是 iPad）上主题设为「跟随系统」且系统为浅色模式时，从其他应用切回 Raft 的约一秒内界面先显示深色、随后才变回浅色的问题。现在从第一帧起就与系统外观一致，深色模式下也不会出现白色闪烁。

## en
Fixed an issue on iOS, especially iPad, where with the theme set to System and the device in light mode, switching back to Raft from another app showed a dark screen for about a second before it turned light. Raft now matches the system appearance from the first frame, and still does not flash white in dark mode.

## ja
iOS（特に iPad）でテーマを「システムに合わせる」にし、端末がライトモードのとき、ほかのアプリから Raft に戻ると約 1 秒間ダーク表示になってからライトに切り替わる問題を修正しました。最初のフレームからシステムの外観に合わせて表示され、ダークモードで白く点滅することもありません。
