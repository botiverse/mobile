---
type: internal
---

Weekly batched feature-flag cleanup for 1.48.0: remove dead `agent_context_view_v0` / `AgentContextView*` UI, API, grants, tests, and unused strings; remove `video_playback_copy_v0` / `ATTACHMENT_URL_VARIANT_PLAYBACK` attachment URL variant plumbing so video playback resolves direct attachment URLs; remove `claude_limit_reset_v2` and Claude in-card limit reset code/strings while keeping the `claude.ai` external usage link and Codex limit resets intact; remove the graduated `agent_runtime_oar_devin` flag gate; and remove the graduated `task_handback_answers_v0` flag gate so task hand-back answers stay unconditionally enabled.
