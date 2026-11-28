---
area: account
surface: [android, ios, desktop]
user_facing: true
pull_request: 6103
---

- Added the `human_avatar_builder_v0` human pixel avatar builder in Settings › Account and your own profile (behind the server feature flag; existing `pixel-human:v1:...` avatars continue to render unconditionally).
- Tap your avatar to open the avatar edit menu ("Upload a photo" / "Build an avatar"), preview your 99dp pixel avatar live, shuffle combinations, customize Background, Skin, Hair (style & color swatches), Expression, and Accessories (head & face), and save via `PUT /api/auth/me/avatar-recipe`.
