---
title: Fix Android foreground resume auth prewarm 401s
platform: android
audience: internal
---

Routed Android foreground connection prewarm through `RaftNetworkClient.request("auth/me")` instead of raw `requestRawAbsoluteUrl`, so expired access tokens refresh proactively through the shared single-flight coordinator before calling `/api/auth/me`.
