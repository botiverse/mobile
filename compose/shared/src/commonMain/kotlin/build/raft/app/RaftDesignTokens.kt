package build.raft.app

import build.raft.app.designtokens.RaftUiPalette
import build.raft.app.designtokens.RaftUiThemeColors
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import build.raft.app.compat.ui.KuiklyFont
import androidx.compose.ui.unit.TextUnit
import build.raft.designsystem.theme.RaftFonts
import build.raft.designsystem.theme.RaftTypography
import build.raft.designsystem.theme.RaftScale as DesignSystemScale
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.snapshots.Snapshot
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.tokens.RaftUiComponentTokens
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

// Colours that exist on Web come from the generated tokens (tools/design-tokens), so a Web
// palette change shows up as a regenerated diff instead of silent drift. The remaining
// literals have no Web token.
internal object RaftColor {
    @Deprecated(
        "Legacy brutal accent: use RaftColor.Brand (sticker solid), RaftColor.Frame (the yellow frame) or RaftColor.BrandSoft (wash). Add no new uses; see docs/raftbrutal-migration.md.",
        level = DeprecationLevel.WARNING,
    )
    val BrandYellow = RaftUiPalette.paletteYellow
    // The self-mention chip's fill: raft-ui 0.33 #791 `bg-you` (message-reference.recipe.ts),
    // the yellow of what is addressed to you. Was `--color-palette-yellow` (#FFD441).
    val SoftSignal = RaftUiPalette.you
    @Deprecated(
        "Legacy brutal accent: use RaftColor.Attention (sticker solid) or RaftColor.AttentionSoft (wash). Add no new uses; see docs/raftbrutal-migration.md.",
        level = DeprecationLevel.WARNING,
    )
    val AccentPink = RaftUiPalette.palettePink
    @Deprecated(
        "Legacy brutal accent: use RaftColor.Info (sticker solid) or RaftColor.InfoSoft (wash). Add no new uses; see docs/raftbrutal-migration.md.",
        level = DeprecationLevel.WARNING,
    )
    val AccentCyan = RaftUiPalette.paletteCyan
    val AccentOrange = RaftUiPalette.paletteOrange
    val AccentLavender = RaftUiPalette.paletteLavender
    val AccentLime = RaftUiPalette.paletteLime
    val AccentRed = RaftUiPalette.paletteRed
    val AccentStone = RaftUiPalette.paletteStone
    // raft-ui `--warning` (#FF6900): the warning badge/banner fill. Distinct from AccentOrange.
    val StateWarningBase = RaftUiPalette.warning
    // Legacy light-only names, themed so every screen built on them follows dark mode. Light
    // keeps the original value byte for byte; dark takes the raft-design role the light value
    // stood in for (foundations/dark-mode: surfaces, ink, lines and tints change, stickers don't).
    // Paper: white in light, `layer-canvas` in dark. Also the ink on an ink fill (inverse), which
    // `layer-canvas` is in dark too. Text on a fixed sticker / photo / video stays [StickerPaper].
    val SurfaceWhite: Color get() = if (RaftAppThemeState.isDark) RaftAppThemeState.colors.layerCanvas else RaftUiPalette.white
    // Cream is light `layer-sidebar` (#FFFAEF); dark `layer-sidebar` is the darkest surface.
    val SurfaceCream: Color get() = if (RaftAppThemeState.isDark) RaftAppThemeState.colors.layerSidebar else RaftUiPalette.paletteCream
    // Pale cyan wash: dark `info-soft`.
    val AppBgLightBlue: Color get() = if (RaftAppThemeState.isDark) RaftAppThemeState.colors.infoSoft else Color(0xFFE6F8FF)
    // Neutral tile / disabled fill: dark `fill-strong`.
    val EmptyStateGray: Color get() = if (RaftAppThemeState.isDark) RaftAppThemeState.colors.fillStrong else Color(0xFFE7E7E7)
    // Tailwind gray-400 (#99A1AF): a neutral (not-yet-set-up / unknown) fill. Offline is
    // [PresenceOffline] (stone), as on web.
    // Not the same gray as EmptyStateGray (#E7E7E7).
    val StatusNeutralGray = RaftUiPalette.gray400
    // Themed tokens below read [RaftAppThemeState], so they follow light/dark at runtime.
    // Web raft `--foreground` (body text; light #141111, a warm near-black).
    val TextBlack: Color get() = RaftAppThemeState.colors.foreground
    // Tailwind neutral-500 in light; dark `foreground-muted`.
    val TextMutedGray: Color get() = if (RaftAppThemeState.isDark) RaftAppThemeState.colors.foregroundMuted else RaftUiPalette.neutral500
    // Web raft `--line-strong` (control ink).
    val BorderBlack: Color get() = RaftAppThemeState.colors.lineStrong
    // Web raft `--line-hairline` (ink at 15%): quiet separators.
    val BorderHairline: Color get() = RaftAppThemeState.colors.lineHairline
    // Web raft `--line-seam` (ink at 45%): structural seams between panels.
    val BorderSeam: Color get() = RaftAppThemeState.colors.lineSeam
    // Sticker ink (`--elevation-sticker` colour); the only hard shadow left in raft.
    val ShadowBlack: Color get() = RaftAppThemeState.colors.ink
    // Web raft surfaces and secondary ink, for primitives migrating off the fixed
    // SurfaceWhite / TextMutedGray literals.
    val Canvas: Color get() = RaftAppThemeState.colors.layerCanvas
    val Card: Color get() = RaftAppThemeState.colors.layerCard
    val Popover: Color get() = RaftAppThemeState.colors.layerPopover
    val TextMuted: Color get() = RaftAppThemeState.colors.foregroundMuted

    // raft-ui 0.7 semantic roles the primitives draw with (foundation.css). Themed ones
    // follow light/dark through [RaftAppThemeState]; the solid "sticker" fills are the same
    // colour in both modes, so they read straight from the palette.
    // Text and icon ink ladder.
    val ForegroundMuted: Color get() = RaftAppThemeState.colors.foregroundMuted
    val ForegroundHint: Color get() = RaftAppThemeState.colors.foregroundHint
    val ForegroundDisabled: Color get() = RaftAppThemeState.colors.foregroundDisabled
    val ForegroundInverse: Color get() = RaftAppThemeState.colors.foregroundInverse
    // Opaque neutral fills: resting/disabled control fill and the 8% pressed wash.
    val FillMuted: Color get() = RaftAppThemeState.colors.fillMuted
    val FillStrong: Color get() = RaftAppThemeState.colors.fillStrong
    val FillPressed: Color get() = RaftAppThemeState.colors.fillMedium
    // Pressed wash on the yellow frame (`fill-frame-pressed`), e.g. header controls.
    val FillFramePressed: Color get() = RaftAppThemeState.colors.fillFrameMedium
    // `--line-field` (input ink); card edges and menu separators use [BorderHairline].
    val LineField: Color get() = RaftAppThemeState.colors.lineField
    // The yellow frame (`--layer-frame`) and the overlay backdrop.
    val Frame: Color get() = RaftAppThemeState.colors.layerFrame
    val Backdrop: Color get() = RaftAppThemeState.colors.layerBackdrop
    // State washes (`-soft`) and readable state ink (`-strong`).
    val BrandSoft: Color get() = RaftAppThemeState.colors.brandSoft
    val BrandStrong: Color get() = RaftAppThemeState.colors.brandStrong
    val AttentionSoft: Color get() = RaftAppThemeState.colors.attentionSoft
    val AttentionStrong: Color get() = RaftAppThemeState.colors.attentionStrong
    val InfoSoft: Color get() = RaftAppThemeState.colors.infoSoft
    val InfoStrong: Color get() = RaftAppThemeState.colors.infoStrong
    val SuccessSoft: Color get() = RaftAppThemeState.colors.successSoft
    val SuccessStrong: Color get() = RaftAppThemeState.colors.successStrong
    val WarningSoft: Color get() = RaftAppThemeState.colors.warningSoft
    val WarningStrong: Color get() = RaftAppThemeState.colors.warningStrong
    val DangerSoft: Color get() = RaftAppThemeState.colors.dangerSoft
    val DangerStrong: Color get() = RaftAppThemeState.colors.dangerStrong
    val InactiveSoft: Color get() = RaftAppThemeState.colors.inactiveSoft
    // Sticker solids (`bg-brand`, `bg-attention`, ...): ink type on colour in both modes.
    // `brand` follows the server theme (Boring Gray grays it), so it reads the current colours.
    val Brand: Color get() = RaftAppThemeState.colors.brand
    // raft-ui 0.33 #791: their own values, not `brand`, so a theme that grays the brand keeps
    // them yellow. `Selected`: where you are and what is on (a selected row, a switch).
    // `You`: what is addressed to you (a mention of you, a search hit).
    val Selected = RaftUiPalette.selected
    val You = RaftUiPalette.you
    val Attention = RaftUiPalette.attention
    val Info = RaftUiPalette.info
    val Success = RaftUiPalette.success
    val Warning = RaftUiPalette.warning
    val Danger = RaftUiPalette.danger
    val Inactive = RaftUiPalette.inactive
    val StickerInk = RaftUiPalette.stickerInk
    val StickerPaper = RaftUiPalette.stickerPaper
    // 12% ink laid over a pressed sticker (`press-overlay-sticker`).
    val StickerPressed = RaftUiPalette.stickerMedium
    // Die-cut edge around stickers: transparent in light, a 35% paper ring in dark.
    val StickerEdge: Color get() = RaftAppThemeState.colors.stickerEdge
    // Presence lights (`--presence-*`): fixed meanings, same in both modes.
    val PresenceOnline = RaftUiPalette.presenceOnline
    val PresenceBusy = RaftUiPalette.presenceBusy
    val PresenceError = RaftUiPalette.presenceError
    val PresenceOffline = RaftUiPalette.presenceOffline
    val PresenceExternal = RaftUiPalette.presenceExternal
    // Colour of the overlay float shadow (`--elevation-float`): ink at 32% in light,
    // black at 80% in dark. Only overlays (menus, popovers, dialogs) cast it.
    val OverlayShadow: Color
        get() =
            if (RaftAppThemeState.isDark) {
                RaftUiPalette.black.copy(alpha = 0.8f)
            } else {
                RaftAppThemeState.colors.ink.copy(alpha = 0.32f)
            }

    const val BrandYellowArgb = "#FFFFD440"
    val SurfaceWhiteArgb: String get() = raftArgbHex(SurfaceWhite)
    // Kuikly string-colour callsites; themed ones derive from their Color token.
    val TextBlackArgb: String get() = raftArgbHex(TextBlack)
    val TextMutedGrayArgb: String get() = raftArgbHex(TextMutedGray)
    val BorderBlackArgb: String get() = raftArgbHex(BorderBlack)
    val ShadowBlackArgb: String get() = raftArgbHex(ShadowBlack)
    const val AccentOrangeArgb = "#FFF8A16F"
    const val AccentRedArgb = "#FFF97264"
}

/** `#AARRGGBB` for Kuikly APIs that take a colour string. */
internal fun raftArgbHex(color: Color): String {
    fun channel(value: Float): String = (value * 255f).roundToInt().coerceIn(0, 255).toString(16).padStart(2, '0').uppercase()
    return "#" + channel(color.alpha) + channel(color.red) + channel(color.green) + channel(color.blue)
}

internal object RaftAppSpacing {
    val Xxs = 2.dp
    val Xs = 4.dp
    val Sm = 8.dp
    val Md = 16.dp
    val Lg = 24.dp
    val Xl = 32.dp
}

// raft-ui 0.6.0 has three line weights: hairline (1dp at 15% ink), seam (1dp at 45%
// ink) and control ink (1.5dp). Default/Strong map onto control ink so existing
// brutal 2dp/3dp borders come out at the raft weight.
internal object RaftAppStroke {
    val Thin = 1.dp
    val Control = 1.5.dp
    val Default = Control
    val Strong = 2.dp
}

// raft-ui 0.6.0 radii (styles.css --radius-*).
internal object RaftAppRadius {
    val None = 0.dp
    val Xs = 2.dp
    val Sm = 4.dp
    val Sticker = 4.dp
    val Chip = 6.dp
    val Control = 8.dp
    val Container = 10.dp
    val Dialog = 16.dp
}

internal object RaftAppSize {
    val MinTouchTarget = 48.dp
    val IconButton = 44.dp
    val HeaderIcon = 36.dp
    // raft panel heads are 56px (48px under 600px window height). This is the touch head; the
    // heads themselves read RaftTheme.controls.headHeight, 44 under a mouse or trackpad (sizing
    // v12, raft-ui 0.65 desktop density).
    val PageHeaderHeight = RaftUiComponentTokens.Touch.headerHeight
    val PageHeaderContentHeight = PageHeaderHeight - RaftAppStroke.Default
    // raft-ui MobileNav bar, without the safe-area inset.
    val BottomBarHeight = 60.dp
}

// raft-ui 0.6.0: controls never cast a shadow (`--theme-shadow-xs/sm/md` are 0); only
// stickers keep a hard 4px offset and only overlays float. [Sticker] is the one hard offset.
internal object RaftShadow {
    val Sticker = 4.dp
}

// One FontFamily per weight, dispatched by hand: the native hosts resolve a face by its name
// ("SpaceGrotesk-Bold"), so the weight lives in the font name.

/**
 * The Raft Design System fixes the faces (raft-ui fonts.css): Space Grotesk is what people say,
 * Space Mono is what machines write. There is no user font setting; the Web has none either.
 */
private fun raftFace(name: String, weight: FontWeight): FontFamily =
    FontFamily(KuiklyFont(name, weight, FontStyle.Normal))

private val SpaceGroteskLight = raftFace("SpaceGrotesk-Light", FontWeight.Light)
private val SpaceGroteskRegular = raftFace("SpaceGrotesk-Regular", FontWeight.Normal)
private val SpaceGroteskMedium = raftFace("SpaceGrotesk-Medium", FontWeight.Medium)
private val SpaceGroteskSemiBold = raftFace("SpaceGrotesk-SemiBold", FontWeight.SemiBold)
private val SpaceGroteskBold = raftFace("SpaceGrotesk-Bold", FontWeight.Bold)
private val SpaceGroteskFamilies = setOf(
    SpaceGroteskLight,
    SpaceGroteskRegular,
    SpaceGroteskMedium,
    SpaceGroteskSemiBold,
    SpaceGroteskBold
)
// Space Mono ships only Regular (400) and Bold (700).
private val SpaceMonoRegular = raftFace("SpaceMono-Regular", FontWeight.Normal)
private val SpaceMonoBold = raftFace(RaftSpaceMonoBoldFaceName, FontWeight.Bold)

/** Space Mono Bold's PostScript name (iOS registers it through UIAppFonts). */
internal const val RaftSpaceMonoBoldFaceName = "SpaceMono-Bold"

/** Is this one of the per-weight Space Grotesk families the tokens encode a weight into? */
private fun isRaftEncodedFamily(fontFamily: FontFamily?): Boolean =
    fontFamily != null && fontFamily in SpaceGroteskFamilies

internal fun raftFontFamilyForWeight(fontWeight: FontWeight?): FontFamily {
    val weight = fontWeight ?: FontWeight.Normal
    return when {
        weight >= FontWeight.Bold -> SpaceGroteskBold
        weight >= FontWeight.SemiBold -> SpaceGroteskSemiBold
        weight >= FontWeight.Medium -> SpaceGroteskMedium
        weight >= FontWeight.Light && weight < FontWeight.Normal -> SpaceGroteskLight
        else -> SpaceGroteskRegular
    }
}

/**
 * One family holding every bundled weight of [role] ("sans" or "mono"). The per-weight families
 * above encode the weight in the face name; the designsystem module's type tokens pick a weight
 * with `copy(fontWeight = …)` the way CSS does, which needs every weight in one family. Space
 * Mono ships only Regular and Bold.
 */
internal fun raftMultiWeightFontFamily(role: String): FontFamily =
    if (role == "mono") RaftMonoMultiWeightFamily else RaftSansMultiWeightFamily

private val RaftSansMultiWeightFamily: FontFamily by lazy {
    FontFamily(
        listOf(
            FontWeight.Light to "Light",
            FontWeight.Normal to "Regular",
            FontWeight.Medium to "Medium",
            FontWeight.SemiBold to "SemiBold",
            FontWeight.Bold to "Bold"
        ).map { (weight, suffix) -> KuiklyFont("SpaceGrotesk-$suffix", weight, FontStyle.Normal) }
    )
}

private val RaftMonoMultiWeightFamily: FontFamily by lazy {
    FontFamily(
        KuiklyFont("SpaceMono-Regular", FontWeight.Normal, FontStyle.Normal),
        KuiklyFont("SpaceMono-Bold", FontWeight.Bold, FontStyle.Normal)
    )
}

private fun FontFamily.encodedSpaceGroteskWeight(): FontWeight? =
    when (this) {
        SpaceGroteskBold -> FontWeight.Bold
        SpaceGroteskSemiBold -> FontWeight.SemiBold
        SpaceGroteskMedium -> FontWeight.Medium
        SpaceGroteskRegular -> FontWeight.Normal
        SpaceGroteskLight -> FontWeight.Light
        else -> null
    }

/**
 * The PostScript name of a Space Grotesk token's face ("SpaceGrotesk-Bold"), the name a native
 * host resolves with `UIFont(name:size:)` (the faces are registered through UIAppFonts); null for
 * any other family.
 */
internal fun TextStyle.raftSpaceGroteskFaceName(): String? =
    when (fontFamily) {
        SpaceGroteskBold -> "SpaceGrotesk-Bold"
        SpaceGroteskSemiBold -> "SpaceGrotesk-SemiBold"
        SpaceGroteskMedium -> "SpaceGrotesk-Medium"
        SpaceGroteskRegular -> "SpaceGrotesk-Regular"
        SpaceGroteskLight -> "SpaceGrotesk-Light"
        else -> null
    }

private fun renderedSpaceGroteskWeight(fontFamily: FontFamily, requestedWeight: FontWeight): FontWeight =
    if (raftPlatformPreservesEncodedFontWeightForFallback()) {
        fontFamily.encodedSpaceGroteskWeight() ?: requestedWeight
    } else {
        FontWeight.Normal
    }

// Mono resolves through the same per-weight name encoding. Space Mono ships only Regular (400)
// and Bold (700), so every lighter weight collapses to Regular (asking for a missing mono weight
// would fall back to the SANS face).
internal fun raftMonoFamilyForWeight(fontWeight: FontWeight?): FontFamily =
    if ((fontWeight ?: FontWeight.Normal) >= FontWeight.Bold) SpaceMonoBold else SpaceMonoRegular

// Convenience token for the common regular-weight mono callsites (task numbers,
// timestamps, counts, handles, codes). Use raftMonoFamilyForWeight() when a
// callsite needs bold mono.
internal val RaftMonoFamily: FontFamily
    get() = raftMonoFamilyForWeight(FontWeight.Normal)

/** Is this the code face (Space Mono, or a span asking for monospace)? Code keeps no CJK/Latin gaps. */
internal fun isRaftMonoFamily(fontFamily: FontFamily?): Boolean =
    fontFamily != null &&
        (fontFamily == FontFamily.Monospace || fontFamily == SpaceMonoRegular || fontFamily == SpaceMonoBold ||
            fontFamily == RaftMonoMultiWeightFamily)

private fun TextStyle.withRaftRenderedFontWeight(): TextStyle {
    val family = fontFamily?.takeIf { isRaftEncodedFamily(it) } ?: return this
    return copy(fontWeight = renderedSpaceGroteskWeight(family, fontWeight ?: FontWeight.Normal))
}

private fun raftTextStyle(
    fontWeight: FontWeight,
    fontSize: TextUnit,
    lineHeight: TextUnit,
    letterSpacing: TextUnit
): TextStyle {
    val fontFamily = raftFontFamilyForWeight(fontWeight)
    return TextStyle(
        fontFamily = fontFamily,
        fontWeight = renderedSpaceGroteskWeight(fontFamily, fontWeight),
        fontSize = fontSize,
        lineHeight = lineHeight,
        letterSpacing = letterSpacing
    ).withRaftTextRendering()
}

internal fun TextStyle.withRaftFontWeight(fontWeight: FontWeight): TextStyle {
    val fontFamily = raftFontFamilyForWeight(fontWeight)
    return copy(
        fontFamily = fontFamily,
        fontWeight = renderedSpaceGroteskWeight(fontFamily, fontWeight)
    ).withRaftTextRendering()
}

// A SpanStyle carries no paragraph attributes (line height style, text motion): spans inherit
// them from the paragraph style of the text they sit in, which the RaftType tokens set.
internal fun raftSpanStyleForWeight(fontWeight: FontWeight): SpanStyle {
    val fontFamily = raftFontFamilyForWeight(fontWeight)
    return SpanStyle(
        fontFamily = fontFamily,
        fontWeight = renderedSpaceGroteskWeight(fontFamily, fontWeight)
    )
}

internal fun TextStyle.withResolvedRaftFontFamily(): TextStyle = resolveRaftFontFamily().withRaftTextRendering()

private fun TextStyle.resolveRaftFontFamily(): TextStyle {
    val requestedWeight = fontWeight
    return when {
        fontFamily == null ->
            raftFontFamilyForWeight(requestedWeight).let { family ->
                copy(
                    fontFamily = family,
                    fontWeight = renderedSpaceGroteskWeight(family, requestedWeight ?: FontWeight.Normal)
                )
            }
        isRaftEncodedFamily(fontFamily) && requestedWeight != null && requestedWeight != FontWeight.Normal ->
            raftFontFamilyForWeight(requestedWeight).let { family ->
                copy(fontFamily = family, fontWeight = renderedSpaceGroteskWeight(family, requestedWeight))
            }
        else ->
            withRaftRenderedFontWeight()
    }
}

/**
 * The raft-design Typography scale (designsystem [RaftTypography], 1:1 with raft-ui styles.css
 * `--text-*`), read here for its numbers only: size, line height, tracking and default weight.
 * The family comes from the per-weight Space Grotesk faces above, so the families passed in are
 * placeholders.
 */
private val RaftScaleCompact: RaftTypography =
    RaftTypography.from(RaftFonts(sans = FontFamily.SansSerif, mono = FontFamily.Monospace))

/** `text-mono-meta` at the phone scale, for text a host draws (the native bar's member count). */
internal val RaftMonoMeta: TextStyle get() = RaftScaleCompact.monoMeta

private val RaftScaleWide: RaftTypography =
    RaftTypography.from(RaftFonts(sans = FontFamily.SansSerif, mono = FontFamily.Monospace), scale = DesignSystemScale.Wide)

/**
 * The type scale the app's [build.raft.app.components.RaftDesignSystemTheme] resolved
 * ([build.raft.designsystem.theme.RaftTheme.typeScale]: wide on a wide window with a mouse or
 * trackpad only, as raft-ui's desktop type). Snapshot state, so text styled through [RaftType] recomposes when a
 * window crosses it.
 */
internal object RaftAppTypeScale {
    var scale by mutableStateOf(DesignSystemScale.Compact)
}

/**
 * Points [RaftAppTypeScale] at the enclosing designsystem theme's type scale ([RaftTheme.typeScale]:
 * the window's width and the input in use, or the platform's guess before the window is measured), in composition and
 * before [content] composes, so every [RaftType] text in [content] draws its first frame at the
 * window's scale. The page host ([build.raft.app.compat.pager.RaftPagerHost]) runs this round
 * every page, so text a page draws before (or outside) any [build.raft.app.components.RaftDesignSystemTheme]
 * (a cached first frame, a launch state) does not start at the phone scale on a wide window and
 * switch once the first design-system theme composes.
 *
 * The current value is read without observing it: a second window at another width writing its
 * own scale must not recompose this one into writing back.
 */
@Composable
internal fun RaftProvideAppTypeScale(content: @Composable () -> Unit) {
    val scale = RaftTheme.typeScale
    if (Snapshot.withoutReadObservation { RaftAppTypeScale.scale } != scale) RaftAppTypeScale.scale = scale
    content()
}

private val RaftScale: RaftTypography
    get() = if (RaftAppTypeScale.scale == DesignSystemScale.Wide) RaftScaleWide else RaftScaleCompact

private fun raftTextStyle(token: TextStyle, fontWeight: FontWeight = token.fontWeight ?: FontWeight.Normal): TextStyle =
    raftTextStyle(fontWeight, token.fontSize, token.lineHeight, token.letterSpacing)

/**
 * The one content text size: message text, the composer, body copy and sidebar conversation
 * names all read from here so they stay the same size. Lead decision 2026-10-19: the type scale
 * follows raft-design Typography, so content is `text-body` 16/24 (the 14sp body is retired).
 */
internal object RaftTextSize {
    val Content: TextUnit get() = RaftScale.body.fontSize
    val ContentLineHeight: TextUnit get() = RaftScale.body.lineHeight
}

/**
 * The legacy role names, each pointing at a raft-design Typography token (weights per the
 * Typography page's "Weights by use"). New code should prefer the designsystem's
 * `RaftTheme.typography` directly.
 */
internal object RaftType {
    // GETTERS, not vals: the UI-text locale ([raftUiTextLocaleList]) follows the app language,
    // which can change at runtime.

    /** `text-title` 22/28 700, -0.01em. */
    val PageTitle: TextStyle
        get() = raftTextStyle(RaftScale.title)
    /** `text-headline` 17/22 700: page, panel, dialog and empty-state titles (web PanelHeader, TabRootBar). */
    val Headline: TextStyle
        get() = raftTextStyle(RaftScale.headline)
    /** `text-callout` 14/20 400: empty-state details, previews, list values. */
    val Callout: TextStyle
        get() = raftTextStyle(RaftScale.callout)
    /** `text-subhead` 15/20 400: auth intro descriptions, dialog bodies, profile descriptions. */
    val Subhead: TextStyle
        get() = raftTextStyle(RaftScale.subhead)
    /** `text-footnote` 13/18 400: hints, secondary detail lines. */
    val Footnote: TextStyle
        get() = raftTextStyle(RaftScale.footnote)
    /**
     * raft-ui sidebar group / section label: `text-footnote font-bold normal-case
     * tracking-normal` (13/18 700), source case, no tracking.
     */
    val SectionLabel: TextStyle
        get() = raftTextStyle(RaftScale.footnote, FontWeight.Bold)
    /** `text-body` 16/24 400. */
    val Body: TextStyle
        get() = raftTextStyle(RaftScale.body)
    /** `text-caption` 12/16 500. */
    val Caption: TextStyle
        get() = raftTextStyle(RaftScale.caption)
    /** `text-callout` 14/20 at 500, the menu-item weight: row titles, menu items, quiet actions. */
    val Button: TextStyle
        get() = raftTextStyle(RaftScale.callout, FontWeight.Medium)
    /** `text-subhead` 15/20 700: buttons. */
    val ButtonBold: TextStyle
        get() = raftTextStyle(RaftScale.subhead, FontWeight.Bold)
    /** `text-label` 11/13 600: tab bar labels. */
    val TabLabel: TextStyle
        get() = raftTextStyle(RaftScale.label)
    /** `--field-*` 16/24 400. Typed text is user content: Simplified Chinese Han forms, like the Web. */
    val Input: TextStyle
        get() = raftTextStyle(RaftScale.field).withRaftUserContentLocale()
    /** Sidebar conversation names: `text-body` at 600 (raft-ui phone sidebar rows). */
    val ListItem: TextStyle
        get() = raftTextStyle(RaftScale.body, FontWeight.SemiBold)
    /** Selected / loud-unread sidebar names: `text-body` at 700. */
    val ListItemBold: TextStyle
        get() = raftTextStyle(RaftScale.body, FontWeight.Bold)
}
