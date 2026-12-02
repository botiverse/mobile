---
type: improved
area: ui
platforms: [android, ios]
pull_request: 6312
rollout: full
---

## zh-CN
- 在 iPhone 上，开关拨动时会轻轻震一下，和系统开关一样；Android 上的开关保持安静，勾选框和单选框两边都不震。
- 在动态列表里滑动一行，越过松手就会生效的位置时轻震一下；在那个位置附近来回晃动不再连续震。
- Android 上下拉刷新时，拉过刷新点的那一下会轻震一次（iPhone 上本来就有）；拉回去再拉过去会再震一次。
- 分档较少的滑块在跳到下一档时会轻震；档位很细、像连续拖动的滑块（例如分享图片宽度）保持安静。
- 系统里关闭了触感反馈的话，以上都不会震。

## en
- On iPhone, switches now give a light tap as they flip, like the system's own; switches on Android stay quiet, and checkboxes and radio buttons stay quiet on both.
- Swiping a row in Activity gives one light tap as it passes the point where letting go acts; moving back and forth around that point no longer taps again and again.
- On Android, pulling to refresh now gives one light tap as the pull passes the point where it refreshes, as it already did on iPhone; pulling back and past it again taps again.
- Sliders with a few steps give a light tap as they move to the next step; sliders with very fine steps that feel continuous (such as the share image width) stay quiet.
- None of this happens when touch feedback is off in the system settings.

## ja
- iPhone では、スイッチを切り替えるとシステムのスイッチと同じように軽く振動します。Android のスイッチは振動せず、チェックボックスとラジオボタンはどちらでも振動しません。
- アクティビティで行をスワイプすると、指を離せば実行される位置を越えたときに一度だけ軽く振動します。その位置の近くで行き来しても、何度も振動しなくなりました。
- Android でも、引っ張って更新するときに更新される位置を越えると一度だけ軽く振動するようになりました（iPhone では以前から振動していました）。戻してからもう一度越えると、再び振動します。
- 段階の少ないスライダーは次の段階に移るたびに軽く振動します。段階が細かく連続的に動くスライダー（共有画像の幅など）は振動しません。
- システムの設定で触覚フィードバックをオフにしている場合、これらはどれも振動しません。
