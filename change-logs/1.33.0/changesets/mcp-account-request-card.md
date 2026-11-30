---
version: 1.33.0
type: feature
---

# Addressed MCP account-request card in chat

Mobile now renders addressed `integration:connect_mcp` cards (`action.addressee`, 24-hour `action.expiresAt`) natively in chat:

- The asked member sees the privacy/revocation line and **Not now** (with 1.5 s Undo) / **Use my account** buttons, with confirm sheet support (agent owner / no-owner notice, single account or multi-account picker, total tool count, and sign-in handoff) and private readback of their own answer (**You gave …** or **Skipped · Don’t ask again**).
- Other channel members see `{agent} wants to use {person}’s {app} account`, neutral **Waiting on {person}** while open, and neutral **Answered** / **Answered by {person}** once settled.
- Expired requests fold as **Expired** (`This request has expired`) past their 24-hour deadline or on HTTP 410, and server refusals branch by HTTP status (410 / 404 / 409).
