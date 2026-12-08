---
type: fix
---
Fix inline task-ref chip backgrounds, status dots, and link hit targets shifting right on iOS and Compose Desktop when an inline LaTeX formula or inline Markdown image precedes them in the same paragraph, by collapsing resolved multi-character `InlineTextContent` placeholders to single `\uFFFC` characters before Skia layout while preserving fallback text and accessibility semantics.
