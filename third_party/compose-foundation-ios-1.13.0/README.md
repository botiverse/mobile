# compose-foundation-ios 1.13.0-raft.1 (patched Compose Multiplatform Foundation for iOS)

`third_party/` holds patched builds of third-party dependencies that Raft apps ship with while an
upstream fix is not released. Each entry is upstream source at an exact commit, plus the patches in
its directory, built and verified by a manual workflow and published under a `-raft.N` version to
our patched-dependency Maven repository. Nothing here is built by normal CI.

## This entry

| | |
|---|---|
| Upstream | [JetBrains/compose-multiplatform-core](https://github.com/JetBrains/compose-multiplatform-core) tag `v1.13.0` = `81dc27113bb08670ce8db88a70bdb2bff2328c06` (the source of Compose Multiplatform 1.13.0) |
| Rebuilt artifacts | `org.jetbrains.compose.foundation:foundation-iosarm64` and `org.jetbrains.compose.foundation:foundation-iossimulatorarm64`, version `1.13.0-raft.1` |
| Not rebuilt | everything else, including the root `org.jetbrains.compose.foundation:foundation` module and Android `androidx.compose.foundation:foundation-android`: the app keeps the official 1.13.0 (and separate Android patch) for all other artifacts and pins only these two iOS platform artifacts |
| Patches | `0001-cmp-11242-ignore-marked-text-on-inactive-delegate.patch` (upstream PR [#3724](https://github.com/JetBrains/compose-multiplatform-core/pull/3724), commit `eb5e70d2997346311abeb97598df62ece56b21f0`, merged into `release/1.13` as `eda6633a6404d3937c0238cab5cb4bfa985fefed`; applies cleanly to the tag); `0002-cmp-11242-ios-delegate-unit-test.patch` (test-only `iosTest` unit test proving the patched delegate behavior under `:compose:foundation:foundation:iosSimulatorArm64Test`) |
| Workflow | `.github/workflows/compose-foundation-ios-patch.yml` (`workflow_dispatch` only; `publish` input, default `false`) |
| Shared helper scripts | `third_party/compose-ui-1.13.0/reversion_artifact.py`, `third_party/compose-ui-1.13.0/compare_with_official.py`, and `third_party/compose-ui-1.13.0/upload_maven_dir.sh` |
| Repository secrets | `COMPOSE_PATCH_MAVEN_URL`, `COMPOSE_PATCH_MAVEN_USER` (any non-empty name), `COMPOSE_PATCH_MAVEN_TOKEN` (the password); read only by the publish step |

### Why

iOS `1.41.0 (14100001)` upgraded to Compose Multiplatform `1.13.0` and hit production `SIGABRT`
crashes (`ac1039d0`, `62a237bf` on `zh_CN` CJK IME): [CMP-11242](https://youtrack.jetbrains.com/issue/CMP-11242).

When a `BasicTextField` loses focus while CJK IME marked text (composition) is active, UIKit can
still deliver a late `setMarkedText("", ...)` call before the text input view finishes resigning
first responder. In `1.13.0`, `BasicTextFieldInputDelegate.setMarkedText`
(`compose/foundation/foundation/src/iosMain/kotlin/androidx/compose/foundation/text/BasicTextField.ios.kt`)
handles that call on the inactive delegate by calling `setComposition(marked.min, marked.min + 0)`,
which throws `kotlin.IllegalArgumentException: Do not set reversed or empty range: N > N`.

Upstream PR [#3724](https://github.com/JetBrains/compose-multiplatform-core/pull/3724) is the
minimal `release/1.13` backport of `#3569`: it makes `BasicTextFieldInputDelegate` ignore marked
text (`markedTextRange = null`, `setMarkedText(...) = Unit`, `unmarkText() = Unit`) without
changing `TextInputContainer.Delegate`, preserving binary compatibility with `1.13.0`.

### When to remove

Remove this when upstream releases Compose Multiplatform `1.13.1+` or `1.14.0+` (which contains
`eda6633a6404d3937c0238cab5cb4bfa985fefed` / CMP-11242) and the app upgrades to it. Then delete the
app's pin of `foundation-iosarm64` and `foundation-iossimulatorarm64`, delete this directory and
`.github/workflows/compose-foundation-ios-patch.yml`, and stop publishing `1.13.0-raft.N`.

## How the build works

The workflow runs on a hosted macOS arm64 runner, `macos-26` by default (upstream CI uses
`macos-26-xlarge`). It uses JDK 21 (Corretto) and Xcode 26.6 (or Xcode 27.2 on
`instabox-macos-large`). Kotlin is 2.4.20, from upstream's `gradle/libs.versions.toml`. That
matches the `compiler_version=2.4.20` (`abi_version=2.4.0`, `metadata_version=2.2.0`) in the
official `foundation-iosarm64-1.13.0.klib`. Gradle 9.5.0 comes from the upstream wrapper.

1. The workflow fetches the tag with `--depth 1`, checks the commit SHA, checks that Kotlin is
   2.4.20, and runs `git apply` on every `*.patch` here, in name order.
2. It runs the unit test:
   `./gradlew :compose:foundation:foundation:iosSimulatorArm64Test --tests androidx.compose.foundation.text.BasicTextFieldInputDelegateMarkedTextTest -Pjetbrains.publication.version.COMPOSE=1.13.0`.
   Then it checks the JUnit XML: no failures, and both CMP-11242 regression cases ran.
   (Upstream PR #3724 also adds `BasicTextFieldMarkedTextTest.kt` under
   `compose/ui/ui/src/uikitInstrumentedTest`, which requires a UIKit simulator instrumented harness;
   the `iosTest` unit test exercises the exact `BasicTextFieldInputDelegate` directly in
   `iosSimulatorArm64Test` without touching production code or ABI.)
3. It builds and publishes to the local repository:
   `./gradlew :compose:foundation:foundation:publishIosArm64PublicationToMavenRepository :compose:foundation:foundation:publishIosSimulatorArm64PublicationToMavenRepository -Pjetbrains.publication.version.COMPOSE=1.13.0`.
   - `MavenRepository` is the repository that upstream's buildSrc adds (`MavenUploadHelper`). It
     writes to `upstream/out/repository`.
   - `jetbrains.publication.version.COMPOSE` sets the version of every compose project to `1.13.0`
     so the generated `.pom` and `.module` reference official `1.13.0` project dependencies.
4. `third_party/compose-ui-1.13.0/reversion_artifact.py` copies the two artifacts to the staging
   directory as `1.13.0-raft.1`. It changes only file names, the `.pom`'s own `<version>`, and the
   file URLs in the `.module`, then regenerates checksums.
5. Verification, run before anything is uploaded:
   - `third_party/compose-ui-1.13.0/compare_with_official.py` downloads the official `1.13.0`
     `.module`, `.pom` and `.klib` from Maven Central and requires identical values for: variants,
     attributes, dependencies, constraints, POM dependencies and dependencyManagement, and klib
     manifest fields (`compiler_version`, `abi_version`, `metadata_version`, `unique_name`,
     targets, `depends`).
   - `klib dump-abi` from the Kotlin/Native 2.4.20 distribution must give the same public ABI as
     the official klib.
6. The staged Maven tree is uploaded as the workflow artifact
   `compose-foundation-ios-1.13.0-raft.1-maven`. This happens on every run.
7. The upload runs only if `publish` is `true`, and only from the default branch:
   `third_party/compose-ui-1.13.0/upload_maven_dir.sh` uploads the staged tree with HTTP PUT. It
   refuses to overwrite a version that already exists, so the next build must use `-raft.2`.
   - The credentials go to that one step's `env:`, then into a 0600 netrc file that is deleted
     when the step ends.
   - Credentials never go on a command line, into `$GITHUB_ENV` or into `$GITHUB_OUTPUT`.

To make a new revision, add or change patches here and bump `PATCHED_VERSION` in the workflow.
