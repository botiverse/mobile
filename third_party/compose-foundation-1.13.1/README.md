# compose-foundation 1.13.1-raft.1 (patched androidx Compose Foundation for Android)

`third_party/` holds patched builds of third-party dependencies that Raft apps ship with while an
upstream fix is not released. Each entry starts from an exact upstream release, applies the changes
in its directory, is built and verified by a manual workflow, and is published under a `-raft.N`
version to our patched-dependency Maven repository. Nothing here is built by normal CI.

## This entry

| | |
|---|---|
| Upstream | `androidx.compose.foundation:foundation-android:1.13.1`, the official release on [Google Maven](https://dl.google.com/dl/android/maven2/androidx/compose/foundation/foundation-android/1.13.1/). The app gets it through Compose Multiplatform 1.13.0 + `androidx.compose:compose-bom:2026.12.00`: `org.jetbrains.compose.foundation:foundation-android:1.13.0` depends on `androidx.compose.foundation:foundation:1.13.0`, which the BOM aligns to `1.13.1`, whose Android variant is this artifact |
| Patched artifact | `androidx.compose.foundation:foundation-android:1.13.1-raft.1` |
| Not patched | everything else, including the root `androidx.compose.foundation:foundation` module and all `org.jetbrains.compose.*` modules |
| Patch | `RaftAttachGuardPatch.java`: four entry guards written into the official `classes.jar` with ASM 9.11.1. A bytecode patch, not a rebuild (see [How the build works](#how-the-build-works)) |
| Workflow | `.github/workflows/compose-foundation-patch.yml` (`workflow_dispatch` only; `publish` input, default `false`) |
| Repository secrets | the same as [compose-ui-1.13.0](../compose-ui-1.13.0/README.md): `COMPOSE_PATCH_MAVEN_URL`, `COMPOSE_PATCH_MAVEN_USER`, `COMPOSE_PATCH_MAVEN_TOKEN`; read only by the publish step |
| App pin | Android only: `raft.composeFoundationPatch.*` in `compose/gradle.properties`, the `RaftArtifactsComposeFoundationPatch` repository in `compose/settings.gradle.kts`, the version rule and `verifyComposeFoundationPatch` in `compose/build.gradle.kts` (see [The app pin](#the-app-pin)) |

The official files, pinned in the workflow. Google Maven's `.sha256` files and the hashes in the
official `.module` have the same values.

| File | SHA-256 |
|---|---|
| `foundation-android-1.13.1.aar` | `e591e63ca950ae6d8caa0134e12bf5be76915d3e50fe1adb58aeb001849e49ee` |
| `foundation-android-1.13.1.pom` | `5425d933be0341581225620dfbd4a582f4b0fe7a8dabd6d412bfc5efc45b3adf` |
| `foundation-android-1.13.1.module` | `97e1a4231158376ba96b5d8c7fac81f49004ab268713f31c92e2f6f7fe5102a6` |
| `foundation-android-1.13.1-sources.jar` | `1e5780b98f0780c3a185b72c4aa5b7c3c86d8521fd006a36b01947b6ee381c73` |
| `foundation-android-1.13.1-samples-sources.jar` | `933b2c90bf2bb3a1895df4d4a95347c4ae70a5d703825c219ead2af0861781b3` |

### Why

Android crashes with `IllegalStateException: Cannot read CompositionLocal because the Modifier node
is not currently attached.` (main f467aed8, task #wg-mobile-sync:#197). The bug is in Compose:
`LayoutNode.attach` (ui 1.13.1) applies a moved node's pending modifier update (`applyModifier`)
before `nodes.markAsAttached()`, so a `ModifierNodeElement.update` can run on a node whose
`isAttached` is still `false`. Navigation 3 moves page content as movable content on every push and
pop. When a node in a lazy list row inside that content changes in the same frame, its update
reaches the moved, detached node. Four foundation nodes then read a CompositionLocal and throw:

- `TextFieldCoreModifierNode` (text fields): `updateNode` calls `startCursorJob()`, which reads
  `LocalCursorBlinkEnabled` the first time the caret shows. This is the crash on main.
- `SelectableTextAnnotatedStringNode` (text in a `SelectionContainer`): `update` calls
  `retrievePinnableContainer()`, which reads `LocalPinnableContainer` (Hands 11b1a052, a975d7ca,
  6cfdfcde). The app worked around it by keeping message text plain on inactive pages (#4390), and
  the 1.22 selection crashes (Hands 21abdfad, c561c66a) came from the same move: c561c66a, "LayoutNode
  should be attached to an owner", from that workaround's own switch of the body in and out of its
  selection container (#4509). With the pin, the message bodies stay selectable on every page and
  both workarounds are gone.
- `TextFieldSizeNode` (`Modifier.textFieldMinSize`, the min size of every `BasicTextField` and
  `TextField` with the default flags): `update(TextStyle)` reads `LocalFontFamilyResolver` whenever
  the field's text style changes (Hands 16c6de8c, build 1.26.0: a Navigation 3 stack move 27 ms after
  tapping a thread reply entry). Added in `-raft.2`.
- `TextFieldSizeConstrainerNode` (`Modifier.textFieldSize`, which replaces `textFieldMinSize` and the
  line-limit modifiers when `ComposeFoundationFlags.isBasicTextFieldSizeOptimizationEnabled` is on;
  it is off by default in 1.12.1 and the app does not turn it on): `update(...)` reads
  `LocalFontFamilyResolver` the same way when the text style changes. Guarded in `-raft.2` so that
  turning the flag on, or a later default, does not bring the crash back.

`ThreadSelectableTextStackMoveUiTest` (`compose/shared/src/androidUnitTest`) reproduced the selection
crash on the official foundation 1.12.1 (a plain `SelectionContainer` in a lazy list row, pushed
over while the row changes on every frame); it runs against the patched AAR now and checks that the
move completes. `ThreadTextFieldStackMoveUiTest` does the same for a text field whose text style
changes in the frame of the push (`BasicTextField(value)` and `BasicTextField(state)`); it threw from
`TextFieldSizeNode.update` on `-raft.1`.

### What the patch changes

One guard at the entry of each of four methods. Nothing else in the AAR changes.

| Method | Guard | Why skipping the body is safe |
|---|---|---|
| `TextFieldCoreModifierNode.startCursorJob()V` | `if (!isAttached) return` | `onAttach()` runs `if (isFocused && showCursor) startCursorJob()`, so a caret start skipped while the node is detached happens when it is attached |
| `SelectableTextAnnotatedStringNode.retrievePinnableContainer()` | `if (!isAttached) return null` | while detached, `update` passes `null` to `SelectionController.updatePinnableContainer`, the value `onDetach()` already set; `onAttach()` reads `LocalPinnableContainer` and sets the container again |
| `TextFieldSizeNode.update(Landroidx/compose/ui/text/TextStyle;)V` | `if (!isAttached) return` | `onDetach()` sets `minSizeState` and `fontResolutionState` to `null`, so the body would also fail at `requireMinSizeState()`. `onAttach()` builds both again from `LocalFontFamilyResolver`, the layout direction and the density; `measure` then computes the min size. The node does not keep the style `update` gets (its `style` is a constructor `val`), so `onAttach()` uses the style the node was created with: what upstream does after any detach and re-attach. Had the body run while detached, the `onAttach()` that follows in the same `LayoutNode.attach` would have replaced its result, so skipping it changes nothing |
| `TextFieldSizeConstrainerNode.update(Landroidx/compose/ui/text/TextStyle;IIZZLandroidx/compose/foundation/text/input/internal/HeightForSingleLineFieldProvider;)V` | `if (!isAttached) { this.textStyle = textStyle; this.minLines = minLines; this.maxLines = maxLines; this.useSingleLineHeightProvider = useSingleLineHeightProvider; this.unboundedWidth = unboundedWidth; this.singleLineHeightProvider = singleLineHeightProvider; return }` | this node keeps its arguments in fields, so a bare `return` would lose a change made in the frame of the move: `onAttach()` would use the old `textStyle` and `measure` the old line limits. The guard stores all six arguments, then skips the rest: `resolveDefaults`, the font resolution (the `LocalFontFamilyResolver` read) and `invalidateMeasurement()`. `onAttach()` resolves `textStyle` against the layout direction, starts the font resolution and sets `dirty`, and the next `measure` recomputes the min/max heights and min width from all six fields, which is what the body would have led to. The `singleLineHeightProvider` is stored even when its height did not change (the body keeps the old provider then); the provider is the field's own remembered state (`TextLayoutState` or `LegacyTextFieldState`), the same object across updates |

`isAttached` is the public final property `Modifier.Node.isAttached` (JVM `public final boolean
isAttached()` on `androidx/compose/ui/Modifier$Node`). Like kotlinc, the guard calls it through the
class itself (`invokevirtual <class>.isAttached:()Z`). Its bytes are what kotlinc emits for
`if (!isAttached) return` at the start of a method; `AbstractScrollableNode.updateDefaultFlingBehavior`
and `LegacyAdaptingPlatformTextInputModifierNode.launchTextInputSession` in the same jar have the
same guard. The `TextFieldSizeConstrainerNode` guard puts `aload_0; <x>load N; putfield` for each
argument between the jump and the `return`; the five field references are already in the class's
constant pool. One case differs from a node that was never detached: a caret shown only for a
drag-and-drop hover (field not focused) is not started by `onAttach()`; it starts with the next
`updateNode`.

### Upstream status

Not reported yet. Google's androidx (`frameworks/support`) takes changes through Gerrit
(android-review.googlesource.com) and bugs in the Compose component of issuetracker.google.com.
JetBrains/compose-multiplatform-core, which Compose Multiplatform builds from, takes pull requests on
GitHub. The root fix is probably the attach order in ui's `LayoutNode.attach`; the guards only
protect the four nodes that crash for us.

- Google issue: TODO
- Gerrit change: TODO
- JetBrains issue or pull request: TODO

### When to remove

Remove this when an androidx release with the fix (in foundation, or in ui's attach order) reaches
the app, through Compose Multiplatform or a direct androidx dependency. Then delete the app pin (the
four `raft.composeFoundationPatch.*` properties, the `RaftArtifactsComposeFoundationPatch` repository,
the rule and `verifyComposeFoundationPatch` in `compose/build.gradle.kts` and the
`:verifyComposeFoundationPatch` calls in test.yml, android-release.yml and android-alpha.yml), delete this directory and
the workflow, and stop publishing `1.13.1-raft.N`. Run `ThreadSelectableTextStackMoveUiTest` and
`ThreadTextFieldStackMoveUiTest` on the new release, without the pin, first.

## How the build works

Unlike `compose-ui-1.13.0`, which rebuilds two klibs from the upstream tag with a source patch, this
entry patches the bytes of the official release. Building androidx foundation from source needs an
AOSP `frameworks/support` checkout with its prebuilts and the release's exact toolchain, and the
result would differ from Google's AAR in every class, so nobody could check that the fix is the only
change. Patching the published AAR keeps every other file and every other class byte-identical to
what Google ships. The whole difference is four short instruction sequences, and `verify_patch.py`
checks exactly that.

The workflow runs on `ubuntu-latest` with JDK 21 (Corretto) and Python 3. It needs no Gradle and no
Android SDK.

1. It downloads the official `.aar`, `.pom`, `.module` and the two sources jars the `.module` lists
   from Google Maven and checks the SHA-256s above. It downloads `org.ow2.asm:asm:9.11.1` from Maven
   Central and checks its pinned SHA-256.
2. `java -cp asm-9.11.1.jar RaftAttachGuardPatch.java <official classes.jar> <patched classes.jar>`
   inserts the four guards.
   - The `ClassWriter` is built from the `ClassReader` with flags 0. The constant pool is copied as
     it is (the `isAttached` method reference is appended; the field references the
     `TextFieldSizeConstrainerNode` guard stores through are already there), every other method is
     copied byte for byte, and nothing is recomputed.
   - Stack map frames: the method's original frames are kept, and the guard adds one `same_frame`
     right after itself, where the locals are `this` and the arguments and the stack is empty, as at
     method entry.
     `COMPUTE_FRAMES` would recompute the frames of the whole method, and merging types needs the
     class hierarchy (Compose UI, coroutines, the Android SDK); a `getCommonSuperClass` guess can
     produce frames the verifier rejects. The patcher's `ClassWriter` fails if it is ever asked for
     a common super class.
   - The guard goes before the first instruction, after the line number at offset 0, so it belongs
     to the method's first line and the local variable `this` covers it.
   - It refuses to run if a class or method is missing, if a method already starts with an
     `isAttached` call, if a method's first instruction is a branch target or starts a try block, or
     if a field the guard stores into is not a non-final instance field of the class.
   - Every other jar entry is copied in the same order with the same bytes, name, timestamp,
     compression method, extra field and comment.
3. `repack_aar.py` writes the AAR again with the patched `classes.jar`: the same entries in the same
   order, with the same timestamps, compression methods and attributes.
4. `javap -c -p` lists both versions of the four classes, taken from the `classes.jar` in each AAR.
   The listings are uploaded as the artifact `compose-foundation-patch-javap`.
5. Verification, run before anything is uploaded:
   - `verify_patch.py --self-test` patches the official AAR in memory the same way, then checks that
     the result passes and that broken variants fail: a wrong jump, a missing or misplaced frame,
     line numbers not moved, an extra constant, a store left out of the storing guard, another
     method, class or AAR entry changed, a class left unpatched, reordered entries, and edited javap
     listings.
   - `verify_patch.py` then checks the real output. The AAR and `classes.jar` must have the same
     entries in the same order, all byte-identical except `classes.jar` and the four classes. In each
     class file only appended constant-pool entries for `<class>.isAttached:()Z` and the target
     method's Code attribute may differ: its bytecode must be the guard followed by the original
     bytecode, byte for byte (a storing guard must use the class's existing field references, for
     fields the class declares); line numbers, local variables and exception ranges must move by the
     guard's length; the stack map table must be the original one plus the `same_frame` after the
     guard. The javap listings must be identical outside the target methods, and each method must list
     the guard and then its original instructions, moved by 8 (`startCursorJob`,
     `TextFieldSizeNode.update`), 9 (`retrievePinnableContainer`) or 41
     (`TextFieldSizeConstrainerNode.update`) bytes.
6. `reversion_artifact.py` stages the artifact as `1.13.1-raft.1`: the patched `.aar`, the official
   sources jars unchanged, the `.pom` with only its own `<version>` changed, and the `.module` with
   only the file names and URLs re-versioned and the `.aar`'s size and hashes replaced. Variants,
   attributes, dependencies, constraints and the `component` block (the official root module; Gradle
   reads only its attributes when it consumes this module directly) stay as they are. The script then
   checks the staged files against the official ones. The sources jar is Google's, so it does not
   show the guards.
7. The staged Maven tree is uploaded as the workflow artifact `compose-foundation-1.13.1-raft.1-maven`.
   This happens on every run. The step log lists the SHA-256 of every staged file; the app pin needs
   the `.aar`'s.
8. The upload runs only if `publish` is `true`, and only from the default branch. It uses the
   repository, secrets and upload script of compose-ui, `third_party/compose-ui-1.13.0/upload_maven_dir.sh`:
   - HTTP PUT; it refuses to overwrite a version that already exists, so the next build must use
     `-raft.2`;
   - the credentials go to that one step's `env:`, then into a 0600 netrc file that is deleted when
     the step ends; they never go on a command line, into `$GITHUB_ENV` or into `$GITHUB_OUTPUT`.

Entries are compressed again, so the AAR's bytes and SHA-256 can change with the JDK or zlib version
while its content does not. Pin the SHA-256 of the `.aar` as published (the publish run's log).

To make a new revision, change the patcher and the verifier here and bump `PATCHED_VERSION` in the
workflow.

## The app pin

Android only; iOS and desktop keep the official JetBrains foundation (`org.jetbrains.compose.foundation`
never requests `androidx.compose.foundation:foundation-android`).

- `compose/gradle.properties`: `raft.composeFoundationPatch.composeMultiplatform=1.13.0` (the Compose
  Multiplatform version paired with `compose-bom:2026.12.00`), `base=1.13.1`, `version=1.13.1-raft.1`
  and `sha256.foundation-android`, the SHA-256 of the published `.aar`
  (`61bd8624b8e601e2d3b7de6fab67576c9ece29319636921e76a7941d1bdf9fc4`, publish run 49738664351).
- `compose/settings.gradle.kts`: the repository `RaftArtifactsComposeFoundationPatch`, exclusive for
  `foundation-android` at exactly the patched version; every other version and artifact stays on
  Google Maven.
- `compose/build.gradle.kts`: every configuration of every project that asks for
  `foundation-android:1.13.1` gets `1.13.1-raft.1`: the root `foundation` module's `available-at`
  redirect, the androidx Compose BOM's constraint and any direct request alike.
  `verifyComposeFoundationPatch` resolves the Android runtime classpaths of `:androidApp` (all of
  them: they hold every module's dependencies) and `:shared` (its Robolectric tests'), and fails
  unless `foundation-android` resolves at `1.13.1-raft.1` with that SHA-256. Any other version means
  a Compose upgrade left the patch behind, and the build fails saying to re-make the patch for that
  version or remove the pin. Every `preBuild` of those projects depends on it, and test.yml,
  android-release.yml and android-alpha.yml also call `:verifyComposeFoundationPatch`.

## Verification

The workflow proves that the published AAR is Google's 1.13.1 plus exactly the four guards, with
stack map frames that match the bytecode. It does not run the patched code. The app pin does: the
Android CI builds compile and dex these classes, `verifyComposeFoundationPatch` checks that the
classpaths carry the published bytes, and `ThreadSelectableTextStackMoveUiTest`, whose plain
`SelectionContainer` case threw on the official foundation, checks that the stack move completes;
`ThreadTextFieldStackMoveUiTest`, which threw from `TextFieldSizeNode.update` on `-raft.1`, checks the
same for text fields whose style changes during the move.
