# Raft design system (Compose Multiplatform)

`:designsystem` is the Raft design system (raft-ui 0.8.0 docs and components), written on official
JetBrains Compose Multiplatform (1.12.2, Kotlin 2.4.21). It is the base for screens that
move off Kuikly (see the CMP migration assessment, §3.2 `:ui-cmp`).

- Depends only on `compose.runtime`, `compose.foundation`, `compose.ui`,
  `compose.components.resources` and `compose.material3`. Material 3 is used for
  `TooltipBox` / `PlainTooltip` only (positioning and gestures of `RaftTooltip`); nothing
  is drawn in Material's colours, type or ripple. No Kuikly, no `:shared`.
- Targets: `androidTarget`, `iosArm64` / `iosSimulatorArm64` (no `iosX64`: CMP 1.11+ dropped Apple x86_64), and
  `jvm("desktop")`. The desktop target exists only to render the screenshot tests
  offscreen; nothing ships on it.
- Package: `build.raft.designsystem` (`.tokens`, `.theme`, `.text`, `.components`).

Sources of truth:

- Colour tokens: generated from the one vendored raft-ui source pinned in
  `tools/design-tokens/manifest.json` (currently 0.57.0, the version the latest web release v1.21.44 ships;
  mobile follows web releases, not staging), the same source as the tokens in compose/shared. Bumping raft-ui is a source +
  manifest change that regenerates both outputs together.
- Component specs and state rules: the raft-design docs site
  (https://raft-design.botiverse.build, raft-ui 0.8.0; `design/` in the raft-design repo),
  cross-checked with the component source
  (`git -C <raft-design> show v0.8.0:packages/ui/src/components/...`). States follow the
  States page: navigation selection is a yellow sticker with an ink edge, content
  selection `info-soft`, value selection ink plus a check mark, focus the `focus-ring`.
- Page specs: where the mobile DRI's component-gap hand-off
  (`handoff/designsystem-component-gaps.md`, measured from the web pages) is more specific
  than raft-ui, it wins; the differences are listed at the end.

## Tokens

| Kind | Where | How |
| --- | --- | --- |
| Colours | `tokens/RaftUiColorTokens.g.kt` | Generated. `RaftUiPalette` (the same in every mode and theme), `RaftUiThemeColors` per raft-ui theme and mode (`RaftLight` / `RaftDark` for the default theme, `BoringLight`, `BotsDark`... from raft-ui `themes.css`; `RaftUiThemeColors.of(RaftThemeId, dark)`), and `RaftThemeId` (the 11 theme ids, `isPro`) |
| Radii, strokes, spacing, sizes, elevation | `tokens/RaftDimensions.kt` | Hand-written, ported from compose/shared `RaftDesignTokens.kt` |
| Motion | `motion/RaftMotion.kt` | `RaftMotion.EaseSlide` (raft-ui `--ease-slide`) and `SlideMillis` (220); `rememberRaftReducedMotion()` reads Android Remove animations (animator duration scale 0) / iOS Reduce Motion (desktop: false) |
| Type scale | `theme/RaftTypography.kt` | raft-ui `--text-*` and `--field-*` / `--card-title-*`, 1:1 with the Typography page (see Typography below) |

The colours come from the same generator and vendored CSS as the Kuikly tokens in
compose/shared, so both stay in lockstep:

```sh
python3 tools/design-tokens/gen_tokens.py            # regenerate both Kotlin files
python3 tools/design-tokens/gen_tokens.py --check    # CI: sources, both files current, Chrome oracle
python3 tools/design-tokens/gen_tokens.py --self-test
```

See `tools/design-tokens/README.md` for bumping raft-ui.

A colour some theme changes lives in `RaftUiThemeColors`, never in `RaftUiPalette`: read it
from `RaftTheme.colors`. That includes `brand` / `brand-400` / `primary-*` (Boring Gray grays
them), `line-frame-active` and `foreground-on-frame-active`. For a yellow that must stay yellow
in every theme use the unthemed tokens: `RaftUiPalette.selected` (where you are, what is on),
`RaftUiPalette.you` (addressed to you); status lights (`RaftStatusVariant.Primary`) use
`selected` too.

### Typography

`RaftTypography` is raft-design's type scale and nothing else: one style per token, with
the size, line height, tracking and default weight of raft-ui 0.8.0 `styles.css` (the
[Typography](https://raft-design.botiverse.build/foundations/typography.md) page). Message
text is `body`, 16/24, as on the web; there are no mobile-only roles.

| Style | Token | Size / line | Weight | Tracking | Use for |
| --- | --- | --- | --- | --- | --- |
| `hero` | `text-hero` | 40 / 44 | 700 | -0.03em | Service name on Login with Raft |
| `display` | `text-display` | 34 / 40 | 700 | -0.02em | Create-server title, large page titles |
| `title` | `text-title` | 22 / 28 | 700 | -0.01em | Sign-in and setup-step titles |
| `headline` | `text-headline` | 17 / 22 | 700 | 0 | Top bar, panel, dialog and sheet titles |
| `body` | `text-body` | 16 / 24 | 400 | 0 | Message text; list and task titles at 600; xl buttons at 700 |
| `subhead` | `text-subhead` | 15 / 20 | 400 | 0 | Buttons (44dp) at 700, names, radio labels, dialog descriptions |
| `callout` | `text-callout` | 14 / 20 | 400 | 0 | Previews, menu items (500, selected 700), banners, toasts, tabs (600, selected 700), description-list values |
| `footnote` | `text-footnote` | 13 / 18 | 400 | 0 | Field labels (600), description-list terms (500), group headings (700), 32dp buttons (700) |
| `caption` | `text-caption` | 12 / 16 | 500 | 0 | Subtitles, help text, badges (600, solid 700), menu group labels (700) |
| `label` | `text-label` | 11 / 13 | 600 | 0 | Tab bar and labeled-rail labels |
| `monoMeta` | `text-mono-meta` | 12 / 16 | 400 (Space Mono) | 0 | IDs, times, counts, shortcuts |
| `monoCode` | `text-mono-code` | 13 / 20 | 400 (Space Mono) | 0 | Code and commands |
| `field` | `--field-*` | 16 / 24 | 400 | 0 | Input, textarea, menu search row, a field Select's trigger and options |
| `cardTitle` | `--card-title-*` | 16 / 24 | 600 | 0 | Card titles |
| `control` | `text-control` | 13 / 18 | 400 | 0 | 32dp controls: Button `md` (700), picker trigger and combobox clear (600) |

Pick other weights by purpose with `.copy(fontWeight = ...)` (page "Weights by use").
`RaftText` defaults to `body`.

#### Wide scale and pointer input

raft-ui 0.54 switches the type and control metrics together under `@media (width >= 48rem) and
(pointer: fine)` (styles.css "Desktop type", foundation.css "Desktop"). The app splits them into
two axes (artin 2026-11-02): the type follows the window width only, the controls the input in
use, so a tablet and the Mac at the same width look the same and a finger always keeps 44.

`RaftScale.Wide` is raft-ui's desktop type block: `headline` 16/24; `body`, `subhead`, `callout`, `control`, `field`,
`cardTitle` 14/22; `footnote`, `caption`, `monoMeta` 12/18; `monoCode` 13/20; hero, display,
title and label unchanged. `RaftControlMetrics` (`RaftTheme.controls`) carries
`--control-height` 44 → 32, `--control-height-cta` 52 → 40, `--control-icon-size` 22 → 18,
`--control-hit-inset` 0 → 6, `--control-embedded-size` 32 → 20, `--control-radius` 10 → 8
(`controlRadius`) and `--bar-button-radius` 10 → 6 (`barButtonRadius`).

`RaftTheme(scale = null)` inherits the enclosing theme's scale; the outermost one picks
`Wide` when the window (`LocalWindowInfo.containerSize`) is at least `RaftScale.WideMinWidth`
(744dp, the app's wide breakpoint) wide, on any platform and with any input.
`RaftTheme(pointerInput = null)` likewise inherits, and the outermost one reads
`RaftPointerInputState`: `Fine` (the 32dp metrics) once a mouse or trackpad is used, `Touch`
(44dp) once a finger lifts. The desktop app starts `Fine`; Android, iOS and a headless JVM start
`Touch`. `Modifier.raftTrackPointerInput()` on a window's root content feeds it (the app's page
host does).
Following the type: Button `md` text (`text-control`) and `RaftPickerTriggerButton` text.
Following the controls: Button `lg` height (`h-control`), `xl` height
(`h-control-cta`); `RaftIconButtonSize.Lg` and `RaftIconToggleButton` (`size-control`,
`size-control-icon`); `RaftTextField` height and `RaftTextFieldAction` (`size-control-embedded`);
`RaftSelectTrigger`; the combobox trigger, chips, chip remove and clear. The corners of a
control at the control height follow `controlRadius` (raft-ui `rounded-(--control-radius)`):
Button `lg`, `RaftIconButtonSize.Lg` and `RaftIconToggleButton` outside a bar, the `lg`
`RaftTextField` and `RaftTextarea`, `RaftSelectTrigger` and `RaftComboboxChipsTrigger`; a bar
button (`RaftBackButton`, `RaftCloseButton` at its bar size, an `icon-lg` button under
`LocalRaftBarButtons`, the selection toolbar's buttons) follows `barButtonRadius`. Button `md` and `xl`, the `md` text field and the
pickers keep `radius-control` (8) at every pointer, as on the web. `RaftBackButton` and
`RaftSideActionColumn` keep 44 / 22 (their placement constants assume it). Screenshot tests pin
`RaftScale.Compact` and `RaftPointerInput.Touch` (`RaftVCaseHost`) except the cases that name
the `wide` viewport or the `fine` pointer axis.

Hover is driven by pointer events, never by platform: anything that shows on hover (states,
tooltips, preview cards, the sidebar header's controls) appears for any pointer that hovers (the
Mac, an iPad with a trackpad, an Android tablet with a mouse), and every hover action also has a
touch path (long press, a menu).

## Theme

```kotlin
// App root: follows RaftThemeState.App (Light by default; the app pins light until
// every screen supports dark).
RaftTheme {
    RaftText("Loading messages", style = RaftTheme.typography.body)
}

// Settings > Appearance
RaftThemeState.App.apply(RaftAppearance.Dark)   // true when the resolved theme changed

// Fixtures and previews pin one appearance.
RaftTheme(appearance = RaftAppearance.Light) { ... }
```

- `RaftThemeState` is an observable Compose state holder modelled on `RaftAppThemeState`
  (`Light` / `Dark` / `System`, default `Light`). As there, `apply()` and
  `onSystemDarkChanged()` return whether the resolved theme changed, not whether the
  stored choice did. Unlike Kuikly, hosts don't report the OS setting: `RaftTheme` reads
  `isSystemInDarkTheme()` and records it on the state.
- `RaftTheme { }` provides `LocalRaftColors`, `LocalRaftTypography`, `LocalRaftShapes`,
  `LocalRaftIsDark` and `LocalRaftContentColor` (CSS `currentColor`, `--foreground` at the
  root). Read them through `RaftTheme.colors` / `.typography` / `.shapes` / `.isDark`.
- **raft-ui themes.** `RaftThemeState.raftTheme` (`RaftThemeId`, the Web's per-server
  `data-theme`; default `Raft`) and `decor` (default off) are observable too; set them with
  `applyRaftTheme(id, decor)`. Colours resolve through `RaftUiThemeColors.of(theme, dark)`.
  `RaftTheme(appearance = ..., raftTheme = RaftThemeId.Boring)` pins one for a subtree;
  `RaftTheme.themeId` / `RaftTheme.decor` (`LocalRaftThemeId` / `LocalRaftThemeDecor`) read
  it. A theme changes only the frame, sidebar, surfaces and (Boring) brand; `selected` and
  `you` stay yellow in every theme.
- **Theme decor.** A decorated theme (all but Raft and Boring) with `decor` on paints its
  pixel art on the frame, as raft-ui `frame-decor-top` / `frame-decor-rail` do:
  `Modifier.raftThemeDecor(RaftThemeDecorSlot.Top | Rail)` draws behind the element's content,
  never laid out or touched. `RaftTopBar` draws the 190x48 strip from a 1024dp window (its
  `windowWidth`), 72dp from its end or 16dp before its trailing actions when they reach further,
  moved in by its `endInset` (system window controls on the end side, raft-ui
  `--raft-frame-inset-end`; the caption bar's end inset by default), and skips it when the
  whole strip does not fit after the centre (`raftThemeDecorTopPlacement`). The bar's items'
  tooltips open below them (`LocalRaftTooltipPlacement`); `RaftAppRail` draws the 48x112 strip under its
  destinations. `RaftSideActionColumn` draws none: it is not on the frame. The art (`tokens/RaftThemeDecorArt.g.kt`) is generated from raft-ui
  `themes.css` by `tools/design-tokens/gen_theme_decor.py`.
- **Strings.** The module has no string resources. The few words the components write
  themselves (the "(optional)" label marker, the "Required" a screen reader hears after a
  required field's name, the dialog's "Close", a text field's "Clear",
  a busy button's and spinner's "Loading", the side column's "More Actions") come from `LocalRaftStrings` (`RaftStrings`,
  read as `RaftTheme.strings`), English by default. The app provides its translations once
  round its design-system screens (`LocalRaftStrings provides RaftStrings(optional =
  stringResource(Res.string.common_optional_suffix), …)`); `closeLabel` / `loadingLabel`
  parameters default to it and still take a per-call value.
- `RaftTheme` also provides `LocalTextSelectionColors`: a selection is `selection`
  (raft-web `::selection`, raft-ui 0.23 #730: `brand-soft` in light, brand at 22% in dark),
  the handles `foreground`. A message body's in-place selection takes the same colours.
- `RaftTheme(localeList = ...)` puts the app's UI language on every `RaftTypography` style
  (`RaftTypography.from(fonts, localeList)`), so Android and iOS pick the CJK fallback
  glyphs of that language (`ja`, `ko`, `zh-Hant`) for Han characters. The default, null,
  sets none (the device locale decides). A span's own `localeList` still wins: pass a
  user's name as an `AnnotatedString` to keep its own.
- `LocalRaftSurfaceColor` (`RaftTheme.surfaceColor`) is the opaque surface under the
  content: `layer-canvas` at the root, `layer-card` inside `RaftCard` and
  `RaftListRowGroup`, a selected row's `info-soft` over the card, a banner's fill for its
  action. Cut-outs read it: the avatar's presence light and the ring of an avatar stack.
  A screen that paints its own surface (a `layer-panel` side panel) provides it too. The
  focus ring's gap stays `layer-canvas` (raft's `--focus-ring` is a fixed colour).
- Fonts: Space Grotesk 300–700 and Space Mono 400/700 from `composeResources/font`
  (copies of `androidApp/src/main/res/font`, SIL OFL 1.1, see `THIRD_PARTY_NOTICES.md`),
  loaded with `Font(Res.font.…)`, so every platform measures the same TTFs.
  **iOS:** `compose.ios.resources.sync=false` in compose/gradle.properties applies to this
  module too, so the CMP plugin copies nothing into the app bundle. The iOS app links this
  module through `:ui-cmp` (exported by the `shared` framework), and the Podfile script phase
  runs `:ui-cmp:syncComposeResourcesForXcodeApp`, which copies these fonts to
  `<App>.app/compose-resources/composeResources/build.raft.designsystem.resources/`, where the
  CMP resource reader looks. A module that adds compose resources must be listed in that task.
- `RaftText` is built on `BasicText`, not Material `Text`, so no Material
  `LocalTextStyle` / `LocalContentColor` can shift colour or line height. Every style
  centres the line box like CSS half-leading (`LineHeightStyle.Alignment.Center`, no trim).

## Screenshot tests

Each component has `@VCase` functions holding its full state matrix
(`src/desktopVcase/kotlin/build/raft/designsystem/vcase`). [vcase](https://github.com/botiverse/vcase)
renders every case in light and dark, offscreen with skiko (`ImageComposeScene`, no window or
GPU) at density 2 and sized to the content (`RaftVCaseHost`), and compares it with its golden.
Goldens: `compose/designsystem/screenshots/vcase/desktop-skiko/<id>@<theme>,<viewport>.png`;
`screenshots/vcase/vcase.manifest.json` lists the cases.

```sh
cd compose
./gradlew --no-daemon :designsystem:verifyRoborazziDesktop   # verify (plain desktopTest verifies too)
./gradlew --no-daemon :designsystem:recordRoborazziDesktop   # record
./gradlew --no-daemon :designsystem:desktopTest -Pvcase.filter='ds.badge*'   # some cases
```

- Verify has no tolerance: any changed pixel, missing or orphan golden, or manifest drift fails.
  JUnit reports one test per case (`DesignSystemVCases > ds.badge.gallery`) and a last
  `manifestAndGoldens`. Actual images, diffs and `report/index.html` go to
  `compose/designsystem/build/reports/screenshots/vcase/`; CI uploads them as the
  `designsystem-screenshot-diffs` artifact when the job fails.
- Record after an intended visual change, then review the PNG diff in the PR. Record rewrites
  the manifest and the goldens that are new or changed, and deletes orphans.
- Record without local Gradle: run the Test workflow by hand (`gh workflow run test.yml
  --ref <branch> -f record_screenshots=true`) and download the
  `designsystem-screenshots-recorded` artifact (only the new or changed files); copy the images
  into `compose/designsystem/screenshots/vcase/desktop-skiko/` and the manifest into
  `compose/designsystem/screenshots/vcase/`, and commit. The same run records `:shared`'s
  Robolectric goldens (`shared-screenshots-recorded`; AGENTS.md "Screenshot tests (:shared)").
- Goldens are recorded on Linux (the CI runner). Skia rasterises text slightly
  differently on macOS, so record there only to look.
- The same task runs the unit tests (`src/commonTest`).

Other checks:

```sh
./gradlew --no-daemon :designsystem:compileDebugKotlinAndroid :designsystem:compileCommonMainKotlinMetadata
./gradlew --no-daemon :designsystem:compileKotlinIosSimulatorArm64   # macOS only
```

## Components

| Component | raft-ui component | Status | Notes |
| --- | --- | --- | --- |
| `RaftSeparator` | Separator | Done | Horizontal, vertical, with a word |
| `RaftBadge` | Badge | Done | Solid / Soft / Outline x 9 variants; a solid badge (a labeled sticker under 24dp) has a 1dp ink edge, `RaftStroke.StickerLabel`, ahead of raft-ui (Kirby 9c4dcedf) (`Busy`, raft-ui 0.39: the Working chip's `presence-busy-soft` tint and a `presence-busy` sticker, yellow in every theme), disabled look, icon slot, a trailing slot 4dp past the label (a runtime label's usage `RaftStatusDot`). A badge button with `onClick` (raft-ui `render={<button />}`): the medium tier on press and mouse hover (`sticker-medium` solid, `fill-medium` soft / outline), focus ring, a 44dp touch target round it without changing its look (raft-ui 0.52.2, #892), `onClickLabel`, and `copyText` for a long-press copy (as `raftCopyable`) |
| `RaftUnreadCount`, `RaftMentionMarker`, `RaftMutedCount`, `RaftAgentTag`, `RaftAgentStateChip`, `RaftRuntimeChip` | Badge, Status | Done | Count (99+, read as "N unread" with the full number), with a thread segment (`RaftUnreadCount(count, threadCount)`: `5 · [thread] 2`, raft-ui `SidebarItemThreadCount`), @ marker (a `you` sticker); the count and the @ marker take the 1dp `RaftStroke.StickerLabel` edge, ahead of raft-ui (Kirby 9c4dcedf), gray muted count, `agent` tag, agent state chips (Working is Badge `busy`), runtime chip (web AgentDetailPanel `RUNTIME_CHIP_CLASS`: soft `information` in Space Mono `text-mono-meta` 400, optional leading Lucide `cpu`, optional account-usage light) |
| `RaftSpinner` | Spinner | Done | Pixel spinner, xs–lg, inverse, `stillStep` for stills and reduced motion |
| `RaftButton`, `RaftIconButton` | Button | Done | 6 variants, md / lg / xl and icon xs (24) / sm (28) / md / lg; pressed and mouse hover (the press overlay, as the web's `hover:`; no ripple), focus ring, disabled (no overlay), busy (focusable, semantics disabled, taps ignored). No underlined-text variant: that is `RaftTextLink`. One-line label that ends in an ellipsis when the button is narrowed (semantics keep the full text); `trailingText` (a link's domain) follows it at regular weight and stays whole. `RaftIconButton(onClick, tooltip, …)`: `tooltip` names the action in Title Case, is the content description, and is shown as a `RaftTooltip` on a long press or mouse hover (a long press that opens it does not click). The tooltip adds no screen-reader stop: the button is the one node. `tooltip = null` shows none and names the button by `contentDescription`; `onLongClick` (named `longClickLabel`) takes the long press, leaving the tooltip to the mouse; `Xs` / `Sm` widen their touch target to 44dp; `hitSize` widens any size's target, for every pointer, to that square without moving or growing the button (raft-ui's overhanging `::after`), such as the 44dp target of Activity's 32dp Mark as Done resting in a row by touch (InboxItem `pointer-coarse:after:-inset-1.5`) |
| `RaftBackButton`, `RaftCloseButton`, `RaftCloseButtonSize` | PanelAction (Back, ×), DialogClose, DrawerClose | Done | Back is always the head's `arrow-left` bar button at its start. `RaftCloseButton` is the one × of every head (raft-design panel.md "Close placement", navigation.md "Closing"): the head's last control at its outer end, after its own actions, ⋯ and Expand (a side panel beside the main area, a column, a dialog card at its top right, a bottom sheet, a side drawer); only a phone sheet (`RaftDialogSheet`) puts it first, where Back would be; where a panel covers the page it has Back instead, never both for one exit. Named Close by default, its tooltip too. `Bar` (default): the bar button, 44 / 22 with a finger, 28 / 16 under a fine pointer; `Dialog`: the dialog's 32dp ghost `icon-md` with an 18dp × (dialog cards, bottom sheets, side drawers). No head draws an × of its own: `RaftCloseButtonRulesTest` (:shared) fails on an × glyph outside it that is not listed as some other control (a field's Clear, a chip's remove) |
| `RaftTooltip` | Tooltip | Done | The dark HUD bubble (`layer-hud`, `foreground-on-hud`, `radius-chip`, 10 x 4dp padding, footnote 13/18 medium, `shadow-float`) with a 10 x 5.25dp caret, 8dp above the anchor (below when there is no room). A mouse / trackpad hover keeps it open until the pointer leaves; a long press opens it for 1.5s (and does not click); `openOnTap` opens it on a tap too, for as long, and the tap still clicks (an info button beside a heading, whose whole job is its tooltip: a phone has no hover). `shortcut` adds a keyboard shortcut after the label (raft-ui `Kbd` in a tooltip: 6dp after it, 16dp high, 1dp ring, mono 12/16, both `foreground-on-hud` at 70%). Inside `RaftSideActionColumn` or `RaftAppRail` it opens beside the anchor instead, toward the content (the rail: away from its edge), centred, its caret on the edge facing the anchor (flips to the other side without room; internal, no public placement parameter). Not focusable, no semantics node of its own. Material3 `TooltipBox` + `PlainTooltip` (positioning and popup; the gestures are the module's), so its width caps at 200dp (raft-ui: 320dp) |
| `RaftTextLink`, `appendRaftTextLink` | TextLink | Done | Muted (default, on its own) and strong (ink 600, inside a sentence); no height, padding or border, takes the text's size; 1.5dp underline 3dp under the baseline; no underline at rest, underlined on mouse / trackpad hover and while pressed, focus ring on a 2dp radius, disabled. Inside a sentence: `appendRaftTextLink` in the `AnnotatedString` of a `RaftText` (or a `RaftBanner` description) Its target is only its text; inline on a phone, give it `Modifier.raftTouchTarget` (the 44dp touch target round a small control without changing its look, `RaftTouchTargetSize`) with the link's own `interactionSource` |
| `RaftCard`, `RaftCardSection` | Card | Done | Default, inset, option; header (leading / trailing), body, footer. An option card with `onClick` is one target: press, focus ring, radio / checkbox role and `selected`. A default or inset card with `onClick` is a link card (raft-ui stretched link): one button target, same press and focus; `inactive` puts it on `fill-subtle` (`bg-fill-subtle`, an offline computer) |
| `RaftAvatar`, `RaftAvatarGroup`, `RaftAvatarGroupCount` | Avatar | Done | 7 sizes, agent / human, initials (first grapheme of each word), placeholder, presence light cut out of the current surface, die-cut edge, stack |
| `RaftAvatarEmpty` | Avatar (`rf-avatar--empty`) | Done | The dashed "add" identity at any avatar size: dashed `foreground-hint` edge and plus, press `fill-medium`, disabled; screenshot `avatar_empty` |
| `RaftAvatarBadgeBox`, `RaftMessageDelegatedAvatar` | AvatarBadge (`render`), MessageItemDelegatedAvatar | Done | A sticker of the caller's in the presence light's corner and overhang; the assistant's 19dp (`2xs`) face on its owner's `md` avatar for a message the assistant sent (RFC 077): ringed and backed by the row surface (1.5dp past the edge in light, 3dp in dark so 1.5dp shows past the die-cut), deleted = grayscale at 60%, hidden from accessibility |
| `RaftStickerDisc` | Web `OttieRailAvatar` (app-side, not raft-ui) | Done | A round sticker face: the image fills the disc, the 1.5dp `sticker-ink` edge is drawn over its outer 1.5dp and the 1.5dp `sticker-edge` die-cut ring goes outside (dark); full colour, hidden from accessibility. The personal assistant's face on the phone Home's Assistant row (24dp); screenshot `sticker_disc` |
| `RaftStatusDot` | Status | Done | 8 variants, 5 presence lights, xs–lg; a light beside text is `md`, 10dp (raft-design #722: even, so it centres in even rows); `sm` (8dp) is the dot on an icon's corner; a light on an avatar follows the avatar |
| `RaftTaskStatusBadge`, `RaftTaskStatusPixel` | TaskStatusBadge, TaskStatusIcon | Done | The five task statuses in their `--task-status-*-soft` wash with the 10dp status pixel; `Md` (22dp) and `Sm` (20dp); with `onClick` it is the status editor's trigger (chevron, press overlay, focus ring, 44dp touch height). Slock owns the label copy |
| `RaftTaskCompactList`, `RaftTaskCompactRow`, `RaftTaskCompactAssignee` | (slock web `TaskChipList` boxed, `compactRow.ts`; raft-design patterns/tasks.md) | Done | Task v2: the tasks under a message. A `layer-card` box, 1dp `line-hairline` border, control radius, as wide as its longest row (320dp to the column); rows of `#N` (`mono-meta` hint), the title (`callout`, one line) with its `message-square` reply count, then the assignee (19dp avatar + `caption` muted name, the reader semibold) and the `RaftTaskStatusBadge` at the right, wrapping whole onto a second line when the title would get under 160dp; 44dp rows, 12dp ends, hairlines between rows meeting the border, `fill-pressed` on press, `overlay-subtle` under a mouse or trackpad. Mobile keeps the 44dp touch height only (web drops to 36px with a mouse) |
| `RaftMessageReferenceReadMark` | MessageReferenceReadMark | Done | A bare Lucide check, 10dp, stroke 2.5 (raft-design #794, raft-ui 0.34.0), `--read-mark` (`palette-lime-700` in light, the online lime in dark); no light, no box |
| `RaftSkeleton`, `RaftSkeletonList`, `rememberRaftSkeletonDelayPassed` | Skeleton, InboxItemSkeletonList `delay` | Done | Line, block, square; pulse (all in phase, one shared frame loop per theme), or still for screenshots / reduced motion. A list skeleton waits `RaftListSkeletonDelayMillis` (1s, raft-ui 0.22.1 #720) before it shows, so a fast load doesn't flash it: `RaftSkeletonList` wraps the rows, `rememberRaftSkeletonDelayPassed(loading)` gates lazy rows. `delayMillis = 0` or `LocalRaftListSkeletonDelayMillis provides 0L` shows them at once (screenshot fixtures). A single `RaftSkeleton` is not delayed |
| `RaftLocatedState`, `Modifier.raftLocated`, `raftLocatedStrength` | located (`useLocated`, `LOCATED_MS`) | Done | raft-ui 0.22.1 #719: the item a jump took someone to shows `info-soft` at once, held 1.2s, then an ease-out fade, gone at 2s (`RaftLocatedMillis`); reduced motion holds it still for 2s, then off. `locate(key)` once the item is on screen (a new call restarts it); `raftLocated` paints it over the item's fill in its shape (draw phase only); `raftLocatedStrength(active)` for a row that lays it in its own fill (a message). A stronger mark (selected, menu open, search match, checked) wins: don't paint it there. Used by the thread jump, the search return row and Activity's unread jump |
| `RaftProgressBar` | Progress | Done | `fill-medium` track (sticker radius), `info` fill with the 1.5dp `sticker-ink` inset edge; sm / md / lg (6 / 8 / 10dp); primary and warning; complete turns `success`; optional header (label, mono value); indeterminate half-width sweep (`animated = false` freezes it); progress-bar semantics |
| `RaftPageLoadingBar`, `RaftPageLoadState` | PageLoadingLine (raft-ui 0.102.16; the 95% cap in raft-design #1365, next raft-ui) | Done | The load line on the top edge of a loading page (in-app web pages): a flat 2dp (`RaftStroke.Strong`) line in the Progress `info` fill, square ends, from the start edge, no track, no radius, no ink edge. It stays composed and is told the load (`RaftPageLoadState`: `Idle`, `Loading(progress?, load)`, `Finished`, `Failed`); it owns the rest: it first shows 200ms into a load (a faster page draws no line; `appearDelayMillis = 0` for screenshots), rests still at 8% with no progress, then follows the page forward only, each change over 200ms `ease-out`, up to 95% while the load runs (a new load, named by the host changing `load`, never guessed from the progress, starts again from the beginning; a line already up stays up); `Finished` runs it to the end and fades it out over 200ms, `Failed` / `Idle` drop it at once; reduced motion jumps the width and drops a finished line at once. No room and no semantics while nothing is drawn, progress-bar semantics while it is. Where a placeholder gives way to the page, the container that swaps them owns the one line (the app's `RaftWebPageLoadLineHost`), so it stays up across the swap. Progress inside a page stays `RaftProgressBar`; screenshot `page_loading_bar`, timing in `RaftPageLoadingBarLineTest` |
| `RaftSlider` | (none) | Done | No raft-ui counterpart yet: built from Progress and Switch parts. Progress header row (label, mono value), 6dp `fill-muted` track with the `selected` fill and its 1.5dp `sticker-ink` inset edge up to the thumb, the Switch knob (22dp `sticker-paper`, 1.5dp ink ring) as thumb; 44dp touch target; drag, tap, arrow / Home / End keys, `setProgress`; disabled greys it. Used by Share preview's custom width |
| `RaftSteps`, `RaftStep`, `RaftStepStatus` | Steps (0.24, `vertical`) | Done | A short flow of 3 to 5 steps in a column: 20dp square markers (sticker radius) with the number in Space Mono 12 bold, the title `text-footnote` semibold 8dp after it, an optional `text-caption` description, 16dp between steps and a 1dp `line-seam` from 4dp under each marker to 4dp above the next. Ahead (`wait`): seam outline, hint ink; current (`process`): the yellow `brand-400` sticker with a 1dp ink edge (`RaftStroke.StickerLabel`, ahead of raft-ui (Kirby 9c4dcedf)); done (`finish`): solid ink with a paper check; failed (`error`): the orange sticker with a cross. A step's `icon` replaces its number while waiting or in progress (a `RaftSpinner` for the step running now). Each step is one screen-reader item, its title then the finish / error label. Not ported: the row layout and clickable steps |
| `RaftOtterIndicator`, `RaftOtterIndicatorDefaults` | OtterIndicator (steps) | Done | Ottie, one pose per `RaftStepStatus`: resting (`wait`), typing (`process`), a head tilt with a question mark (`error`), after its hop (`finish`); 40dp by default, never smaller. Decorative (no semantics): the status is said in text beside it. raft-ui's own WebP sheets (`composeResources/drawable/ottie_*.webp`, 256px a frame), fixed brand art in light and dark. Not ported: the motion (breathing, the typing loop, the one-time tilt and hop); every pose is the still raft-ui shows with reduced motion |
| `RaftMeter` | Meter (`wip`, 0.50) | Done | What is used of an allowance (a usage limit that resets): takes `used` of `max` and fills with it; `fill-medium` track (sticker radius), `info` fill with the 1.5dp `sticker-ink` inset edge; from `warnAt` used (share 0..1, 0.8 unless set, at or above) the fill turns `warning` and the value `warning-strong`; used up is a full `warning` bar; never `success` or `danger`; sm / md (6 / 8dp); optional header (label footnote semibold, value footnote tabular `foreground-muted`); the value text says what is used ("62% used · resets in 3h", "Used up") and is the spoken value. raft-ui's deprecated `low` (amount left) is not offered. The header is one row (label truncates), where raft-ui wraps the value under a long label |
| `RaftEmptyState`, `RaftEmptyStateDefaults` | EmptyState (+ Content, Icon, Title, Description, Actions) | Done | A quiet "nothing here yet": `px-6 py-12` (16dp sides, the page inset, under a mouse or trackpad), centred both ways; content at most 384dp, 8dp gaps (raft-ui's `EmptyStateContent` `gap-2`, which zeroes the icon's `mb-4` and the title's `mb-2`); a decorative 36dp icon slot in `foreground-hint`; title `text-headline` bold `foreground-muted`, wrapping (`text-balance`), read as a heading; description `text-callout` `foreground-hint`, at most 300dp, wrapping in full (`text-pretty`); actions 20dp under the content. No surface of its own (screenshot `empty_state`) |
| `RaftBanner`, `RaftPanelNotice` | Banner, PanelNotice | Done | 4 intents + default, sm / md / lg (callout 14/20 at every size), title, action, × (`onDismiss`; at sm it keeps 10dp above and below, raft-ui #677), `pending` (a spinner in the icon's place); a text action goes inside the description as a strong `appendRaftTextLink`. PanelNotice leads with its intent's 16dp icon, never a status light, or with `pending` (Info) the spinner in its place |
| `RaftModeBar` | ModeBar (stable in 0.51, #882; #867) | Done | The dark strip under a panel header while the panel is in a mode the person turned on (commenting): `layer-hud`, no icon, no seam; `RaftPanelNotice`'s edges (16dp sides, 10dp above and below, at least 40dp); the bold title ("Commenting · 1 draft.") then the muted description on one wrapping `text-callout` line, a polite live region; one HUD text action that ends the mode (Done) at the end of the first line: underlined under a mouse or trackpad only, a `foreground-on-hud` 15% veil 8 x 12dp past the word while pressed, a 2dp HUD-ink keyboard outline, 44dp touch target; mirrors right-to-left; screenshot `mode_bar` |
| `RaftSidebarItem`, `RaftSidebarChannelItem`, `RaftSidebarItemIcon`, `RaftSidebarItemMarks`, `RaftSidebarItemMeta`, `RaftQuietUnreadDot`, `RaftSidebarSectionHeader`, `RaftSidebarSectionAction`, `RaftSidebarGroupLabel` | Sidebar (SidebarItem, SidebarSection*, SidebarGroupLabel) | Done | Phone size (raft-ui 0.10, below `md`): rows at least 44dp and 1dp apart, `text-body` 600 (700 unread / selected), 19dp icon slot with a 16dp `foreground-hint` icon, `#` / lock for channels; `RaftSidebarItemVariant.Entry` for Home's Search / Activity / Saved (web `SIDEBAR_ENTRY_ROW_CLASS`: a 20dp icon, 12dp to the name; `raftSidebarItemIconSize()` for app icons) and `RaftSidebarItemVariant.Peer` for DMs (the aside's parts 6dp apart, web `SIDEBAR_ROW_TRAILING_CLASS` `gap-1.5`; other rows `gap-1`); the title as a `String` or an `AnnotatedString` (spans and their `localeList` kept, for CJK names); a `titleTrailing` slot right after the name (activity-muted bell, bridge badge; the name truncates, the slot doesn't); tones; selected is the yellow sticker with the ink edge (`selected` in semantics); a list cell under a mouse or trackpad (`fill-cell-hover`, faded over 150ms; press `fill-cell-press`; none on the selected row), focus ring; display-only row. Press and hold (`onLongClick`, named by `onLongClickLabel` in semantics) opens the row's or header's menu without clicking; `menuOpen` keeps the hover fill on a row (a header keeps its press overlay) while that menu is open (not on the selected row, raft-ui `not-data-active:data-popup-open`) and hides a header's attention pixel. Marks: pink count with thread segment, yellow @ (replaces the count; threads still show), muted gray pixel; `RaftQuietUnreadDot` (web `QuietUnreadDot`): unread with no number, a 6dp `foreground-hint` square with 2dp corners and no ink edge (`sticker-ink` on a selected row), also among an Activity row's marks. Group header: 14dp chevron, `text-footnote` 700 title, mono count, attention pixel when collapsed, `countSeparator` (the members page's "Humans · 11": the separator inside the count, no gap after the title), 24dp ghost icon controls (14dp icon, `foreground-hint` at rest and `foreground` when hovered, pressed, focused or `menuOpen`; 4dp apart, 44dp touch target, the nearer one takes a tap in the gap; the last icon box ends on the header's line; with a mouse they stay invisible in their place until the header is hovered or a control is focused or has its menu open, raft-ui 0.55-0.57) overhanging the 18dp line (a `RaftGlyph`, e.g. the sort arrows `ArrowUpDown` / `ArrowDownUp`, or any icon through the `icon` slot); one button with expand / collapse in semantics. `RaftSidebarGroupLabel`: a plain group heading that doesn't collapse (the settings hub's groups), `px-2 pt-4 pb-1.5` `text-footnote` 700 hint. The page keeps the rows 8dp from its edge |
| `LocalRaftSafeAreaInsets`, `Modifier.raftSafeAreaHorizontalPadding`, `Modifier.raftConsumeSafeAreaHorizontal` | (mobile only; Apple HIG layout) | Done | The window's horizontal safe area (iPhone landscape sensor housing, a side status bar or tab bar) on physical edges, zero unless the app's page host provides it (Android, previews, goldens). Backgrounds and edge lines run edge to edge; content pads it: `RaftTopBar` (its items), `RaftFitToolbar` (its controls; the bottom line runs full width), `RaftListRow` (its content and divider; the selection, press and menu washes stay full width), `RaftListRowGroup` (the card is content). Consumed like `WindowInsets`, so nested users pad it once; `raftConsumeSafeAreaHorizontal(sides)` marks a side handled (the inner side of a split pane; `RaftPaneGrid` does it on both sides of every seam) |
| `RaftListRowGroup`, `RaftListRow` | ListRow | Done | Default / plain / entry (a default row is at least 56dp with 8dp above and below by touch, 64dp with 12dp under a mouse or trackpad, raft-ui `min-h-16 pointer-coarse:min-h-14 pointer-coarse:py-2`; plain and entry keep 12dp at every pointer), tones, selected (`info-soft`, `selected` semantics), pressed, inset focus, disabled, subtitle (AvatarListRow), meta kept whole while the title gives way, then truncated with an ellipsis; `titleMaxLines`: a setting's title wraps (2 on Settings › Notifications) before it truncates; `text = RaftListRowText.Member`: the web members page row's 15/20 title and sans 12/16 sub-line (`member_list_row_*`); a plain row's leading and trailing parts centre on the whole row, description or not (raft-ui 0.21.1, #703); `richDescription`: a description with its own link (and inline marks); `risk` (Warning / Danger): an action row's title and leading icon in `warning-strong` / `danger-strong`, its icon 18dp (`LocalRaftListRowIconSize`, raft-ui 0.102.2, raft-design #1296; 20dp on every other row); `titleLeading`: a mark 8dp before the title on its line (an Artifact's type chip on the Artifacts home page's list row, web `ArtifactTitleLine`) |
| `RaftTable` | Table, TableScroll | Done | Rows and columns for values compared down columns: a header row in `text-footnote` bold `foreground-hint` that never wraps, cells with 12dp / 8dp of padding aligned to the top, a `line-hairline` under the header and every row but the last, `fill-subtle` under a mouse or trackpad; `RaftTableAlign.End` for numbers (raft-ui `align="right"`). Columns size as a browser's auto table layout does; `minWidth` is the least width they read at, past which the table scrolls sideways on its own (`TableScroll`). Sorting headings (raft-ui wip) and selected rows are not ported |
| `RaftDescriptionList` | DescriptionList | Done | Vertical; horizontal grid while every value fits beside its label, one column once one doesn't fit there but would on a line of its own, or the value column would be under 160dp, or a value's widest unbreakable piece (its widest chip, a badge counting whole) fits only a line of its own (raft-ui 0.75 `labelsGoAbove` plus the min-content rule of raft-design #1116, pending, the whole list at once; value 2dp under its label with no 32dp minimum, 10dp between facts), two columns at content width when unbounded; values wrap; each fact is one screen-reader item; text values copy on a long press (`raftCopyable`); `Inline` (raft-ui `direction="inline"`, the task dialog's facts row): every fact on one wrapping row, label and value on one first baseline 12dp apart, 24dp between facts, 8dp between lines, a fact at most 384dp wide (`max-w-[min(100%,24rem)]`); a label never wider than the line, a value is cut to the room beside its label (raft-ui truncates: text values are one line with an ellipsis) and goes under its label only when the label leaves under 96dp (large text); `RaftTaskStatusBadge` grows past its chip height with large text; screenshot `description_list_inline` |
| `RaftTimeline`, `RaftTimelineDetail` | Timeline (0.40, `size="sm"`, markers left) | Done | 10dp status pixel (1.5dp sticker-ink edge, 2dp radius) in a task status's colour or the neutral `presence-offline`, centred on the title's 20dp line, strung on a 1dp `line-hairline` stopping 2dp short of each pixel, on the start side (mirrored right-to-left); title `text-callout` (700 with `titleBold`), the time at the end of its line on its baseline in Space Mono 12 hint, details under both full width; title and details one line each, a cut one gets a 12dp chevron that unfolds it (web `TimelineText`, a button with expanded state); the pixel keeps the dark-mode `sticker-edge` ring; no line after the last item; screenshot `timeline` |
| `Modifier.raftCopyable`, `LocalRaftCopyHandler` | (mobile only) | Done | Long-press to copy an identifier value: `LongPress` haptic, copies the text as shown (an ellipsized value copies in full; a placeholder copies nothing) through `LocalRaftCopyHandler` (the app: host pasteboard + "Copied" toast; none: the Compose clipboard), a "Copy" custom screen-reader action (`RaftStrings.copy`). With `onClick` a tap still taps (ambient ink), without it the value keeps no press look or click action. `RaftDescriptionValue` / `Item(term, value)` are copyable by default (`copyable = false` opts out); `RaftReadOnlyField` copies its value by default (`copyText`); `RaftListRow` copies its title / subtitle when given `titleCopyText` / `subtitleCopyText` |
| `RaftPullDownPanel`, `RaftPullDownSwipe` | (none: web task dialog `TaskHeadPullDown`, slock #11722) | Done | A panel pulled down from a bar over the content under it, not modal: no scrim, what is under it stays live. Full width on `layer-canvas`, `shadow-float` under it and no edge line (a floating layer shows its level by its shadow), at most 70% of the window tall (its content scrolls inside it); slides down from under the bar with `ease-slide` over 220ms, at once with reduced motion; a swipe up its content does not take (40dp) and Escape call `onDismiss`, the caller closes it on the rest; screenshot `pull_down_panel` |
| `RaftIconTile`, `RaftStickerTile` | IconTile | Done | Tile variants and sizes; the sticker tile of the pages |
| `RaftInboxItemLeading`, `RaftInboxItemLeadingBadge` | InboxItemLeading, InboxItemLeadingBadge (`wip`) | Done | The 36dp leading slot of an inbox row (a 35dp avatar or IconTile) and the thread badge in its bottom-right corner, the same on a tile and an avatar: 14dp, 3dp radius, 1dp `sticker-ink` edge, `info-soft` over the canvas, a 2dp `layer-canvas` ring, 2dp past the slot (2.5dp past the avatar, as a presence light), `ThreadIcon` (two outlined bubbles, 1.5 stroke, raft-ui #751 / #752) at 10dp in `foreground`; hidden from accessibility. One mark per corner: with the badge, leave the presence light out |
| `RaftCodeBlock`, `RaftReadOnlyField` | CopyableCode | Done | Read-only command (wraps), the disabled-field value (one 44dp line, or `maxLines` > 1: wraps and grows from 44dp, 12dp above and below); the field's value copies on a long press (`copyText`, default the shown text; null for a placeholder); `prefix`: the container addon cell (the handle's `@`, a slug's `/`), not copied |
| `RaftSection`, `RaftSectionEyebrow`, `RaftSectionEyebrowIcon` | — (web `SectionEyebrow`, `SectionHeader`) | Done | Profile / settings section heading: `text-footnote` 700 `foreground-hint`, sentence case as written; `count` after it in Space Mono 12 hint, 6dp on; `icon`: a 16dp `foreground-hint` icon 8dp before the label (`RaftSectionEyebrowIcon` draws a `RaftGlyph` there); a section adds `titleAction` and `action` |
| `RaftFormSection` | FormSection | Done | One part of a bigger form (a side drawer's settings): `text-footnote` bold `foreground-muted` heading, an optional `text-footnote` hint line 2dp under it, the content 12dp below, `py-4`; `separator` draws the hairline between consecutive sections |
| `RaftTextField`, `RaftTextFieldAction`, `RaftTextFieldClearAction`, `RaftTextFieldAddonVariant` | Input, InputGroup | Done | Placeholder, value, focus ring on any focus (tap included), invalid, disabled, read-only (`fill-muted`, hairline, muted text); icon and text addons (`/` prefix, suffix) ring the whole group; `addonVariant = Container` (InputGroupAddon `variant="container"`, the web's `SlugInput` / `PrefixedInput`): the text addons in a `fill-muted` cell the box's height, `px-3`, behind a 1dp `line-hairline` divider, the value keeping its 12dp (screenshot `text_field_container_addon`); `trailingAction`: the button addon at the end (28dp, `foreground-muted`, pressed `fill-pressed`, named; clear with the `LocalRaftStrings` "Clear", show password, copy); `leadingAction`: the same button addon at the start (an emoji picker trigger), text 4dp after it |
| `RaftTextarea`, `RaftTextareaCounter` | Textarea | Done | Grows to `maxHeight`; counter turns bold red past the limit or when invalid; `String` and `TextFieldValue` overloads; `inputModifier` reaches the editor (focus requester, focus and IME hooks) |
| `RaftField`, `RaftFieldLabel`, `RaftFieldItem`, `RaftFieldDescription`, `RaftFieldError`, `RaftFormSection` | Field, Label, FieldItem, FormSection | Done | Label (no mark on a required field, "(optional)" from `LocalRaftStrings` after a space, a full-width （可选） straight after the label (screenshots `field.optional-marker.*` in :shared), sm / md, at its style's full line height); `labelTrailing`: a switch or text link at the end of the label row (centred, 8dp, own name; the label takes one line); `RaftFieldItem` (sm / md, matching its label) puts a checkbox, radio or switch 8dp before its label, centred on the label's first line; the label names the control and a tap on it works the control; help or error line; `descriptionPosition = BelowLabel` (web ActionCardChoiceField): the description under the label, above the control, kept beside an error, which stays under the control (screenshot `ds.field.description-below-label`); `reserveMessage` (web StableField): that line is always there (16dp), its label row one label line tall, and `counter` at its end: stack such fields 4dp apart; through `LocalRaftFieldState` the control is invalid, named by the label (with `LocalRaftStrings.required` after it on a `required` field: "Name, Required", `raftFieldSpokenName`) and carries the error in semantics; the error line is a polite live region |
| `RaftSaveStatus`, `RaftSaveStatusState`, `rememberRaftSaveStatus` | SaveStatus (wip, 0.54.0) | Done | The result line of a setting that applies at once: always one `text-footnote` line (18dp) tall, so its result never resizes the card or moves a switch; Saved = 12dp `circle-check` 4dp before "Saved" (`RaftStrings.saved`) in `foreground-muted`, polite live region; Failed = the message in `danger-strong`, assertive, wraps. `RaftField(saveStatus =)` puts it 4dp under the control before the description, `RaftListRow(saveStatus =)` 4dp under the description. `rememberRaftSaveStatus()`: `saving()` / `saved()` (clears after 2s) / `failed(message)` |
| `RaftCheckbox`, `RaftCheckboxRow`, `RaftCheckboxIndicator` | Checkbox, CheckboxIndicator, FieldItem | Done | Unchecked, checked (ink block), indeterminate, focused, disabled; the row toggles as a whole, the box on the label's first line even when it wraps. `RaftCheckboxIndicator` is the box alone (no role or focus) for a row that owns the semantics, square or `Circle` (an ink disc with the check, not a radio dot) |
| `RaftRadio`, `RaftRadioGroup`, `RaftRadioRow` | RadioGroup | Done | Ring with an ink dot; rows with descriptions (reset-agent list) |
| `RaftSwitch` | Switch | Done | Off, on (`selected` sticker, die-cut in dark), focused, disabled off (grey), disabled on (the on look at 60%); the knob slides; `label` names it (pass the row's title) |
| `RaftTabs`, `RaftTab`, `RaftTabStrip` | Tabs | Done | Default (sticker, 44dp touch target) and underline; the panel strip scrolls without clipping the sticker or ring, scrolls the selected tab into view (its own scroll only, never the page around it) and fades an edge with more tabs past it. No drag-reorder |
| `RaftPaneGridColumnHead`, `RaftPaneGridHeadAction`, `RaftPaneGridHeadLabels`, `raftPaneGridHeadShownActions`, `RaftPaneGridExpand`, `RaftPaneGridColumnControls` | PanelHeader (web ChannelSideCard, headFit, ColumnOverflowMenu, RowExpandAction, RowTabs; #189 rules 4 to 7) | Done | A pane grid column's head, one order for every column: an optional lead (a stacked cell's fold chevron), the `text-headline` title (or the row tabs in its place, `RaftTabStrip(inHead = true)`, where the row makes columns tabs in this column), its own actions, ⋯ (the actions that don't fit, the last first, then its commands: Move Left / Move Right), Expand / Restore, Close. ⋯ never folds and shows only with something in it; Expand and Close fold into it (Expand first) only where the title would otherwise drop under its 32dp floor (44dp touch buttons in a 160 column; the web has no such step, its title shrinks to nothing); the title's node always carries the whole title; Expand only where the row has more than one column, or on the column expanded. Bar buttons of the input in use (44 / 28), `headHeight` tall with a `line-seam` under it. `RaftPaneGridExpand`: the region expanded fills the row, every other column at 160 (rule 5). Screenshots `pane_grid_heads`, `pane_grid_head_tabs`, `pane_grid_expanded` |
| `RaftSegmentedControl`, `RaftSegment` | SegmentedControl | Done | `fill-muted` track, sticker segment, counts, full width with weights (on its own line); segments never shrink, but the track shrinks to its row and the segments scroll sideways inside it, the selected one kept in view (raft-ui 0.23); by touch a segment takes taps 6dp past it above and below (44dp at 32), never sideways, and only inside a track that scrolls (raft-ui 0.70); `selectionPosition`: the track draws the yellow sticker at a fractional position (its edges interpolated between two segments), for a switch over content that follows the finger |
| `RaftSegmentedPager`, `rememberRaftSegmentedPagerState`, `Modifier.raftSegmentedPagerSwipe` | (SegmentedControl's content on a phone) | Done | A segmented switch (header slot) over a `HorizontalPager` of its views that follows the finger (#proj-mobile:#257, an agent's Activity: Overview / Raw Log / Subagents): the switch's sticker slides with the drag (`selectionPosition = { state.position }`), a release snaps by velocity or past halfway with the tab pager's snap fling, a tapped segment slides in (`ease-slide`, 300ms; at once with reduced motion). The caller owns the selection (`selectedIndex` / `onSelectedIndexChange`, reported halfway through a drag), as with `TabPager`. Segments first: only at the first or last does a drag reach the enclosing tab pager (released before it may claim; a child scroller's leftover, such as a swipe on the switch's track, moves the segments first). On an iOS back-swipe host a back drag from the leading 40dp strip (`RaftBackSwipeEdgeWidth`) is never claimed, so the host's pop takes it. Only the visible pages are composed |
| `RaftToggleGroup`, `RaftToggleGroupItem` | ToggleGroup | Done | Same item as a segment; a toggle button (on / off), not a switch |
| `RaftSelectTrigger`, `RaftSelect` | Select | Done | Value / placeholder, pressed, focused, invalid, disabled; field type inside a `RaftField`; read as a drop-down list with its label, value (or placeholder) and expanded state; the list is a dropdown menu exactly as wide as the trigger, and focus returns to the trigger after a keyboard pick; `optionEnabled` greys out options that cannot be picked (raft-ui `SelectItem disabled`); `fit` (raft-ui 0.95.1 `SelectTrigger fit`, a select at a settings row's end): as wide as the longest option label and the placeholder, `RaftSelectFitMinWidth`..`RaftSelectFitMaxWidth` (176..320dp), the same whichever value is chosen, ellipsis past 320dp; `optionLeadingIcon` (raft-ui `SelectItemLeading`, 16dp `foreground-muted`) and `action` (`RaftSelectAction`, raft-ui `SelectActionItem`: a last row after a separator that runs without picking, e.g. "New section"); golden `select_popup_actions_*` |
| `RaftCombobox`, `RaftMultiCombobox`, `RaftComboboxSheet`, `RaftMultiComboboxSheet`, `RaftComboboxPopover`, `RaftMultiComboboxPopover`, `RaftComboboxPicker`, `RaftMultiComboboxPicker`, `raftComboboxPickerInPlace`, `RaftComboboxChipsTrigger`, `RaftComboboxOption`, `raftComboboxFilter`, `RaftComboboxSheetThreshold` | Combobox, ComboboxSelect (0.10.3) | Done | One or a few of many values, with search. Single: the field Select's trigger (`RaftSelectTrigger`, field type, label, error and invalid inside a `RaftField`); multiple: the same frame holding 28dp `fill-muted` chips (footnote semibold) that wrap, each with a 22dp remove button ("Remove Bugen"). Where the list opens (raft-ui team): a pick of at most `RaftComboboxSheetThreshold` (10, raft-design Select "one of up to 10 values") opens the Select's anchored list (no search, no keyboard; keyboard navigation and focus return as `RaftSelect`); more opens the search: on a phone a bottom sheet (`RaftSheet`'s window and surface, titled by the label, full height) with the menu's search row at its top, not focused, so the keyboard comes up only on a tap; on a wide window (`RaftScale.Wide`, the app's wide layout from `RaftScale.WideMinWidth`, where a dialog is centred too; #306) in place, the Combobox popup under the field as on the web, as wide as the trigger (at least 220dp), the search row at its top and the rows scrolling past 256dp, untitled (the field's label is above it) unless `onClear` puts the title and Clear in its header, with no Done for `RaftMultiCombobox`; `create` (a value typed that is not an option) and `RaftMultiCombobox` always take the search, and with `create` the search row is focused on open and the first row offers "Use “text”" (+ glyph) unless the text is exactly an option's label. Rows keep the menu's metrics (36dp, callout medium; chosen bold + check; `brand-soft` highlight; optional leading icon / avatar and a caption description line, or without one an `identifier` line: the stored id, e.g. a model's `provider/modelId`, `text-mono-meta` `foreground-hint`, one line truncated, not announced, as web RuntimeChoiceCombobox), `text-caption` bold group labels, the caller's empty line ("No models match \"zz\"", a polite live region), Done for multiple, an optional Clear (28dp text button) at the end of the title. Search is `raftComboboxFilter`: every word of the query, ignoring case, in the label, the identifier or a keyword. A single pick or a create closes the list; multiple stays open; Back and a tap outside close. Trigger: a drop-down list with label, value(s) and expanded state; each option one focus stop, selectable, with its selected state. `RaftComboboxSheet` / `RaftMultiComboboxSheet`: the same sheet for a trigger of the caller's own (a filter chip), shown while composed, with the caller's query. `RaftComboboxPopover` / `RaftMultiComboboxPopover`: the web Combobox popup for a trigger of the caller's own, at any number of options (the search filters, artin 2026-11-02): placed next to the trigger like `RaftDropdownMenu` (4dp below, flips, clears the keyboard), `RaftComboboxPopoverWidth` (220dp) wide, ComboboxHeader (caption-bold title, optional Clear) over a hairline, the menu search row (never focused on open), then the filtered rows in a lazy list scrolling past 256dp (hundreds of rows compose only the ones in view; the menu's keys still reach every row, scrolling one out of view to it); a single pick closes it, a multiple pick keeps it open (no Done). While its search has focus or the keyboard is up, its trigger clipped out of view (the keyboard shrinking a centred dialog under the field) does not close it. `RaftComboboxPicker` / `RaftMultiComboboxPicker`: a caller's own trigger opening the search where `RaftCombobox` opens it (`raftComboboxSearchPresentation`: the popover on a wide window, the sheet on a phone), composed in the trigger's `Box`, shown while `expanded` (Tasks' and Artifacts' filters, the task head's assignee); `raftComboboxPickerInPlace()` is that decision, for a page that holds a phone's sheet away from its trigger |
| `RaftChoicePicker`, `RaftChoicePickerSheet`, `RaftChoicePickerSheetSurface`, `raftChoicePickerVariant`, `RaftChoicePickerRadioMax` | RadioGroup / Select / ComboboxSelect by count (raft-design picker rule) | Done | One value, drawn by how many options there are, counting every option (a "Hosted" choice too): at most `RaftChoicePickerRadioMax` (5) a `RaftRadioGroup` of `RaftRadioRow`s with each option's description under its label; at most `RaftComboboxSheetThreshold` (10) a Select whose trigger (`RaftSelectTrigger`) opens a bottom sheet listing the options with their descriptions and no search row (on a phone a Select is a sheet); more the sheet with the search row (ComboboxSelect). Disabled options grey out in every variant. `RaftChoicePickerSheet` is the same sheet for a trigger of the caller's own (the Artifact viewer's version line), searchable only past `RaftComboboxSheetThreshold`. `RaftChoicePickerSheetSurface` is the sheet without its window, for fixtures. Grouped options (`RaftComboboxOption.group`) list under their heading in every variant, radios too; in the sheet a `RaftMenuSeparator` goes between groups, never under a heading (Raft DS Select). `RaftComboboxOption.badge` draws `RaftExperimentalBadge` (raft-ui `Badge.Experimental`: solid `success`) after the label in the list, the radios and the trigger; `triggerLabel` is what the closed trigger says when a heading already says part of it. `listAction` (`RaftComboboxListAction`, raft-ui `SelectActionItem`) is a last row after a separator in the sheet (under radios, the same row flush with the radio rows and their headings) that runs without picking and keeps the sheet open (the runtime picker's Show All Supported). Goldens `choice_picker_*` (`choice_picker_grouped`) |
| `RaftChoiceList`, `RaftMultiChoiceList`, `RaftChoiceListItem`, `RaftChoiceListGroup`, `RaftChoiceListDefaults` | ChoiceList (`wip`, raft-design #767 / #772) | Done (single; `multiple`) | An always-open list to choose one of any number of items when choosing is the dialog's main content (where to move an agent): a `layer-card` frame with a hairline border, rows with the radio circle, the name (`text-subhead` 600) and up to two description lines (`text-footnote` `foreground-muted`, each cut off on its own line, colour inside a line is the caller's), and an optional `action` at the row's end (a 32dp ghost icon button) outside the row's selectable node. Above 5 items a search field shows and the rows scroll inside the frame past 288dp; the chosen row stays first while searching, with the caller's no-match line under it; no items show the caller's empty line. `RaftChoiceList` reports every tap on a row to `onItemClick`, the chosen row's too (a question card moves on when its answer is tapped again), and `invalid` turns the frame `danger-strong` (disabled wins). `RaftMultiChoiceList` is `multiple`, `search="always"` by default (Add Member) or `search = RaftChoiceListSearch.Auto` (above 5 items only, its text cleared when the field goes), `lazy = false` for a plain column inside a form that scrolls (as tall as its rows; it scrolls past 288dp only with the search field or `fill`), and `invalid` too: a checkbox per row, an item `media` (avatar) and `labelTrailing` (App badge), `groups` headings (`text-caption` bold `foreground-hint`), a `footer` row past a seam that does not scroll, `fill`, and the caller's search text and `matchedValues`. `RaftChoiceList` takes the same `groups` headings (Pi's Add Provider). Goldens `choice_list_*`, `choice_list_grouped_*`, `choice_list_multiple_*`, `ds.choice-list.form` |
| `RaftPickerTriggerButton` | PickerTriggerButton | Done | Rest (seam ring), applied filter (`info-soft`, no border), pressed, focused, invalid, disabled; 44dp touch target. A bounded width ellipsizes the label (web `truncate`, the icon and chevron kept); an unbounded one (a scrolling filter row) shows the whole label. `size = Chip` (mobile addition): the same trigger at the editable task-status chip's box (22dp, chip radius, 7dp ends, 12/16, 12dp chevron), for a value picker beside a `RaftTaskStatusBadge` (task conversation Assignee next to Status, as web InlineBadgeEditor draws both as 22px chips) |
| `RaftFitToolbar` | FitToolbar (wip), slock `listToolbar.ts` | Done | The toolbar over a list: `[scope] [search] [filters] [display] [secondary] [⋯ More] [primary or split]`, the search filling the line. Measures every part in each form and gives way in the web's order until the line fits: display labels → filter labels → filters to a scrolling second line (`wrap`) → secondary labels → primary as + → scope as a Select → display and secondary into ⋯ More (shown only then) → the search as its icon button, which opens the field over the scope. The search keeps min(its icon and whole placeholder, 120dp), the placeholder cut after a whole word as `Search…`. 49dp line with a finger, 44dp with a mouse, the seam under it; at most two lines. Parts are data (`RaftFitToolbarScope`, `RaftFitToolbarSearch`, `RaftFitToolbarChoice`, `RaftFitToolbarAction`, `RaftFitToolbarPrimary`, `RaftFitToolbarView`); a choice may bring its own `menu` (several values with checkboxes, or a sort's key and direction in one list), or `onOpen` for a filter whose picker the page draws itself (a searchable pick), with `popup` composing that picker in the trigger's own box while the filter shows (never in a measuring pass), so it hangs from the chip (`RaftComboboxPicker`); `filtersEnd` pins Clear all after the filters (× once they give way); `view` is the Cards / List switch after the display controls, icons alone from the first step, a headed choice in ⋯ More; the step choice is pure (`raftFitToolbarStep`, unit-tested) |
| `RaftFilterChip` | (none: slock ThreadsInbox `ActiveFilterChip`, PickerTriggerButton applied look + ComboboxChipRemove) | Done | The applied filter beside its trigger: `info-soft`, 32dp, control radius, optional 14dp icon, footnote semibold label that truncates, a 24dp × (`foreground-hint`, pressed `fill-pressed`) named by its remove label; by touch the × takes taps 10dp above and below it, 6dp toward the label (the gap, not the label) and 14dp toward the end (raft-ui 0.73 FilterChipRemove), so keep the next control 16dp after the chip |
| `RaftDropdownMenu`, `RaftMenuSurface`, `RaftMenuItem`, `RaftMenuLabel`, `RaftMenuSeparator`, `RaftMenuSearchField` | DropdownMenu, Select popup | Done | Hugs its rows (`IntrinsicSize.Max`, at least 240dp, capped at the safe area's width less 8dp each side as raft-ui 0.106.1 `max-w-(--available-width)`: so rows must answer intrinsic measurement, no `LazyColumn`, `RaftDescriptionList` or other subcomposed content unless a fixed `width` is passed); highlight `brand-soft`, current value bold + check, shortcut, a trailing icon (`trailingIcon`, a link's ↗), a footnote second line (`description`, a disabled item's reason), disabled, an in-row top hairline (`divider`, CSS `border-t` inside the 36dp); the search row (16/24) takes the inset focus outline; keyboard: first row focused on open (or `initialFocus`, a search row to type in, however it opened), arrows, Home / End, type-ahead; kept inside the safe area and above the keyboard; placed as raft-ui 0.106.2's list popups: below its anchor, shrunk to the room there (scrolling) while that holds `popupListMinHeight` (188dp by touch, 178dp with a mouse) or the whole menu, else above under the same rule, else beside the anchor at its end side (start side without room, top level with the anchor), and where it fits beside on neither side, over its anchor in the side with more room as before (`raftListPopupPlacement`); closes when its anchor is scrolled out of view, except while `typing` (its search row focused, the keyboard up for it); start-aligned to its anchor, or end-aligned with `alignEnd` (raft-ui `align="end"`); rows past the height cap scroll (raft-ui 0.106.0 `MenuScroll`): the 4dp padding is on the scrolled rows (a cut row runs to the surface's edge), the cut edges fade over the px left there up to 24dp (`raftScrollFadeY`), the overlay scrollbar shows while they scroll, and a row the keyboard moves to is kept 24dp clear of the edges (`scroll-py-6`); a menu that fits draws as before |
| `RaftPopoverSurface` | Popover (`PopoverPopup`) | Done | The popover layer of the menus (`layer-popover`, container radius, `line-seam` ring, `shadow-float`): 300dp and 16dp padding by default (Popover rules); `width = null` takes the room it is given (at least 220dp, no intrinsics, so lazy content may go in); `contentPadding`, flush `header`. Surface only: positioning is the caller's |
| `RaftPreviewCard`, `RaftPreviewCardPopup`, `RaftPreviewCardState` (+ `rememberRaftPreviewCardState`), `Modifier.raftPreviewCardTrigger`, `RaftPreviewCardSurface`, `RaftPreviewCardHeader`, `RaftPreviewCardTitle`, `RaftPreviewCardSeparator`, `RaftPreviewCardDescription`, `RaftPreviewCardActions`, `RaftPreviewCardDefaults`; item card: `RaftPreviewCardBody`, `RaftPreviewCardEyebrow`, `RaftPreviewCardItemTitle`, `RaftPreviewCardMeta` (+ `RaftPreviewCardDetail`, `raftPreviewCardDetailSeparators`), `RaftPreviewCardItemActions` (+ `RaftPreviewCardButton`, `raftPreviewCardButtonLayout`) | PreviewCard (Base UI PreviewCard; the web @mention's `delay={200} closeDelay={120}`, `sideOffset={6} collisionPadding={6}`) | Done | The read-only hover card (profile of a person or an agent): 300dp, the popover layer (`layer-popover`, `radius-container`, `line-seam` ring, `shadow-float`). Opens after a mouse / trackpad pointer rests on the trigger 200ms (a finger or a pen never opens it; the trigger's taps and hover are untouched), stays open while the pointer is on the trigger or the card, closes 120ms after it left both (time to cross the 6dp gap); a click on the trigger, a click outside, a wheel scroll, a moved anchor (the list scrolled) and Escape (from the platform or with focus in the trigger) close it at once, and it opens again once the pointer has left the trigger and comes back. Below the trigger, start-aligned, 6dp away, above without room, 6dp inside the safe area (`raftMenuPosition`); not focusable, no scrim. `RaftPreviewCardPopup(state, anchor)` + `state.setTriggerHovered` is for a trigger inside a text (an @mention span: `anchor` is its rect in the text's layout). Parts as raft-ui: header (large avatar + 12dp + name and lines, `px-4 pt-4 pb-3`), title (headline, one line), hairline, description (callout `foreground-muted`, one line), up to two `Md` buttons at the card's end, frameless first, the bordered one last (raft-ui 0.58, #939); every part keeps 12dp under it, the surface adds 4dp (`last:pb-4`). Item card (raft-ui 0.58 `size="item"`, raft-design #939; web App link card v2, slock #12361): `RaftPreviewCardDefaults.ItemWidth` 400dp (a profile and a card that asks for one step keep 300dp; a phone popover takes the window less its margins); body (`px-4 pt-4 pb-3`, 6dp gap) with the mono id line, the title (headline, up to 2 lines, the whole title in a tooltip only when cut), the details row (a neutral soft Badge for the state, never a status colour; details apart by "·", none next to the chip; a warning line in `warning-strong`; wraps); the buttons by `raftPreviewCardButtonLayout`: the app's first two actions on one row at the end (with none, its first link), frameless first, the bordered last, everything else (reads, other links, further actions) in a ⋯ More menu to their left, in the app's order, end-aligned; links out of Raft end in ↗. Differences from the web: on a phone the popover covers the chip that shows the app icon and opens the link on the web, so the item card footer leads the app name with the app's 16dp icon (4dp gap, centered on the text line), the phone popover's title is tappable to open the item (closing the card first and using the same in-app routing as a block card's title; tapping the body or empty space still does nothing), and links to the item stay in ⋯ rather than taking an empty button row (`linkTakesEmptyRow = false`, matching block cards; `connect_account` keeps its Connect button in the row since its title is not tappable). The footer stays the caller's; the arrow is not ported. Android only: the popup keeps room for its shadow (`RaftPopupInsets`) |
| `RaftDialog`, `RaftDialogSurface`, `RaftDialogHeader` | Dialog | Done | sm 400 / md 448 (default) / lg 640 / wide 896 (wide keeps `min(760dp, window - 32dp)` of height, its body filling it; raft-ui's `DialogNav` is not drawn), title, ×, description, body, footer (one row at the end, Cancel first and the commit last; stacks full width, the confirm on top, only when it doesn't fit, raft-ui #673; stacked, a ghost Cancel takes the `default` frame, #727, `LocalRaftButtonsStacked`, also in a sheet's actions); `footerNote` (raft-ui `DialogFooterNote`, lg / wide only, at most 40 characters): one muted footnote line at the footer's start, above the buttons when they don't fit beside it; dialog radius 16. `RaftDialogHeader` is the title row (title, description 6dp under it, × named by `LocalRaftStrings`) on its own, for a surface whose body the caller lays out. Cancel or a minor action in the footer (an announcement's "Not Now" too) is a `Ghost` button, never an underlined link |
| `RaftSheet`, `RaftSheetSurface` | Drawer (bottom sheet) | Done | Top radius 16, the grab handle (raft-ui 0.57.2: every bottom sheet; the header starts 8dp under it), stacked actions, slides up; optional header × (DrawerClose: `showClose` / `onClose`) and `rowActions`, two actions side by side (the web Select Text sheet's Copy and Quote, `DrawerActions className="flex-row *:flex-1"`); goldens `sheet_close_row_actions_*` |
| `Modifier.raftScrollbar`, `RaftScrollbarTrigger`, `RaftScrollbarSize`, `RaftScrollbarDefaults` | ScrollArea (0.60, raft-design #952) | Done | Overlay scrollbar over a `verticalScroll` (`ScrollState`, put it before `verticalScroll`) or a `LazyColumn` (`LazyListState`, length estimated from the laid-out rows); takes no room: a thumb in `foreground` 42%, 7dp (`Small` 5dp), 3dp from the end edge, at least 24dp, no track; fades in 120ms while scrolling (`Hover`, the default, also while a mouse is over it; `Scroll` only while scrolling; `None` always) and out over 400ms 600ms after. `railTop` / `railBottom` = `railInset`. Used by dialog and sheet bodies, the combobox and choice lists, and the Home sidebar list (`Scroll`); golden `scroll_area_scrollbar_*` |
| `Modifier.raftMaskFadeX`, `RaftMaskFadeLength` | ScrollArea `mask-fade-x` (`data-overflow`) | Done | A sideways scroller's content fades out over 24dp on each side with more beyond it (`ScrollState` overload, or `start` / `end` flags; RTL follows); offscreen `DstIn`, so only the content fades. Put it before `horizontalScroll`. Used by the Computers rack's agent slot strip; golden `scroll_area_mask_fade_x_*` |
| `RaftWindowDialog`, `RaftWindowDialogProperties`, `RaftTheme.scrim` | (window) | Done | The one platform window under every dialog, sheet and modal: back-swipe block, edge to edge, the theme scrim (or none, for content that draws its own), system bars that follow `RaftTheme.isDark`, and (on Android/Desktop) a shared `RaftToastHost` overlay on top so toasts draw above open dialogs/sheets without duplicating |
| `RaftDrawer`, `RaftDrawerSurface`, `RaftDrawerDefaults` | Drawer (bottom sheet) holding a panel of the caller's own (web `<DrawerContent>` with a whole panel, as the assistant's otter panel on a phone) | Done | `RaftSheet`'s window (scrim, slides up, Back and a scrim tap close, never under the status bar) with a bare surface: `layer-popover`, top radius 16, `line-seam` ring, 82% of the window tall (web `--drawer-content-height: 82vh`) and at most 448dp wide; the grab handle on top (raft-ui 0.57.2), then the content, which draws its own head and close control. `clearNavigationBar = false` leaves the home indicator and the keyboard to the content (a conversation whose composer pads for them). With a `RaftDrawerState` it has snap points (raft-ui Drawer `snapPoints`): it opens at 82%, the grab handle and any `Modifier.raftDrawerDragArea()` (the panel's head) drag it, and it settles at the nearest stop or the next one in a fling's direction: the whole window under the status bar, 82%, or closed; the scrim fades as it is dragged toward closed. Without a state it stays at 82% with no swipe (as `RaftSheet`). `fill = RaftDrawerFill.Canvas` fills it with `layer-canvas` for a panel on the canvas (one opaque layer from the handle down); golden `drawer` |
| `RaftDialogSheet`, `RaftDialogSheetSurface` | Dialog, "On a phone" (2026-10-21) | Done | A phone dialog with a long list, several fields or steps: as tall as its content and at most 90% of the window (a longer body scrolls inside; a change of height slides over `RaftMotion.ResizeMillis`, 200ms), top radius 16, slides up; 56dp head with × at the start, the title and the one commit button (32dp, primary) at the end (none for a null `commitLabel`, a view that commits nothing; `commitIcon` leads its label, as the web keeps its icon there; `commitLoading` shows the button's spinner while the commit runs, as the web's `loading` Save), a seam under it, no footer; the content takes its own height up to the cap (don't fill it: `fillMaxSize` or a `weight(1f)` spacer holds the sheet at 90%). `footerLink` (`RaftDialogSheetLink`) is the web's `DialogSheetFooterLink`: on a phone a full-width outline button (32dp, 44 to tap) at the end of the body, in the centred footer a muted link at its start (screenshot `ds.dialog-sheet.fit`). A tap on the scrim does not close it; × and Back do; `closeEnabled = false` disables × (and the centred Cancel) while a commit is in flight (web `closeDisabled`). From a step's second page `onBack` puts Back where × was, with no × beside it (raft-ui `DialogSheetBack`, stdrc 2026-10-22). The centred footer keeps Cancel with or without a commit button; `footerStart` fills the footer's start (a question card's "Submitted · Undo") and `cancelVisible = false` leaves Cancel out (screenshot `ds.dialog-sheet-centered.footer`) |
| `RaftSideDrawer`, `RaftSideDrawerSurface`, `RaftSideDrawerDefaults` | Drawer from the side (`swipeDirection="right"`, web ChannelSettingsSheet) | Done | A settings panel on the window's end, its full height, at most 420dp wide (all of a phone), sliding in from the end (240ms); 56dp head with a seam under it and one line of content: the title, an optional same-line trailing item (`titleTrailing`, e.g. a muted mono `#name`; no subtitle row) and the ghost × at the end; the body fills the rest (`BodyPadding`, `px-5 py-4`); an optional footer over a seam with the buttons at the end (ghost Cancel, the commit), `px-5 py-3`. × and Back close it; a scrim tap too unless `dismissOnScrimTap` is false (unsaved edits). The app shows it through `RaftUnifiedSideDrawer` (its dialog window) |
| `RaftHaptics`, `rememberRaftHaptics` | (platform) | Done | The app's one haptic vocabulary (task #50, as Telegram): `longPress` (a menu opens, a drag lifts), `threshold` (a gesture crosses its trigger), `tick` (a dragged item takes a slot), `result` (an unseen outcome); Android `HapticFeedbackConstants`, iOS `UIFeedbackGenerator`, none on desktop. Plain taps, sending and scrolling stay silent |
| `RaftToast` | Toast | Done | HUD surface (title only, `intent` icon 16dp: Info / CircleCheck / TriangleAlert, an avatar in its place, action with a 44dp touch target, description) and the pages' foreground banner on the popover surface |
| `RaftToastHost`, `RaftToastHostState`, `LocalRaftToastHostState`, `LocalRaftToastAvoidanceActive`, `RaftToastBottomInsetProvider`, `Modifier.raftToastAvoid`, `RaftToastAvoidBottom` | ToastProvider + ToastViewport (`bottom-center`, stacked) | Done | One host per window (ui-cmp `RaftCmpToastLayer`), above the page and its in-tree dialogs. `limit` 1: a new toast replaces the one on screen (closed, not queued); the same message again restarts the newest toast's timer instead of stacking. Timeout 5s, 8s with an action or for an error; hover or a press pauses every timer; `handOffTo` transfers live toasts across hosts keeping remaining timeout, held height, and `appearAtOnce` (no entry slide replay). Bottom centre, at most 384dp, 16dp from the sides inside the horizontal safe area; at every width 16dp above what holds the bottom (`raftToastAvoid` via `onPlaced`: composer, footers; `RaftToastAvoidBottom`: a host-drawn or sliding bar; gated by `LocalRaftToastAvoidanceActive`, false on inactive pages and separate `RaftWindowDialog` windows; the highest of them), else the bottom of the window (raft-design #1217), and never lower than 16dp above the bottom safe/keyboard inset (`RaftToastBottomInsetProvider`, defaulting to `WindowInsets.safeDrawing`), resolved synchronously in placement. Slides up 220ms on `ease-slide` (none with reduced motion), swipes away down or right (40dp), the action closes it; polite live region (error assertive), dismiss accessibility action. `limit` > 1 stacks newest at the bottom, 8dp apart (the expanded stack). Goldens `toast_host_*` |
| `RaftMessageListJumpControls`, `RaftMessageListJumpPill`, `RaftMessageListJumpPillGroup`, `RaftMessageListJumpPillDismiss` | MessageList > Jump controls (wip) | Done | One pill for every jump (Back to Bottom, N New Messages, Next / Earliest Unread Thread (N)): Button `outline` / `md` (32dp, 1.5dp `line-strong` on `layer-card`, control radius, 13/18 bold, 16dp arrow, 12dp padding both sides), pressed `fill-pressed`, 44dp touch target. The group joins a dismiss (32dp square, no start edge, 16dp ✕ in `foreground-muted`, `foreground` pressed, its touch target reaching past its end only) on the pill's end edge. Controls: centred, 12dp from the list's bottom (or top) edge and sides; one row 8dp apart while it fits, else stacked 12dp apart with the first pill nearest the edge. No shadow, no animation |
| `RaftMessageAttachmentCard`, `RaftMessageAttachmentAction`, `RaftMessageAttachmentCardDefaults` | MessageAttachmentCard, MessageAttachmentAction | Done | A file on a sent message: 176 x 80dp on `layer-card`, 1dp `line-hairline` edge, container radius, `py-2 pr-1.5 pl-2.5`; title row = the caller's type chip slot, 6dp, the name in callout semibold (one line); bottom meta line in Space Mono meta `foreground-hint`: the kind truncates, " · size" and " · [message-square 12] N" comments keep their width, the actions at the end (24dp ghost icon buttons, 16dp icon, no tooltip). `loading`: an xs spinner in the actions' place; `failed`: `danger-strong` edge; press / hover `fill-medium` over the card (screenshot `message_attachment_card`) |
| `RaftComposerAttachment`, `RaftComposerAttachmentFile`, `RaftComposerAttachmentImage`, `RaftComposerAttachmentOverlay` (+ `RaftComposerAttachmentPhase`), `RaftComposerAttachmentRemove` | Composer > attachments (ComposerAttachment*) | Done | The tray's tiles: file 176 x 64dp and image 64dp, `fill-muted`, hairline edge, control radius; file title footnote 13/18 semibold on one line over a Space Mono meta line in `foreground-hint`, 16dp icon in `foreground-muted` 10dp before them. The overlay goes over any tile, file or image, as on the web (MessageInput): checking, uploading and finishing take `layer-card` at 80% with a small spinner centred over the label 4dp under it in Space Mono meta bold `foreground` ("Checking file…", "Uploading", "42%", "Finishing upload…"); a known percent runs a 4dp bar inset 6dp from the sides and bottom (2dp radius, `layer-card` track, `info` fill, 4% floor), held filled at 99% while finishing. Every overlay label stays inside its tile: at most two lines (fewer when the tile holds fewer), wrapped between words or CJK characters, "…" past the last, and shrunk (not below 9sp) when one word is wider than the tile. Failed: `layer-card` at 90% inside a 1dp `danger-strong` edge with "Upload failed" centred in caption semibold `danger-strong`, and on mobile the underlined action ("Retry") under it, which a tap on the tile does. Remove: 20dp sticker-radius square overhanging the top-end corner 6dp, 1.5dp `line-strong` on `layer-card`, 12dp ✕, pressed `fill-pressed`, focus ring, disabled, 44dp touch target, always shown (no hover on a phone). The tray keeps 6dp of room above and after its tiles (`RaftComposerAttachmentRemoveOverhang`) |
| `RaftMessageActionCard`, `RaftMessageActionCardHeaderDescription`, `RaftMessageActionCardHeaderMeta`, `RaftMessageActionCardNotice`, `RaftMessageActionCardProperties` / `RaftMessageActionCardProperty`, `RaftMessageActionCardHint`, `RaftMessageActionCardScopeList` / `RaftMessageActionCardScope`, `RaftMessageActionCardActions` | MessageActionCard (+ Header, HeaderIcon / Title / Description / Meta, Status, CollapseTrigger, Content, Notice, Properties, Hint, ScopeList, Actions) | Done | At most 440dp, `layer-card`, hairline edge, container radius. Header top-aligned: the icon in a 27dp `fill-muted` tile (`zap` by default), the title in subhead bold with an optional line under it (what happened, led by an ink check on a done card, or why the reader can't act; visible while folded; or the card's time alone in Space Mono meta `foreground-hint` tabular, HeaderMeta, screenshot `message_action_card_header_meta`), the status word led by its tone's 9dp pixel, the 27dp chevron toggle (only with `onExpandedChange`). The content folds (200ms); a folded card closes 12dp under its header. Notice: `fill-muted` block, never a warning colour. Properties follow DescriptionList's rule (raft-ui 0.75): a 88..160dp label column while every value fits beside it, label over value once one doesn't (no value minimum or padding, 10dp between pairs) (`twoColumns` overrides). Hint: the agent's reason as a 2dp `line-seam` quote under its label. Permissions scroll past 164dp. Actions bottom-right, 8dp apart, wrapping, an optional note on their left; the confirm is a default (ink-outline) `RaftButton`, never pink |
| `RaftMessageImageGallery`, `RaftMessageImageFrame` (+ `buildRaftMessageImageGalleryRows`, `raftMessageImageSingleSize`) | MessageImageGallery (+ Item, Overlay, Preview; `message-image-gallery-rows`) | Done | The inline images of a message within `min(360dp, available)`: a lone image keeps its proportions (at most 416 x 288dp, 176dp at 4 / 3 when its size is unknown) with the container radius; otherwise rows of one or two (128dp, 144dp at a full 360dp) and of three (two across, 112 / 128dp), 4dp apart, control radius. Every cell: `fill-muted`, 1dp `line-hairline`, cover or contain fit; press dims 5%, focus inset ring; `pending` (an image still sending) dims to 70% under an `md` inverse spinner. The hover download action is not drawn (touch). The host draws the image and its failed state; screenshot `message_image_gallery` |
| `RaftMessageReaction`, `RaftMessageReactionAdd`, `RaftMessageSavedIndicator` | MessageReactionChip (+ Glyph, Count), MessageReactionAddButton, MessageItemSavedIndicator | Done | Reaction chip: 24dp, `rounded-chip`, 7dp each side, a 16dp glyph slot (the app's emoji sprite) 4dp before the count in Space Mono `mono-meta` bold tabular ink; rest `fill-muted`, yours the solid `attention-soft`, failed `warning-soft`; press or mouse hover `overlay-medium`; focus ring; the count bumps for 180ms when it changes (`reactionCountKeyframes`); count 0 shows the emoji alone. With `onClick` a toggle (on while yours); without, it only draws and the host owns tap and long press. Add chip: 24dp, 6dp each side of a 16dp `plus` in `foreground-muted` on `fill-muted`, named. Saved marker: 24dp (the reactions' height), `rounded-chip`, `fill-muted`, a filled 14dp bookmark in ink before `footnote` bold `foreground-muted` (0.56, #923); screenshot `message_reaction` |
| `RaftMessageReactionTooltip` | MessageReactionTooltipContent (+ Names, Name, NameText, Separator, Meta) | Done | Who reacted, around a reaction chip: `RaftTooltip`'s HUD bubble and caret, under the chip with its start edge on the chip's, 4dp below (web `side="bottom" align="start" sideOffset={4}`; above without room), max 280dp. Names (the caller caps them; web: 5, "You" first) truncate at 112dp and wrap within 240dp, 20dp lines 2dp apart, footnote medium; the comma (0.3em after it) and the "+N more" meta in `foreground-on-hud` at 70%. No names: `emptyContent` alone (web: the emoji). The host's `open` (a long press) until a tap elsewhere; a mouse hover opens it too. No semantics of its own; screenshot `message_reaction_tooltip` |
| `RaftMessageItemToolbar`, `RaftMessageItemToolbarButton`, `RaftMessageItemToolbarDefaults`, `RaftMessageItemDefaults` | MessageItem > MessageItemToolbar, MessageItemToolbarButton (message-item.recipe.ts `toolbar` / `toolbarButton` / `root` row fill) | Done | The hover toolbar: a 36dp card (`layer-popover`, container radius, 1dp `line-seam` hairline inside the edge, `shadow-float`, no clip), 4dp padding and gap; buttons 28dp with the chip radius and a 16dp icon in `foreground-muted` (`active`: `foreground`), hover / press / `open` (its menu showing) `fill-medium`, focus ring, a `label` for screen readers and no tooltip (as on the web). Buttons in the web's order: Add Reaction, Reply in Thread, Forward, Save (`BookmarkMinus` when saved), More Actions. 28dp on the desktop scale too, as on the web. Draws the card only: the caller shows it (hover, focus inside the row, a popup open) and places it `TopOffset` (-18dp) / `EndInset` (12dp) over the row's top right corner. `Modifier.raftMessageItemToolbarHeaderMask` fades the header's end under the shown toolbar (MessageItemHeader mask: clear for the toolbar's width + 8dp, 12dp fade). `RaftMessageItemDefaults.rowFill`: `fill-subtle` on hover and while a popup is open, `info-soft` for a search hit or checked row |
| `RaftSelectionToolbar`, `RaftSelectionToolbarActionSpec`, `RaftSelectionToolbarDock`, `RaftSelectionToolbarAction`, `RaftSelectionToolbarMore`, `RaftSelectionToolbarClose`, `RaftSelectionToolbarDefaults` | SelectionToolbar (+ Dock, Count, CountValue, Hint, Item, Actions, Action, More, Close; selection-toolbar.recipe.ts, raft-ui 0.101, replaces MessageMultiSelectToolbar) | Done (touch) | The floating toolbar for selected items (messages; tasks on the web), at the recipe's touch values: a head tall (`--header-height`, `headHeight` 56dp) on a card (`layer-popover`, container radius, 1dp `line-seam` ring outside the edge, `shadow-float`), as wide as its content, the header air (`(headHeight - height) / 2`, 6dp) at each end, `gap-0`; an optional leading control (a thread's select-all checkbox) in a bar button's square; the count (`text-callout` bold `foreground`, tabular, the number in Space Mono, polite live region) 8dp (`pl-2`) after it; an optional hint (`text-caption` `foreground-hint`); then the actions, More and × as icon-only ghost bar buttons (`barButtonSize` 44dp, `barButtonRadius` 8dp; actions and More `barIconSize` 22dp, × `--control-icon-size` 22dp), the label only the accessible name and tooltip, none primary. Actions are `RaftSelectionToolbarActionSpec`s: measured against the room it floats in, what doesn't fit gives way in the web's order (the hint, then the `secondary` actions into More, the last first, then the others); More shows only then, × never gives way. `RaftSelectionToolbarDock` centres it 20dp (`px-5`) from the sides and 12dp (+ safe area) above the bottom. Not ported: the fine-pointer labelled `md` buttons |
| `RaftTextSelectionToolbar`, `RaftTextSelectionToolbarButton`, `RaftTextSelectionToolbarSeparator`, `RaftTextSelectionToolbarDefaults` | TextSelectionToolbar (+ Button, Separator) | Done | The same 36dp card as the hover toolbar; buttons 28dp, chip radius, 10dp each side, a 16dp `foreground-muted` icon 6dp before a `text-control` bold `foreground` label (13/18, 14/22 on the desktop scale) that never wraps; hover / press `fill-medium` (not `brand-soft`), focus ring; a 1 x 20dp `line-hairline` separator. Draws the card only: the caller anchors it 8dp above the selection's focus line (`createTextSelectionAnchor` is the web's) |
| `RaftMessageReplies`, `RaftMessageRepliesItem`, `RaftMessageRepliesItemTime`, `RaftMessageRepliesDefaults` | MessageReplies (+ Summary, SummaryItem, Item, ItemSender / Content / Time) | Done | The thread under a message, as the web draws it: full width up to 480dp, 8dp under the body, `fill-muted`, no border, `rounded-container`, 10 x 8dp padding, rows 4dp apart; hover `overlay-subtle`, press `overlay-medium`; one button. Summary in `footnote` bold, `foreground-muted` (ink while there are new replies): "4 replies", the new count as the pink count sticker (Badge solid accent, read as "1 new"), then "· [pencil 12dp] Draft"; no chevron. Item: avatar slot, sender `footnote` semibold `foreground-muted`, content `footnote` `foreground-hint`, time at the end in Space Mono `mono-meta` `foreground-hint`; content truncates first, then the name; screenshot `message_replies` |
| `RaftMessageQuotedPreview`, `RaftMessageQuotedPreviewAttachment`, `RaftMessageQuotedPreviewLoading`, `RaftMessageQuotedPreviewUnavailable`, `RaftMessageQuotedPreviewDefaults` | MessageQuotedPreview (+ Header, Channel, Thread, Author, AuthorName / Meta / DelegatedBy, Timestamp, Content, Text, Attachments, Loading, Unavailable) | Done | As the web composes it (QuotedMessageCard in its preview card, not raft-ui's bare seam bar): full width, `layer-card`, hairline, container radius, 12 x 10dp, press `overlay-medium`. Header wraps 6 x 4dp, top-aligned, the time at the end in Space Mono `mono-meta` `foreground-hint`: channel (14dp `hash` + name, or "@name" for a DM) in `footnote` semibold `foreground-hint`, a dot, the `xs` face, author `footnote` bold `foreground-muted` (truncates first), "(sent by …)" slot, role in `caption` hint, then "· Thread" (`message-square` 14) and "· Archived" (Badge soft muted). Text `callout` `foreground-muted`, 2 lines; attachment chips 22dp `fill-muted` `rounded-chip`, Space Mono, no edge. Loading: the web's skeleton card (34dp strip over a hairline, a 28dp block and three lines). Unavailable: the muted card (`fill-muted`) with one `callout` hint line; screenshot `message_quoted_preview` |
| `RaftMessageForwardedBundle` (+ `RaftMessageForwardedBundleFooterMode`), `RaftMessageForwardedBundleItem`, `RaftMessageForwardedBundleItemTime`, `RaftMessageForwardedBundleAttachments`, `RaftMessageForwardedBundleAttachment`, `RaftMessageForwardedBundleGallery`, `RaftMessageForwardedBundleDefaults` | MessageForwardedBundle (+ Header, HeaderLabel / Count, Source / SourceLabel, Items, Item, ItemMeta / Author / Content, Attachments, Attachment, Gallery, GalleryTile, Footer, FooterAction) | Done | At most 544dp, `layer-card`, hairline, container radius. Header 12 x 8dp, wraps: 14dp `forward` + "Forwarded" `footnote` bold `foreground-muted`, the count in Space Mono hint, the source at the end in `caption` hint (semibold, a control, underlined on press when it opens). Items 12 x 10dp: author `footnote` bold, " · " and time in Space Mono `mono-meta` tabular hint, 2dp over the text; attachments 6dp under it. The list folds by itself past `foldHeight` (8 lines of text; 160dp by default) and fades into `layer-card` over 40dp (20dp under a 60dp fold). Footer (12 x 8dp, `footnote` semibold, 12dp chevron) shows while folded, or always (`Always`, mobile's open-the-bundle entry). Chip: 22dp, `fill-muted`, `rounded-chip`, 5.5 / 6.5dp sides, 14dp `file`, name `caption` semibold, type in Space Mono hint, no edge. Gallery: rows of three (four as two and two) of `RaftMessageImageFrame`s 8dp apart; below 360dp of its own width 128dp rows and a row of three two across at 112dp, from 360dp 144dp and three across at 128dp; screenshot `message_forwarded_bundle` |
| `RaftMessageEmbed`, `RaftMessageEmbedHeader`, `RaftMessageEmbedContent`, `RaftMessageEmbedFooter`, `RaftMessageEmbedDefaults` | MessageEmbed (+ Header, Content, Footer) | Done | raft-design 1fc7546f: full width up to 440dp (the web Artifact card's `max-w-[440px]`), `layer-card`, hairline (takes layout room), container radius. With `onClick` it is `interactive`: hover `overlay-subtle`, press `overlay-medium`, focus ring; without, display only. Header 12 x 8dp, a top-aligned row 10dp apart; content no padding; footer 12 x 8dp, wraps 10 x 4dp, centred. Dimmed (deleted) is the caller's `raftGrayscale`; screenshot `message_embed` |
| `RaftAppLinkCard`, `RaftAppLinkCardHeader` / `Icon` / `Name` / `Host`, `RaftAppLinkCardBody` / `Eyebrow` / `Title` / `Meta`, `RaftAppLinkCardActions`, `RaftAppLinkCardPlaceholder`, `RaftAppLinkCardDefaults` | AppLinkCard (raft-design #1010) | Done | An App link's block card, drawn in the message after the link's paragraph (protocol version 3, RFC 076 §14); never replaces the link. The frame of a link card (`RaftMessageEmbed`) capped at `RaftAppLinkCardDefaults.MaxWidth` 400dp, uncapped (`Dp.Unspecified`) below the web's 768dp breakpoint so a phone card takes the message's width. Raft's header (16dp icon, semibold App name, "·" and the host that loses its start, caption, under a hairline) comes first and is never the App's; body `px-4 py-3` 6dp gap; title headline bold in ink, 2 lines, tooltip when cut, the whole title opens the item; meta is the item card's. Actions: at most two App actions on the row (frameless first), the rest in ⋯; a link, Open link included, is always in ⋯ (`RaftPreviewCardItemActions(linkTakesEmptyRow = false)`). Placeholder: header slot plus gray bars the height of the lines they stand for. Differences from the web: no hover underline on the title (touch); the placeholder is not used yet (the app keeps answers, so it never refetches one) |
| `RaftFilePreview`, `RaftFilePreviewKind` | FilePreview (+ Document, Code, Media, Badge) | Done | 40dp root; a 32 x 40dp page, 6dp radius with the top-end corner 15% of its width, 1dp `line-hairline` ring outside it: `Document` (`layer-card`, four rows of 2dp `ink-10` lines, 6dp in and apart), `Code` (`layer-card`, six `<tag>` rows of 4sp Space Mono at `foreground/30` and 2dp bars at `/40`, `/25`, `/10`, lifted 2dp), `Media` (`fill-muted`, blank). The corner badge 6dp past the end, 2dp up: Space Mono 10 bold `foreground-muted` on `fill-muted`, sticker radius, 4 x 2dp, hairline ring outside. `FilePreviewFile` (zip) is not ported. `RaftFilePreviewBadge` is the badge alone with raft-ui's `placement`: `Corner` (above) or `Inline`, a fixed 28 x 14dp chip with the label centred, for a text row before a title (the Artifact message card's title row, #proj-mobile:#439). Decorative (no semantics); screenshot `message_embed` |
| `RaftAppRail`, `RaftAppRailItem`, `RaftAppRailToggleItem`, `RaftAppRailFooterItem`, `RaftAppRailMetrics` | AppRail (Root, Header, Nav, Item, ItemAttention, Footer; icons-only variant) + web LeftRail (tooltips, sidebar toggle) | Done | The wide layout's leftmost column on `layer-frame`: 56dp plus a full-height `line-seam`; the optional header is a 56dp square (its seam lines up with list and page headers); 40dp items on the control radius, 6dp apart, 10dp under the header's seam (8dp with no header) and 8dp from the bottom, 20dp icons; selected = the sticker on the frame (`layer-frame-active`, 1.5dp `line-frame-active` edge, `sticker-edge` ring), press `fill-frame-medium`; attention = the 8dp `Status sm` pixel at the icon's corner, never on the selected item and never a count; 44dp touch target over the gaps. Tooltip (web `RailTabButton`): a mouse / trackpad hover or a touch long press (which does not click) shows the item's name, plus its `shortcutLabel` as a `Kbd` ("Collapse sidebar ⌘\\"), beside the rail away from its edge (right; left in RTL); none on a disabled item or with `showTooltip = false` (Help, whose hover opens its menu). Footer: the `footer` slot, then `footerItems` (`Action`, `Toggle`, `Custom`), web's order Collapse sidebar, Help, Settings; `RaftAppRailToggleItem` keeps the item look (never the sticker), draws its icon for its state (PanelLeftClose / PanelLeftOpen) and is a switch with on / off (or its `stateDescription`) for screen readers. Compact (raft-ui `[@media(max-height:600px)]`): in a window at most 600dp tall the rail is 48dp, its header 48dp, its items 36dp (icons 20dp, gaps 6dp), 6dp from the ends; `compact` forces it (tests), `RaftAppRailDefaults.metrics` gives a header tile the rail's size. Goldens `app_rail_*`, `app_rail_tooltip_*`, `app_rail_footer_toggle_*`, `app_rail_compact_*` |
| `RaftFrameInsets`, `LocalRaftFrameInsets` | (raft-ui `--raft-frame-inset-top/-start/-end`, #860) | Done | The parts of the window a host keeps for itself (iPhone Duo system column, desktop window controls), on physical sides (top, left, right; the host resolves start / end), zero by default. `RaftDropdownMenu` stays `PopupGap` (8dp) inside each inset (it grows the safe area its 8dp window margin keeps to); `RaftTooltip` moves out of them with no gap: one above its anchor that would open into the top band opens below, one reaching into a side inset slides toward the middle, and a sideways one (`RaftSideActionColumn`) flips away from an inset on its side. Zero changes nothing |
| `RaftSideActionColumn`, `RaftSideAction` | (iPhone Duo; Apple HIG "Designing for iPhone Duo") | Done | A page's buttons in one vertical column at the window's side (folded outer screen, inner screen in landscape). Standalone, not an AppRail. Transparent over the page with a `line-hairline` on its content-facing edge; `lg` ghost icon buttons (44dp, 22dp glyph) 4dp apart, 8dp in from the reserved bands, no theme decor. HIG order: primary (Back / Close, Back + Forward) pinned at the top, never overflowed; at most 2 page actions on any page (raft-design #859), the rest in a ⋯; on a pushed page (with a primary, no tab bar) the actions are the prominent ones, top-aligned 16dp under it, the ⋯ below them; on a top-level page (no primary) they stack in listed order against the bottom above `bottomReserved` (the host's icon-only native tab bar), the ⋯ above them. Past the cap, and whatever a short column can't fit (lowest `priority` first, `keepVisible` last; ties keep the earlier), goes in the ⋯ (`RaftStrings.moreActions`), which opens a `RaftDropdownMenu` of labels (8dp clear of the host's `LocalRaftFrameInsets`, not of `keepOut` bands). `topReserved` / `bottomReserved` / `keepOut` bands (camera, hinge, status bar; raft-ui `--raft-frame-inset-*`) are never covered. Physical `side` (Left / Right, default Right), never mirrored in RTL. Attention pixel as on the rail (the ⋯ wears it for an overflowed action). Tooltips open beside the buttons toward the content. A button that acts on one pane stays above that pane, not here |
| `RaftSideActionHost`, `LocalRaftSideActionHost`, `RaftSideActionHostColumn` | (iPhone Duo, iOS 27.1 vertical bar items) | Done | A host that draws a `RaftSideActionColumn`'s buttons with its own system bar buttons. The column hands over only when every primary and action has a `systemSymbol` (SF Symbol), never half and half; it then keeps its width and draws no buttons and no hairline. The host gets the items, all actions in listed order and which ids are buttons vs ⋯ rows (the column's own cap and priority rules, height ignored), only when they change; taps come back by id and run the latest `onClick`; `clear()` when the column draws itself again or leaves composition |
| `RaftTopBar` (+ `RaftTopBarDefaults`) | The web top bar (web `AppTopBar`, `BAR_FRAME`) | Done | The wide layout's bar above the rail and the content: 48dp on `layer-frame` with a 1dp `line-seam` underneath, content in `foreground-on-frame`, the status bar inset added above it. Three regions: `leading` (9dp / 8dp padding) and `trailing` (8dp / 12dp, laid out from the end) each take half of the room the `center` leaves, so the centre stays centred on the bar; screenshot `top_bar` |
| `RaftWorkspaceButton` (+ `RaftWorkspaceButtonDefaults`) | WorkspaceButton, WorkspaceButtonName | Done | The on-frame `md` button: 36dp, 10dp each side, `text-subhead` bold, `fill-frame-pressed` on press and while `open`; the avatar slot (27dp, `sm`), 8dp to the name (at most 200dp, `NameMaxWidthBesideStrip` 120dp beside the strip, then an ellipsis), an optional mark 4dp after it, the 16dp chevron 4dp after; shrinks from the name. Home's head and the wide top bar; screenshot `workspace_button` |
| `RaftWorkspaceStrip`, `RaftWorkspaceStripItem`, `RaftWorkspaceStripEntry` (+ `RaftWorkspaceStripDefaults`) | The web top bar's workspace strip (web `WorkspaceStrip`, `WorkspaceStripButton`, `WorkspaceStripCurrentMark`, `workspaceStripLayout`) | Done | Every server's `xs` avatar in a 32dp ghost on-frame button (`fill-frame-pressed` on press), 4dp apart, 8dp after the workspace button; as many as fit the width given (`capacity`: no cap, at least 2, otherwise hidden; `onShownChange` reports it), and a current server beyond them takes the last slot after a 16dp `line-seam` hairline (`items`). The current mark is a 14 x 3dp `foreground` bar, its bottom 6dp under the button; the attention dot (`RaftAvatarAttentionLight`) sits on the avatar's top-right corner of a server with unread, and on the current one when a server with unread has no avatar in the strip. Each avatar is a button named by the server (plus the unread description), the current one selected. No drag to reorder (the web has it); screenshots `top_bar`, `workspace_strip_item` |
| `RaftSearchTrigger` (+ `RaftSearchTriggerDefaults`), `RaftKbd` | Search: SearchTrigger, SearchTriggerLabel, SearchTriggerShortcut; Kbd | Done | A button drawn as a field: 36dp, 12dp each side, the 1.5dp `line-field` edge on `layer-card`, the 18dp search glyph and the placeholder (`text-body`) in `foreground-hint`, an optional shortcut (`RaftKbd`: `text-mono-meta` hint in a 1dp `line-hairline` ring, 3dp radius; ↵ drawn as the 12dp corner-down-left glyph, which the mono face lacks) at its end; no hover, a press lays `fill-pressed`, focus ring. Width `clamp(360, 32% of the window, 520)` (`width(windowWidth)`), never more than the room given; screenshot `search_trigger`. `RaftKeyGlyph.searchShortcut(apple)`: the shortcut text, ⌘K on macOS / iPadOS, Ctrl+K elsewhere (web `getGlobalSearchShortcutLabel`) |
| `RaftSearchPanel` (+ `RaftSearchPanelDefaults`), `RaftSearchPanelFooter`, `RaftKeyHint`, `RaftKeyHintItem`, `RaftKeyGlyph`, `raftSearchPanelKeyHints`, `RaftSearchResultRow`, `RaftSearchResultTitle`, `RaftSearchResultDescription`, `RaftSearchResultIcon`, `RaftSearchSectionHeader`, `RaftSearchShowAll`, `Modifier.raftSearchRowSelected`, `Modifier.raftSearchRowHover` | Web desktop search panel (`SearchOverlay` on DialogSurface, `searchOverlayAnchor`); SearchEntityResult on a list cell; SearchResultsSectionHeading; Kbd | Done | The command panel that hangs from the top bar's search field: `scrim` behind (a tap or click on it dismisses; Escape is the host window's), the DialogSurface card (`layer-popover`, 16dp dialog radius, 1dp `line-seam` ring, `shadow-float`, no open animation), `max(anchor width, min(720, 92% of the window))` wide and a fixed `min(680, 80% of the window, room under the top − 24)` tall, its top on the anchor (`fallbackTop` without one), centred on the window; head, optional filters, body and optional footer with a `line-seam` between each. Footer: `RaftKbd` key hints and their `text-caption` hint labels (`px-3 py-2`, 4dp inside a hint, 16dp between). Rows: `RaftSearchResultRow` = search-entity on a list cell (leading 27dp `RaftSearchResultIcon` tile or an avatar, `text-body` semibold title + badge, `text-callout` muted description, a trailing slot for ↵), with a finger 8dp above and below and at least 56dp tall (raft-ui 0.65 touch density, `pointer-coarse:py-2 min-h-14`: 62dp with a description), under a mouse 12dp and at least 44dp, press `fill-cell-press`; a mouse, trackpad or pen over it `fill-cell-hover` on the cell shape with the pointing hand (`Modifier.raftSearchRowHover`, also for the app's own search rows; never on a selected or pressed row, and it doesn't move the keyboard cursor); `selected` / `Modifier.raftSearchRowSelected` = the keyboard cursor, `brand-soft` on the cell shape 8dp in from each side with the control radius (the web's yellow row), `selected` in semantics. `RaftSearchSectionHeader`: footnote bold hint label with an optional 14dp icon (the clock of Recent conversations) and mono count, `px-5 pt-3 pb-2`. `RaftSearchShowAll`: a muted footnote `RaftTextLink` (web ShowMoreToggle). Screenshots `search_panel_empty`, `search_panel_recent`, `search_panel_results`, `key_hints` |
| `RaftMobileNavItem`, `RaftMobileNavServerPopover` (+ `RaftMobileNavServerPopoverState`), `RaftMobileNavServerPopoverItem`, `RaftMobileNavServerPopoverContent`, `RaftMobileNavServerPopoverList`, `RaftMobileNavServerPopoverGroup`, `RaftMobileNavServerPopoverRow`, `RaftMobileNavServerPopoverDestinations` / `RaftMobileNavServerPopoverDestination`, `RaftMobileNavServerPopoverSeparator` | MobileNav: MobileNavItem, MobileNavServerPopover, MobileNavServerItem, MobileNavServerPopoverContent / List / Group / Row / Destinations / Destination (wip, raft-design #712) | Done | `RaftMobileNavItem`: a phone-bar tab, 56x32 slot (9dp radius; selected = 2dp-ink `selected` sticker; attention dot (`Status sm`, 8dp) on the slot's corner, never on the selected tab; 11.5/14 label, bold when selected, fixed at any font scale; optional `onLongClick` / `onLongClickLabel` via `combinedClickable`). `RaftMobileNavServerPopoverItem`: the current-server tab, never selected: the server avatar at 22dp in the icon's place, its name truncated, the attention dot centred on the avatar's top-right corner (only "another server has unread"); `fill-pressed` on press, `fill-medium` while the popover is open. A press toggles the popover; a 500ms hold opens it (a move past 10dp cancels; a hold while open does nothing); letting a held press go over a popover row picks it (`raftMobileNavServerPopoverTarget`). One focusable button with a long-press action; `compact` is the wide rail's 48dp cell (27dp avatar). `RaftMobileNavServerPopover`: the layer, 8dp from each side and 8dp above the bar, at most 60% of the screen by default (`maxHeightFraction`, coerced to `0.1f..1f`; callers may expand e.g. to `0.78f` for `tab_bar_places_v0`) and below the top safe area; tap-outside and Back are the host's. `RaftMobileNavServerPopoverContent`: the popover surface (a dialog named by `paneTitle`): the list scrolls, the group and the destinations stay in view. Rows sit at the option height (`RaftOptionHeight`, the token `RaftMenuItem` uses; 36dp), a 20dp avatar or 16dp icon, the label, an optional muted mono second line (the `/slug`), a trailing check or count, bold when current; destinations are equal cells, a 20dp icon over a footnote label, with their own attention dot and optional `onLongClick` / `onLongClickLabel`; up to 4 in one row, more than 4 in 3 columns with the last row from the start edge (raft-design #1037), or a caller-provided fixed `columns` count. The list opens scrolled to the current server and never gets less than one whole two-line server row: the popover goes past its height cap up to the room there is for it, past that the whole popover scrolls (mobile #4500) |
| `RaftReorderState` (+ `rememberRaftReorderState`), `Modifier.raftReorderableItem`, `Modifier.raftReorderableActions`, `Modifier.raftReorderableViewport` | touch-drag (`useHoldThenMoveTouchSensor`, foundations/states.md "Dragging on a touch screen") | Done | A keyed `Column` (or, with `orientation = Horizontal`, a keyed `Row`: the composer's attachment tray, `liftedRadius` the tile's) whose rows reorder by touch: a 500ms hold (a move past 10dp first is a scroll) lifts the row with a haptic tick (`shadow-float` card on `layer-popover`, chip radius); dragging moves it, a neighbour gives up its slot once the row's leading edge passes its middle; letting go commits a changed order once (a hold let go without moving commits nothing and clicks nothing; a tap stays the row's click). Orders that arrive while a row is lifted wait for the drop. In a `verticalScroll`, `raftReorderableViewport` scrolls the list while the lifted row is within 40dp of its edge. Screen readers get Move up / Move down actions (a Row's caller passes Move left / Move right; `raftReorderableActions` puts them on a focusable child when the dragged node holds more than one control). In a `horizontalScroll`, `raftReorderableViewport` scrolls at the left and right edges. `RaftMobileNavServerPopoverList(reorderState = …)` uses it. A `LazyColumn` (the Home switcher) keeps its own grip-and-overlay sort |
| `RaftGlyphIcon` | — | Done | The few Lucide icons the components draw (sort: `arrow-up-down`, `arrow-down-up`; jump: `arrow-down`, `arrow-up`; thread draft: `pencil`; saved: `bookmark`; success: `circle-check`). Meanings follow raft-ui 0.54.0 Iconography: Back is `arrow-left`, success `circle-check`, an error or warning `triangle-alert`, ⋯ ends a row of actions, outline only |
| `RaftText` | — | Done | Text primitive |
| Tabs drag-reorder, file list row, avatar picker, task card / board lane | | Not done | Later PRs |

**TODO before migrating a real page:**

- Dialog and Sheet open / close animation (dialogs appear and vanish at once; the sheet
  slides up but not down) and swipe-to-dismiss on the sheet. Both are needed before any
  production screen moves to these overlays.
- **Device check: popup insets.** `Popup` defaults to `usePlatformInsets = true`, and
  `RaftDropdownMenu` also subtracts `WindowInsets.safeDrawing` itself, so a menu's insets
  may be applied twice (flipped above its anchor, or open with the keyboard up, sitting too
  low or too far in). Dialogs and sheets don't have this: `RaftWindowDialog` opens them edge
  to edge (Android `decorFitsSystemWindows = false`, iOS `usePlatformInsets = false`) and
  they pad for `safeDrawing` once. On iOS their window still shrinks for the keyboard
  (`useSoftwareKeyboardInset`, except `Modal`); check a form in a `RaftDialog` with the
  keyboard up there. Verify on an Android and an iOS device.
- **Device check: menu viewport cap.** `raftMenuViewportCap` and `raftMenuPosition` assume the
  popup's constraints and window size are the whole window and subtract the
  `safeDrawing` insets (bars, keyboard) themselves. On Android, `PopupLayout` may already
  measure against the visible display frame (without the status bar and the IME), so a
  long menu could be capped too short, or placed too low, by the insets counted twice.
  Open a long menu with the keyboard up on an Android and an iOS device before changing
  the math.
- **Device check: labelled inputs.** An editable `BasicTextField` carrying the field's
  label as `contentDescription` (`RaftTextField`, `RaftTextarea` in a `RaftField`): TalkBack
  may read the description instead of the typed text, or the label twice. Verify with
  TalkBack and VoiceOver.

**Option card or choice rows.** Both make the whole surface the target and draw the
radio or checkbox without a handler of its own. `RaftCard(variant = Option, onClick = …)`
is the larger, framed choice with a title and a description (where an agent runs, a
plan); `RaftRadioRow` / `RaftCheckboxRow` are the plain list of choices inside a form
or a dialog (reset-agent options). Pick one per set; don't mix them.

**Field type.** Inputs, input groups, textareas and the menu's search row use raft-ui
`--field-*` (16/24 regular, `RaftTypography.field`). That is not a deviation: the design system's
Typography page sets field text at 16px because iOS zooms into inputs under 16px. The
15/20 (`text-subhead`) of the page hand-off applies to select triggers and their values,
which keep it, except a select inside a `RaftField` (select.tsx `chrome: field`): its
trigger and its options take the field type, 16/24 at 400, to line up with the inputs
beside it, so a value doesn't change size when the list opens.

**Large text.** Control heights are minimums (`heightIn`): at a 200% font scale the input,
select trigger, tabs, picker trigger and choice rows grow instead of clipping
(`large_font_*` golden). The choice row centres its box on the label's first line in sp.

**Safe area and keyboard.** `RaftDialog` keeps 16dp inside `WindowInsets.safeDrawing`
(bars, cutout and the keyboard), the sheet's content clears the home indicator and the
keyboard while its fill runs under them, and `RaftDropdownMenu` positions itself inside
the same safe area, so it flips above an anchor the keyboard would cover. Checked on
desktop only: **verify on an Android and an iOS device** before migrating a page.

### State primitives (`components/RaftStates.kt`)

Internal modifiers every component draws its states with; none takes layout room.

- `raftActiveStickerLook` + `raftSticker`: navigation selection. `selected` fill (raft-ui 0.33 #791; the same yellow as `brand`, its own token so a theme that grays the brand keeps it), 1.5dp
  `sticker-ink` edge and ink type; the edge is always drawn (transparent at rest).
- `raftDieCutEdge`: 1.5dp `sticker-edge` outside the box (transparent in light).
- `raftFocusRing`: 2dp `layer-canvas` gap plus 2dp `line-strong`, outside the box and
  under the die-cut edge. Keyboard focus only (Compose never focuses a clickable on touch).
- `raftInsetFocusOutline`: 2dp `foreground` inside the box, for rows touching an edge.
- `raftPressOverlay` / `raftPressOverlayColor`: `fill-pressed`, `sticker-pressed` or
  `fill-frame-pressed` over the fill; press never changes the fill or moves anything.
  Buttons also draw it while a mouse or trackpad hovers them (`raftIsHovered`), as raft-ui
  does on `hover:`.
- `rememberRaftStateOverlay` + `Modifier.raftStateOverlay` (`RaftStateOverlay.kt`): hover and
  press as one overlay, by `RaftHoverTier` (states.md § Hover and press): `Subtle`
  (`fill-subtle`: rows, readable cards), `Medium` (the surface's medium tier: `fill-medium`,
  `sticker-medium`, `fill-frame-medium`, `sticker-ink-medium`; tabs, segments, chips, rail
  items), `Highlight` (`brand-soft`: menu and select items, also the keyboard highlight),
  `Cell` (list cells: `fill-cell-hover` / `fill-cell-press`), `Media` (`ink-8`), `None`.
  Press is the medium tier (`fill-cell-press` for a cell), at once and for at least 120ms;
  hover and press change at once, with no fade (raft-ui 0.102.13).
  Selected, disabled and display-only items don't hover; a selected cell doesn't press.
- `Modifier.raftPointerHover(source)`: the only source of Raft's hover. It emits hover
  only for a mouse, trackpad or pen (`PointerType.Mouse` / `Stylus` / `Eraser`), never for
  touch, whatever the platform reports (CSS `@media (hover: hover)`); `raftIsHovered`
  ignores the `HoverInteraction` that `clickable` emits. Every component that hovers
  attaches it on the same source as its `clickable`.
- `Modifier.raftClickable(onClick, ...)` (`RaftClickable.kt`, public): the three above plus
  `clickable` on one source, for app parts no component covers yet (a disclosure row, a card
  that opens, a chip, a small text action). Press and hover by `tier` / `surface` in `shape`,
  behind the content and over the fill chained before it; `Role.Button` by default (or the role
  passed, `null` for none) and `onClickLabel`; no ambient indication and no layout room. Not for
  scrims, tap sinks, drags, message rows or hidden shortcuts that show no press.
- `Modifier.raftPointerHoverPosition { offset -> }`: where that same kind of pointer hovers
  (local px; null when it leaves), never touch. For parts of one element that hover one at a
  time, such as the links in a markdown paragraph (underlined in full colour under the pointer).
- `raftFloatShadow` / `raftOverlaySurface`: `shadow-float` drawn as a stack of rounded
  rects that add up to the CSS Gaussian (no platform blur, so Android below API 31 matches),
  plus the `line-seam` ring and fill of every overlay (menus, dialogs, sheets, toasts). The
  paths are built once per size (`drawWithCache`), not per frame. Overlays provide their
  fill as `LocalRaftSurfaceColor`.
- `raftTouchTarget`: widens a small control's touch target to 44dp without changing its
  layout or drawing (a pointer node with `touchBoundsExpansion`, raft-ui's overhanging
  `::after`). Tabs, picker triggers and the toast action use it; the space round the
  control must be free, as a neighbour hit first wins.

Screenshot fixtures force these states with `LocalRaftPressedPreview`,
`LocalRaftHoveredPreview`, `LocalRaftFocusedPreview`, `LocalRaftTooltipPreview` (opens
every `RaftTooltip`, persistent; `icon_button_tooltip_*`), `LocalRaftPreviewCardPreview` (opens every `RaftPreviewCard`; `preview_card_open_*`) and `LocalRaftSpinnerStillStep`. `avatar_list_row_states_*`
reproduces the visual-testing case `components.ui.avatar-list-row.states`; the
interactive fixtures name their case ids in `InteractiveComponentScreenshotTest`. `combobox_trigger_*`,
`combobox_list_*` (the anchored list) and `combobox_sheet_*` (the sheet, create row included) hold the combobox as
surfaces (no window); `RaftComboboxSemanticsTest` opens the real list and sheet, searches, creates and picks. A real tap (not a
forced state) is checked by `RaftInteractionTest`: tapping an input draws the focus ring,
a checkbox row toggles from its label, and a mouse over an icon button draws the press
fill (and leaving removes it). `RaftDisplaySemanticsTest` and `RaftInteractiveSemanticsTest`
(compose ui-test) check semantics, keyboard navigation, popup widths, the widened touch
target and the tab strip's scroll, and that an icon button's tooltip opens on a long press
without clicking, stays open while a mouse hovers and adds no focus stop of its own.

## raft-ui 0.7.1 vs 0.8.0

Checked with `git diff v0.7.1 v0.8.0` in raft-design:

- No change to `foundation.css`, `tokens.json`, `styles.css`, `fonts.css`, or to the
  Badge, Separator and Spinner sources. The generated colours and the three components
  are the same in both versions.
- Docs only: Typography adds "Why message text is 16px" (the module follows it: `body` is 16/24); Alignment
  adds "A control and its label" (centre a checkbox, radio or switch on the first line of
  its label); Spacing gives the hover toolbar 28px buttons; the
  rest renames "workspace" to "server" in copy.
- Components (CHANGELOG 0.8.0), and where the module has them:
  - `TextLink` replaces Button `variant="link"` / `size="inline"`: `RaftTextLink` and
    `appendRaftTextLink`. `RaftButton` never had a link variant.
  - `AnnouncementDialogSecondaryAction` is a ghost button, not an underlined link. The
    module has no announcement dialog; its dialogs' minor actions are `Ghost` buttons.
  - `FieldLabel` drops `leading-none`: `RaftFieldLabel` always had its style's line height
    (footnote 18, caption 16). `FieldItem` takes `size`: `RaftFieldItem(size = …)`.
  - Checkbox, radio and switch centre on the first line of their label
    (`(1lh - control) / 2`): `RaftFieldItem`, `RaftCheckboxRow`, `RaftRadioRow`. Where the
    control is taller than the line (a 30dp switch beside an 18dp label) the label moves
    down instead of the control hanging above the row. A switch in a `RaftListRow`'s
    trailing slot stays centred on the row, as raft-ui ListRow (`items-center`) does.
  - `SegmentedControl` is `shrink-0`: `RaftSegmentedControl` measures at least its
    segments' width (until raft-ui 0.23: the track now shrinks and its segments scroll). `ToggleGroup` keeps `max-w-full` in 0.8.0 and is unchanged.
  - The presence light on 19px avatars (`xs`, `2xs`) is 7px with a 1px edge: `RaftAvatar`
    already drew it so (7dp, 1dp edge, 2dp overhang, 1dp cut-out).

## Differences from raft-ui and its docs

- **Menus: no pinned footer, a 480dp cap.** raft-ui 0.106.0's `DropdownMenuPinnedFooter` (wip) is
  not ported: no menu in the app has an action on the whole list below its items. A
  `RaftDropdownMenu` is also at most 480dp tall (inside the room raft-ui gives it), so a long
  menu on a tall tablet scrolls sooner than the web's.
- **OtterIndicator stands still.** `RaftOtterIndicator` draws each pose as raft-ui does with
  reduced motion; the breathing, the typing loop and the one-time head tilt and hop are not
  ported yet.
- **FitToolbar.** `RaftFitToolbar` takes its parts as data in fixed slots instead of
  raft-ui's free `FitToolbarGroup`s with per-item step numbers: the order is the list
  toolbar's (raft-design responsive.md), so a page can't reorder the steps. It has no
  arrow-key roving focus (each control is its own focus stop), the scrolling filter line has
  no edge fade, and a split button's pair has no `role="group"` name.
- **Segmented content follows the finger.** raft-ui's SegmentedControl switches the view under
  it at once and has no motion spec for its sticker. On a phone `RaftSegmentedPager` puts the
  views in a pager that a sideways drag moves, like the app's tab pager, so the sticker slides with
  the drag (interpolated between segments) and a tap slides the content with Motion's `ease-slide`
  (300ms, within its 220ms to 380ms for slides); reduced motion switches at once (#proj-mobile:#257).
- **Slider.** raft-ui has no slider; `RaftSlider` (Share preview's custom image width) is
  assembled from the Progress track and fill and the Switch knob until raft-ui designs one.
- **Sheet actions side by side.** raft-ui's DrawerActions stack in a bottom sheet; the web
  Select Text sheet (botiverse/slock #11467, UI DRI Kirby) lays its two outline actions in a
  row (`flex-row *:flex-1`), so `RaftSheet` / `RaftSheetSurface` take `rowActions` for that
  case. The sheet's × is the dialog's 32dp ghost icon button (`RaftDialogHeader`), not
  DrawerClose's `icon-lg`, so both overlays share one close control.
- **Pull-down panel.** raft-ui has no panel that hangs from a bar; `RaftPullDownPanel` follows
  the web task dialog's `TaskHeadPullDown` (slock #11722: `bg-layer-canvas shadow-float`,
  `max-h-[70dvh]`, `ease-slide` 220ms), with the same shadow and no edge line (Kirby,
  2026-10-28: a floating layer shows its level by its shadow).
- **Inline DescriptionList: no automatic shape hang.** raft-ui's `inline` direction pulls a
  first-child badge / task chip / button 6dp (7.5dp) to the left so its ink starts with plain
  text; Compose has no `:first-child` selector, so a caller that wants the hang applies it to
  its own value. `RaftTimeline` has only the `sm` left-marker layout (no `right`, `horizontal`,
  dashed line or icon markers yet: no caller).
- `RaftChoiceList` / `RaftMultiChoiceList` always use the touch row sizes (a one-line row is 44dp, `pointer-coarse`). `footer` and `fill` exist only on the `multiple` variant (`RaftMultiChoiceList`, the one caller); `groups` on both; its search field never takes focus by itself (touch).
- **The top bar's search keeps raft-ui's width.** The web's `useElasticSearch` widens the
  search field into room the side regions leave (up to 520px); `RaftSearchTrigger` keeps
  `clamp(360, 32% of the window, 520)`. The workspace strip has no drag to reorder and no
  tooltips (the web's dnd-kit strip, hover tooltips), and the button's name slot is not
  reserved at the longest server name's width, so the strip starts after the current name.
- **The phone tab bar pads the whole bottom safe area.** raft-ui MobileNav pads
  `max(8px, min(env(safe-area-inset-bottom), 34px))` under the tabs, the 34px cap against bad
  PWA and browser reports (web MainLayout); `RaftMobileNavDefaults.bottomPadding` is the safe
  area, at least 8dp, with no cap. An iPhone's inset is never past 34 (the bar is the web's
  86dp over the home indicator); on Android the app draws under the 3-button navigation bar
  (48dp), and the cap would put the tabs 14dp under its buttons.
- **Typography page vs component recipes.** Where the Typography page's "Sizes by use"
  and a raft-ui component recipe disagree, the recipe wins for that component: menu and
  select group labels are `text-caption` bold (dropdown-menu.tsx, select.tsx), not the
  page's footnote group heading; the sheet description is `text-callout` (drawer.recipe.ts),
  where the page gives dialog descriptions `text-subhead` (the centred dialog keeps
  subhead); an option card's title is `text-callout` semibold (card.recipe.ts), not the
  16/24 card title; tabs are `text-callout` (tabs.tsx; the page sets only their weight).
- **Disabled solid badge keeps its die-cut edge in dark.** badge.tsx (0.7.1 and 0.8.0) removes only
  the inset ink edge when disabled and keeps `ring-sticker-edge`; the Dark mode doc says
  a disabled button is no longer a sticker. The module follows the component source.
- **Hover only from a mouse.** Touch has no hover. Under a mouse, trackpad or pen
  (`raftPointerHover`) components hover as raft-ui does: buttons, tabs, segments, rail
  items, menu and select items, list rows and sidebar rows, quoted previews, picker
  triggers, gallery images. A `RaftTextLink` (and a toast's action) has no fill to lay an
  overlay on: it underlines on hover, and pressed takes the same look on touch (muted
  turns ink).
- **Tooltip on a long press.** The web opens an icon button's tooltip on hover; touch
  opens it on a long press for 1.5s (a mouse still on hover, open until it leaves). Every
  icon-only action has a name: the tooltip, or `contentDescription` when `tooltip = null`.
  A nameless one doesn't crash: it tells `LocalRaftMisuse` (silent by default; debug builds
  and tests provide one that fails).
  The dialog's close button shows a "Close" tooltip; the web dialog's close button has
  none. An icon button with `onLongClick` gives the long press to that action and opens its
  tooltip only on hover.
- **Composer attachment Retry.** A failed tile, file or image, carries the web's "Upload failed"
  overlay plus an underlined "Retry" under it, which a tap on the tile does; the web retries
  from a banner. Otherwise the tiles and their overlays follow raft-ui.
- **Composer attachment labels fit the tile.** The web's overlay span wraps freely and lets
  a word wider than the 64px image tile ("Uploading") run past its edges. Mobile keeps every
  overlay label inside the tile (artin 11-11: "正在完成上传…" spilled off an image tile and
  was cut at the screen edge): two lines at most, "…" past them, a too-wide word shrinks the
  label (9sp floor).
- **Jump pill focus ring on the joined edge.** A pill and its dismiss joined in a
  `RaftMessageListJumpPillGroup` square their shared corners, but the keyboard focus ring
  keeps the control radius on all four corners (the web's `shadow-focus` follows the
  squared box). Touch never shows it.
- **Small icon buttons.** raft-ui 0.21 has two icon-button sizes, `icon-md` (32dp) and
  `icon-lg` (44dp); `icon-xs` / `icon-sm` are old names of `icon-md`, and "28px is not a
  Button size". Besides `Md` and `Lg`, `RaftIconButtonSize` has `Xs` (24dp) and `Sm` (28dp)
  for the actions raft-ui draws inside a component rather than as a Button: the message
  attachment card's action (`size-6 rounded-chip`, `before:-inset-1`), a banner's close and
  the code block's Copy (28dp from raft-ui 0.20; 0.60 makes it 32dp). They round at
  `radius-chip`, keep their box in the layout, widen their touch target to 44dp and (`Xs`)
  their pointer target to 28dp, so a mouse gets the web's overhang too. The sidebar section
  control still sizes itself (`RaftSizedIconButton`, internal).
- **TextLink inside a sentence** is a span of the sentence's text (`appendRaftTextLink`),
  with a click target over its words on each line it takes (one node for focus and
  screen readers, on its first line), and its underline and focus ring drawn under the
  text. The text is measured with the constraints it is given, so `fillMaxWidth` with
  `TextAlign.Center` / `End` aligns as plain `RaftText` does. It wraps between its words with
  the sentence, as raft-ui's in-sentence TextLink (`nativeButton={false}`, raft-ui 0.102.3,
  raft-design #1306), each line with its own underline and focus ring. A `RaftText` with such links drops any other link or string
  annotations; don't mix them.
- **Busy button keeps its colour.** button.tsx sets `disabled` while `loading`, which
  greys it; the Button doc ("keeps the button's width and color") and the States rule
  (busy: unchanged) win. The busy button stays focusable (raft-ui `aria-disabled`), is
  disabled in semantics and ignores taps.
- **32dp hit area.** raft-ui widens a 32dp button to a 44px target with an overhanging
  `::after`. Tabs, picker triggers and the toast action do the same with
  `raftTouchTarget`; 32dp buttons don't yet, so leave room around them.
- **Skeleton line** uses the chip radius (DRI page spec); raft-ui uses the sticker radius.
- **Code block wraps** by default (the pages' `break-all`); raft-ui CopyableCode keeps
  one line (`wrap = false`).
- **Sidebar.** Only the phone size: the desktop 36dp / `text-subhead` row is not drawn. A
  group header's disclosure is a target as tall as the header (40dp; the web's is its 18dp
  line), and the header keeps `pb-1.5` with a mouse too (raft-ui drops it under
  `pointer: fine`). Its controls follow raft-ui (24dp, 14dp icon, hint ink at rest, after a
  collapsed group's attention pixel): always shown with a finger; with a mouse invisible in
  their place until the header is hovered, holds keyboard focus or a control's menu is open
  (web SidebarSectionControls). With a mouse the header, the group label and a row's content
  start on the sidebar's 16dp glyph axis (`--sidebar-glyph-axis`) and a DM's name on the
  40dp text axis; a channel's name lands at 43dp, as the app keeps the 19dp icon slot
  (raft-ui: 16dp), and the header's chevron stays at the start (the web moves it after the
  controls with a mouse, `chevronAtEnd`); a classic scrollbar's width is not given back
  (`--scrollbar-size`): Compose scrollbars take no layout width. A muted place with something unread shows the gray
  status pixel the web Home draws; raft-ui's quiet number is `RaftSidebarItemMeta`. The
  chevron leads the group title, as on the web Home (the docs composition puts it after).
  The whole header is the disclosure's target, and it lights up the whole row, the attention
  pixel and the controls included, with `fill-medium` on the control radius while pressed or
  while its press-and-hold menu is open (States: a text button lights up its hit area). The
  fill is the header's line with 6dp above and below; the 10dp gap above it, between
  sections, stays tappable but unpainted;
  keyboard focus rings the same shape. raft-ui's disclosure has no press look, as a mouse
  right-clicks it.
- **ListRow** follows the pages' AvatarListRow too: an optional mono `subtitle` line and a
  trailing slot 6dp apart. Rows don't know their siblings: pass `divider = true` from the
  second row on. A selected or disabled row hides its badge.
- **DescriptionList horizontal** switches on its own width and content, not the window's:
  it measures its labels first (a subcomposition) so each fact can be one node for screen
  readers, and reads each value's one-line width as its max intrinsic width (a value that
  can't answer, such as a lazy list, doesn't decide); it has no intrinsic size.
- **Option card** is a target of its own (`selectable`, or `toggleable` with
  `Role.Checkbox`) so the whole card picks, as the pages' option cards do; its radio or
  checkbox is drawn without a handler. The card never shows the pick itself.
- **Icons**: components draw a handful of Lucide outlines (`RaftGlyph`, ISC); app icons
  come through slots.
- **Choice rows** (`RaftCheckboxRow`, `RaftRadioRow`) follow the pages' radio list
  (44dp min, 12dp padding and gap, `text-subhead` semibold label, `text-footnote` muted
  description), not raft-ui FieldItem's 8dp gap and footnote label.
- **Hit areas.** A checkbox, radio or switch is exactly its box (raft-ui overhangs a
  44 x 36dp `::after`); the larger target comes from the row around it (a choice row, or
  a list row's trailing slot), which is how the pages use them.
- **Menu focus.** Keyboard focus on a menu row is the `brand-soft` highlight (Base UI
  moves the highlight with focus), not a ring. The search row at the popup's edge takes
  the inset outline. Opened from the keyboard (`InputMode.Keyboard`) the first row takes
  focus, and on closing focus returns to `returnFocusTo` (`RaftSelect` passes its
  trigger); opened by touch nothing is focused or highlighted. Type-ahead jumps on the
  first letter only (no multi-letter buffer).
- **Popups.** `RaftDropdownMenu` is a platform popup with transparent room round the
  surface for its shadow (16dp sides, 8dp top, 24dp bottom); a tap in that room dismisses
  like a tap outside. Collision handling is `raftMenuPosition`: a menu, select or combobox list takes the side `raftListPopupPlacement` picks (raft-ui 0.106.2) and shrinks to it; the preview card keeps the simple flip / clamp. The side is picked once the positioner has reported the anchor, so the first frame of a long menu is capped to the window and the next to its side.
- **Windows and scrim.** `RaftDialog`, `RaftSheet`, `RaftDrawer`, `RaftDialogSheet`, the combobox's sheet
  and the app's `Modal` all open `RaftWindowDialog`, the only caller of Compose's `Dialog`
  (do not open a raw `Dialog` / `ModalBottomSheet` anywhere else).
  It blocks the back swipe, makes the window edge to edge with no platform dim, draws
  `RaftTheme.scrim` (`layer-backdrop`, 65% light / 60% dark), and sets the window's system bar
  icons from `RaftTheme.isDark` (`RaftDialogWindowPolicy`, the module's one platform hook:
  `androidMain` / `iosMain` / `desktopMain`; the Android host activity applies the same
  `raftSystemBarsAppearance` rule to its own bars). Dialogs appear
  without animation; the sheet slides up but closes without the slide. Every bottom sheet
  draws raft-ui's grab handle (`RaftSheetGrabHandle`, 0.57.2), but has no swipe to dismiss
  or snap points yet (see the TODO above): its ×, Back or a button closes it.
- **Choice picker on a phone.** raft-ui's Select opens its list in a popup under the
  trigger; `RaftChoicePicker` opens a Select of 6 to 10 options in a bottom sheet without a
  search row. The app's machine, runtime and action-card pickers no longer use it: they are
  `RaftCombobox`, a select at any count as on the web (artin 2026-11-02), with the anchored
  list up to 10 values and `listAction` for the runtime list's Show All Supported.
- **Combobox on a phone.** raft-ui opens ComboboxSelect's list in a popup under the field;
  on a phone the module opens a pick of more than `RaftComboboxSheetThreshold` values, a
  `create` combobox and every multiple pick in a bottom sheet with the search row at its
  top (raft-ui team, #proj-raft-ui; raft-design #617, overlays on a phone), and only
  `create` focuses the search on open. A wide window (`RaftScale.Wide`) keeps raft-ui's
  popup under the field, its search row at the top since the trigger is not an input (#306). The create row ("Use “text”", not raft-ui's
  "Create “text”") comes first, where raft-ui appends it after the options. The sheet's
  rows keep the menu's metrics (36dp, callout), not the Drawer page's 52dp place-to-go
  rows, and a multiple pick marks rows with the check as Combobox does (not Select
  `multiple`'s checkbox). The trigger is not an input: typing happens in the sheet, so
  there is no type-to-filter in the field, no `maxTagCount` and no Left Arrow into the
  chips. `RaftComboboxPopover` / `RaftMultiComboboxPopover` keep raft-ui's popup on a phone
  for a caller's own trigger (filter chips), at any count, for pages that follow the web's
  small dropdowns. A combobox chip's remove button is its 22dp box (no widened target; `RaftFilterChip`'s × takes taps 44dp tall and wide, off-centre); removing from the
  sheet is the larger target. The sheet has `RaftSheet`'s grab handle.
- **ScrollArea scrollbar.** `raftScrollbar` draws the thumb only: it can't be dragged, a press on its rail doesn't page, and it doesn't thicken or darken (10dp, 58%) under the pointer; vertical only. A lazy list's thumb is estimated from the rows on screen, so rows of very different heights make it move unevenly. The thread message list (reverse layout) has none yet.
- **Toast.** The host has no Esc / F6 focus handling and no collapsed (peeking) stack: with
  `limit` > 1 the stack is always expanded. Tapping the action also closes the toast. The action's underline
  uses the font's default thickness and offset (CSS: 1.5px, 3px). `RaftToastSurface.Popover`
  is the pages' foreground in-app banner (hand-off §11); raft-ui itself puts every toast on
  the HUD.
- **Focus-ring gap** is `layer-canvas` everywhere (white in light, as raft's
  `--focus-ring`), even on a track or popover of another colour, as CSS draws it.
