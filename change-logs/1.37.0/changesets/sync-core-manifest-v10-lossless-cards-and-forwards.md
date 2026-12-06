---
kind: fix
summary: Upgrade Sync Core message manifest to v10 for lossless Action Card lifecycle fields, lossless Forwarded Bundles, and full member avatars/inline galleries on Forward Bundle Detail
---

- Bump Sync Core `canonicalMessageManifest.v6.json` to Manifest v10 with additive optional keys (zero byte churn for existing facts):
  - Action Cards (`dm:@artin:#195`): persist and project `expiresAt`, `requesterUserId`, `requesterAgentId`, `answererCanClose`, `closedAt`, `closedBy`, `handledBy`, `seatOutcome`, plus `agent-migration`, `external-invites`, `agent-migration-batch`, and `prepared-request` result fields (`targetMachineId`, `addresses`, `batchId`, `state`, `outcome`) across codec, production canary, generation merge, local write applier, and thread projection.
  - Forwarded Bundles (`dm:@artin:#194`): persist and project `author.id`, `attachment.{id, width, height}`, `sourceMessageSeq`, `sourceIsThreadParent`, `attachmentPolicy`, and server-cleared public non-DM source navigation (`publicSourceChannelId`, `publicSourceMessageId`, `publicSourceTaskTitle`) while keeping receiver-private `sourceMessageId`/`provenanceState` out of shared bytes (R27).
- Wire `ThreadForwardBundleScreen` with unified `memberAvatarResolver`, `memberAppBotResolver`, `memberModelLabelResolver`, `LocalThreadInlineImageFallbackHost` (batch signed-URL gallery), `onOpenAttachment`, and Sync Core direct read (`readStoredForwardBundle`) before REST fallback.
