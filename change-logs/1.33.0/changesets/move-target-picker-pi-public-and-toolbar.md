---
type: improved
area: agents
platforms: [android, ios, desktop]
pull_request: 6230
rollout: full
---

## zh-CN

优化迁移 Agent 时的目标电脑列表：将 `Pi` 运行时筛选项去重合并为单项并按每台电脑只计一次；公共电脑统一显示「公共（无所有者）」而不再回退展示创建者；运行时筛选按钮在多选超过 2 项时以「+N」折叠并在辅助描述中完整列出全部已选运行时，窄屏下排序与筛选按钮自动换行以为搜索框保留充足输入空间。

## en

Improved the Move Agent target computer picker: deduplicated Pi runtime entries into a single filter option counted once per computer, labeled Public Computers as "Public (no owner)" instead of falling back to creator, capped the runtime filter trigger to two marks plus a "+N" overflow while listing every selected runtime in its accessible name, and wrapped toolbar controls onto a second line on narrow screens so the search field keeps enough room.
