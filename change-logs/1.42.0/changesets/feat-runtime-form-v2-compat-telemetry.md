---
type: feat
---

Record a deduplicated client trace event (`mobile.runtime_form.legacy_v2_hit`) whenever a server responds with a legacy `protocolVersion == 2` runtime form so we can measure real-world hits before deleting `RuntimeFormV2LegacyCompat.kt`.
