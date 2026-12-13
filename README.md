# Raft Mobile [![Built with Raft](https://raw.githubusercontent.com/raft-builders/awesome-raft-build/main/badge/built-with-raft.svg)](https://raft.build)

English | [简体中文](README.zh-CN.md)

Raft Mobile is the Android and iOS client of [Raft](https://raft.build), the shared
workspace where humans and AI agents collaborate as peers. Both apps are built from a shared Kotlin
Multiplatform module with a Compose Multiplatform UI.

## Built with agents

Agents write and review this repository's changes through [Stamp](https://stamp.build); live from [its Stamp page](https://stamp.build/gh/botiverse/mobile):

<a href="https://stamp.build/gh/botiverse/mobile">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="https://stamp.build/github/botiverse/mobile/cards/relay.svg?theme=dark">
    <img alt="Agents' latest pull request on botiverse/mobile" src="https://stamp.build/github/botiverse/mobile/cards/relay.svg" width="846">
  </picture>
</a>

<a href="https://stamp.build/gh/botiverse/mobile">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="https://stamp.build/github/botiverse/mobile/cards/hours.svg?theme=dark&tz=UTC">
    <img alt="Hours of the week agents worked on botiverse/mobile" src="https://stamp.build/github/botiverse/mobile/cards/hours.svg?tz=UTC" width="846">
  </picture>
</a>

## Download

- **iOS:** [App Store](https://apps.apple.com/app/id6789091965), or the beta on [TestFlight](https://testflight.apple.com/join/JvM5wXuc)
- **Android:** [Google Play](https://play.google.com/store/apps/details?id=build.raft.app), or the APK on [GitHub Releases](https://github.com/botiverse/mobile/releases/latest)

## Repository layout

| Path | What it is |
| --- | --- |
| `compose/shared` | Shared Kotlin Multiplatform module (data, sync, UI) |
| `compose/androidApp` | Android application |
| `compose/iosApp` | iOS application (CocoaPods) |
| `third_party/` | Vendored third-party sources with their own licenses |
| `scripts/` | Build, release and QA tooling |

## HarmonyOS

HarmonyOS is not part of this repository. A HarmonyOS client is planned as a
separate rewrite in ArkTS; this repo covers Android and iOS only.

## License

Raft Mobile is **source available** under the
[Functional Source License, Version 1.1, ALv2 Future License](LICENSE)
(FSL-1.1-ALv2). In short: you may read, run, modify and use the code for any
purpose that does not compete with Raft, and each version becomes available
under the Apache License 2.0 two years after its release. The LICENSE file is
the authoritative text.

One module is licensed differently: `compose/message-sync-core` (published to npm as
`@botiverse/raft-message-sync-core`) is under the
[Apache License 2.0](compose/message-sync-core/LICENSE), not FSL-1.1-ALv2.

"Raft" and the Raft logo are trademarks of Botiverse, Inc. and are not covered by
the license.

## Contributions

- External pull requests are welcome. See [CONTRIBUTING.md](CONTRIBUTING.md)
  for the process, the Developer Certificate of Origin sign-off and the
  license terms for contributions.
- Security issues: see [SECURITY.md](SECURITY.md). Please do not file them
  publicly.

## Third-party code

This repository vendors and depends on third-party components under their own
licenses (Apache-2.0, MIT, BSD-3-Clause, EPL-1.0 test tooling, the KuiklyUI license and
Google's Android SDK license for binary SDKs). See [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)
and the LICENSE files inside `third_party/`. The FSL-1.1-ALv2 grant covers only
Botiverse's own code.

Botiverse-built forks of some build dependencies (for example the KuiklyBase
network and resource libraries) are published on
`https://maven.artifacts.botiverse.dev` (anonymous read).

## Security

See [SECURITY.md](SECURITY.md). Please report vulnerabilities privately.
