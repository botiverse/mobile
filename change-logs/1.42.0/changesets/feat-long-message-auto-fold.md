---
type: added
area: chat
platforms: [android, ios, desktop]
pull_request: 6978
rollout: full
---

## zh-CN

在「设置 › 外观」中新增本设备「折叠长消息」开关（默认关闭）：开启后，超过一屏的消息与长代码块会自动折叠并支持「展开全文」「显示全部 N 行」及滚动时的底部「收起」栏。各频道与私信的「提前折叠消息」（约 15 行折叠）独立生效，不受外观开关影响；同时优化了折叠消息和代码块的底部渐隐绘制，不再为整段折叠正文分配离屏图层。

## en

Made "Fold long messages" a per-device Appearance setting (default off) for folding messages taller than a screen and long code blocks with "Show all N lines" toggles and a bottom-pinned Collapse bar, decoupled the per-channel "Fold messages sooner" (~15-line) option so it works independently, and eliminated full-height offscreen layer allocations when drawing collapsed message and code-block bottom fades.

## ja

「設定 › 外観」に端末ごとの「長いメッセージを折りたたむ」設定（デフォルトはオフ）を用意し、1画面を超えるメッセージや長いコードブロックの折りたたみ、「全 N 行を表示」トグル、展開中の下部「折りたたむ」バーを切り替えられるようにしました。チャンネルや会話ごとの「メッセージを早めに折りたたむ」（約15行）は外観設定とは独立して動作し、折りたたみ時の下部フェード描画でも全高オフスクリーンレイヤーの確保をなくして描画性能を改善しました。
