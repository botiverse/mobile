package build.raft.designsystem.vcase

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import build.raft.designsystem.components.RaftDialogSheetLink
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import build.raft.designsystem.components.LocalRaftFocusedPreview
import build.raft.designsystem.components.LocalRaftPressedPreview
import build.raft.designsystem.components.LocalRaftSpinnerStillStep
import build.raft.designsystem.components.RaftAvatar
import build.raft.designsystem.components.RaftAvatarAttentionLight
import build.raft.designsystem.components.RaftAvatarBadgeBox
import build.raft.designsystem.components.RaftAvatarBadgePosition
import build.raft.designsystem.components.RaftAvatarSize
import build.raft.designsystem.components.RaftAvatarType
import build.raft.designsystem.components.RaftBanner
import build.raft.designsystem.components.RaftBannerSize
import build.raft.designsystem.components.RaftBannerStatus
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonSize
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftCheckbox
import build.raft.designsystem.components.RaftCheckboxIndicator
import build.raft.designsystem.components.RaftCheckboxRow
import build.raft.designsystem.components.RaftCheckboxShape
import build.raft.designsystem.components.RaftDialogHeader
import build.raft.designsystem.components.RaftDialogSheetCenteredSurface
import build.raft.designsystem.components.RaftDialogSheetSurface
import build.raft.designsystem.components.RaftDialogSize
import build.raft.designsystem.components.RaftDialogSurface
import build.raft.designsystem.components.RaftDrawerDetent
import build.raft.designsystem.components.RaftDrawerFill
import build.raft.designsystem.components.RaftDrawerSurface
import build.raft.designsystem.components.RaftDropdownMenu
import build.raft.designsystem.components.RaftField
import build.raft.designsystem.components.RaftFieldDescriptionPosition
import build.raft.designsystem.components.RaftFieldItem
import build.raft.designsystem.components.RaftFieldLabelSize
import build.raft.designsystem.components.RaftFilterChip
import build.raft.designsystem.components.RaftFormSection
import build.raft.designsystem.components.RaftGlyph
import build.raft.designsystem.components.RaftGlyphIcon
import build.raft.designsystem.components.RaftIconButton
import build.raft.designsystem.components.RaftIconButtonSize
import build.raft.designsystem.components.RaftIconToggleButton
import build.raft.designsystem.components.RaftListRow
import build.raft.designsystem.components.RaftListRowGroup
import build.raft.designsystem.components.RaftListRowVariant
import build.raft.designsystem.components.RaftMenuItem
import build.raft.designsystem.components.RaftMenuLabel
import build.raft.designsystem.components.RaftMenuSearchField
import build.raft.designsystem.components.RaftMenuSeparator
import build.raft.designsystem.components.RaftMenuSurface
import build.raft.designsystem.components.RaftPickerTriggerButton
import build.raft.designsystem.components.RaftPickerTriggerEndMark
import build.raft.designsystem.components.RaftPopoverSurface
import build.raft.designsystem.components.RaftRadio
import build.raft.designsystem.components.RaftRadioGroup
import build.raft.designsystem.components.RaftRadioRow
import build.raft.designsystem.components.RaftSegment
import build.raft.designsystem.components.RaftSegmentedControl
import build.raft.designsystem.components.RaftSelectAction
import build.raft.designsystem.components.RaftSelectOptions
import build.raft.designsystem.components.RaftSelectTrigger
import build.raft.designsystem.components.RaftSheetSurface
import build.raft.designsystem.components.RaftSwitch
import build.raft.designsystem.components.RaftTab
import build.raft.designsystem.components.RaftTabStrip
import build.raft.designsystem.components.RaftTabs
import build.raft.designsystem.components.RaftTabsVariant
import build.raft.designsystem.components.RaftTextField
import build.raft.designsystem.components.RaftTextFieldAction
import build.raft.designsystem.components.RaftTextFieldClearAction
import build.raft.designsystem.components.RaftTextLink
import build.raft.designsystem.components.RaftTextLinkVariant
import build.raft.designsystem.components.RaftTextarea
import build.raft.designsystem.components.RaftToast
import build.raft.designsystem.components.RaftToastIntent
import build.raft.designsystem.components.RaftToastSurface
import build.raft.designsystem.components.RaftToggleGroup
import build.raft.designsystem.components.RaftToggleGroupItem
import build.raft.designsystem.components.RaftWorkspaceButton
import build.raft.designsystem.components.appendRaftTextLink
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.tokens.RaftStroke
import dev.vcase.VCase

// PR 3 interactive components: one golden per component x appearance holding its state
// matrix (conventions in [ComponentScreenshotTest]). Pressed and focused cells are forced
// through [LocalRaftPressedPreview] / [LocalRaftFocusedPreview]; a real tap's focus ring
// on an input is checked by `RaftInteractionTest`. Popups and dialogs are captured as
// their surfaces (no window, no scrim).
//
// Visual-testing case ids each fixture holds the content of:
// - [textField]: `components.ui.form-field.states`, `library.raft-ui.field-input.states`,
//   `components.ui.slug-input.states` (the `/` input group).
// - [textarea]: `components.ui.textarea.states`, `library.raft-ui.textarea.states`.
// - [field]: `components.ui.form-field.states`; [dialogForm]:
//   `components.home.create-channel.dialog`, `components.members.create-agent.dialog`
//   and `.dialog-error`.
// - [checkbox]: `components.ui.checkbox.states`, `library.raft-ui.checkbox-status.states`,
//   `components.ui.check-marker.states` (the indicator, square and circle).
// - [radio]: `library.raft-ui.label-radio.states`.
// - [switch]: `components.settings.appearance.page` (switch rows).
// - [tabs]: `library.raft-ui.tabs.states`, `screens.members.agent-detail.workspace`.
// - [segmentedControl]: `components.ui.segmented-control.states`,
//   `library.raft-ui.segmented-control.states`, `library.raft-ui.wip-toggle-group.states`.
// - [select]: `components.ui.select.states`, `library.raft-ui.select.states`.
// - [menu]: `components.ui.menu-item.states`, `library.raft-ui.menu-surfaces.states`,
//   `components.ui.selection-popover.states`.
// - [overlays]: `library.raft-ui.wip-overlay-shells.states`,
//   `library.raft-ui.controlled-open-overlays`.
// - [textLink]: raft-ui 0.8.0 TextLink (`text-link/compositions/preview`, `disabled`) and
//   the banner's inline action (`banner/compositions/action`).
// These replace InteractiveComponentScreenshotTest (each _light/_dark).

@VCase("ds.text-field.gallery")
@Composable
fun TextFieldGallery() {
    Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
        Column(Modifier.width(310.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Caption("Input: placeholder, value, focused")
            RaftTextField("", {}, placeholder = "Wug")
            RaftTextField("cindy@slock.ai", {})
            StateCell(focused = true) { RaftTextField("cindy@slock.ai", {}) }
            Caption("Invalid, invalid and focused, disabled")
            RaftTextField("cindy@", {}, invalid = true)
            StateCell(focused = true) { RaftTextField("cindy@", {}, invalid = true) }
            RaftTextField("cindy@slock.ai", {}, enabled = false)
            Caption("Read-only")
            RaftTextField("agt_7f3k29xq", {}, readOnly = true)
        }
        Column(Modifier.width(310.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Caption("InputGroup: prefix, focused (the whole group)")
            RaftTextField("design-lab", {}, prefix = "/")
            StateCell(focused = true) { RaftTextField("partner-workspace", {}, prefix = "/") }
            Caption("Icon addons, suffix, invalid, disabled")
            RaftTextField("", {}, placeholder = "Search channels", leading = { RaftGlyphIcon(RaftGlyph.Search, size = 18.dp) })
            RaftTextField("wug", {}, suffix = "@slock.ai", trailing = { RaftGlyphIcon(RaftGlyph.Info, size = 18.dp) })
            RaftTextField("design lab", {}, prefix = "/", invalid = true)
            RaftTextField("design-lab", {}, prefix = "/", enabled = false)
            Caption("Button addon: clear, copy (pressed), after a suffix, disabled")
            RaftTextField(
                "design",
                {},
                leading = { RaftGlyphIcon(RaftGlyph.Search, size = 18.dp) },
                trailingAction = { RaftTextFieldClearAction({}) },
            )
            StateCell(pressed = true) {
                RaftTextField(
                    "raft.build/invite/7f3k",
                    {},
                    readOnly = true,
                    trailingAction = { RaftTextFieldAction({}, "Copy Invite Link") { RaftGlyphIcon(RaftGlyph.Copy) } },
                )
            }
            RaftTextField("wug", {}, suffix = "@slock.ai", trailingAction = { RaftTextFieldClearAction({}) })
            RaftTextField("wug", {}, enabled = false, trailingAction = { RaftTextFieldClearAction({}, enabled = false) })
        }
    }
}

/** InputGroup with a button addon at the start (web sidebar section dialog: the emoji picker trigger). */
@VCase("ds.text-field-leading-action.gallery")
@Composable
fun TextFieldLeadingActionGallery() {
    Column(Modifier.width(310.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Caption("Start button addon: placeholder, value, focused, pressed, disabled")
        RaftTextField("", {}, placeholder = "My Project", leadingAction = { RaftTextFieldAction({}, "Choose Emoji") { RaftGlyphIcon(RaftGlyph.Info) } })
        RaftTextField("Design lab", {}, leadingAction = { RaftTextFieldAction({}, "Choose Emoji") { RaftGlyphIcon(RaftGlyph.Info) } })
        StateCell(focused = true) {
            RaftTextField("Design lab", {}, leadingAction = { RaftTextFieldAction({}, "Choose Emoji") { RaftGlyphIcon(RaftGlyph.Info) } })
        }
        StateCell(pressed = true) {
            RaftTextField("Design lab", {}, leadingAction = { RaftTextFieldAction({}, "Choose Emoji") { RaftGlyphIcon(RaftGlyph.Info) } })
        }
        RaftTextField(
            "Design lab",
            {},
            enabled = false,
            leadingAction = { RaftTextFieldAction({}, "Choose Emoji", enabled = false) { RaftGlyphIcon(RaftGlyph.Info) } },
        )
    }
}

/** A value too long for a one-line field (raft-ui 0.120.11): an ellipsis, unless people are typing in it. */
@VCase("ds.text-field-long-value.gallery")
@Composable
fun TextFieldLongValueGallery() {
    val model = "accounts/fireworks/routers/deepseek-v4p1-flash-1214-us-spot-long"
    Column(Modifier.width(310.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Caption("At rest, focused, a value that fits")
        RaftTextField(model, {})
        StateCell(focused = true) { RaftTextField(model, {}) }
        RaftTextField("deepseek-v4p1", {})
        Caption("Read-only, disabled, invalid")
        RaftTextField(model, {}, readOnly = true)
        RaftTextField(model, {}, enabled = false)
        RaftTextField(model, {}, invalid = true)
        Caption("InputGroup: prefix and suffix, icon and button addons")
        RaftTextField(model, {}, prefix = "/", suffix = "@slock.ai")
        RaftTextField(
            model,
            {},
            leading = { RaftGlyphIcon(RaftGlyph.Search, size = 18.dp) },
            trailingAction = { RaftTextFieldClearAction({}) },
        )
        Caption("A password")
        RaftTextField(model, {}, visualTransformation = PasswordVisualTransformation())
        Caption("Chinese")
        RaftTextField("这个频道用来讨论设计系统里所有输入框的长文本截断规则和例外情况", {})
    }
}

@VCase("ds.textarea.gallery")
@Composable
fun TextareaGallery() {
    Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
        Column(Modifier.width(310.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Caption("Placeholder, value with counter")
            RaftTextarea("", {}, placeholder = "What should the agent do first?")
            RaftTextarea("Review the release notes and post a summary in #design.", {}, limit = 280)
            Caption("Focused")
            StateCell(focused = true) { RaftTextarea("Review the release notes.", {}) }
        }
        Column(Modifier.width(310.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Caption("Over the limit, in an invalid field")
            RaftField(label = "Agreement", error = "Agreement body must be shorter.") {
                RaftTextarea("This agreement copy is too long for the configured limit.", {}, limit = 40)
            }
            Caption("Disabled")
            RaftTextarea("Review the release notes.", {}, enabled = false, limit = 280)
        }
    }
}

@VCase("ds.field.gallery")
@Composable
fun FieldGallery() {
    Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
        Column(Modifier.width(310.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            RaftField(label = "Email") { RaftTextField("cindy@slock.ai", {}) }
            RaftField(label = "Description", description = "Shown in channel discovery.", optional = true) {
                RaftTextField("Visual parity fixture", {})
            }
            RaftField(label = "Server name", error = "Name is required", required = true) {
                RaftTextField("", {}, placeholder = "Raft Labs")
            }
            RaftField(label = "Workspace", description = "Set by your admin.", enabled = false) {
                RaftTextField("raft-labs", {}, prefix = "/")
            }
            RaftField(label = "Small label", labelSize = RaftFieldLabelSize.Sm) { RaftTextField("", {}, placeholder = "Wug") }
            Caption("Label row trailing: a switch, a text link")
            RaftField(
                label = "Custom instructions",
                labelTrailing = { RaftSwitch(checked = true, onCheckedChange = {}, label = "Use Custom Instructions") },
            ) { RaftTextField("Answer in English.", {}) }
            RaftField(
                label = "Allowed domains for sign-in by email link",
                optional = true,
                labelTrailing = { RaftTextLink("Clear", {}, style = RaftTheme.typography.footnote) },
            ) { RaftTextField("slock.ai", {}) }
            Caption("FieldItem md, sm: the control on the label's first line")
            RaftFieldItem("Don't remind me again") { RaftCheckbox(true, {}) }
            RaftFieldItem("Don't remind me again", size = RaftFieldLabelSize.Sm) { RaftCheckbox(true, {}) }
            RaftFieldItem("Send as a task", description = "Leaving this off posts an ordinary message.") { RaftCheckbox(false, {}) }
        }
        Column(Modifier.width(340.dp)) {
            Caption("FormSection: sections of a wide dialog", Modifier.padding(bottom = 12.dp))
            RaftFormSection("Identity", first = true, description = "How people see the agent.") {
                RaftField(label = "Name") { RaftTextField("Wug", {}) }
            }
            RaftFormSection("Runtime", status = "Optional") {
                RaftField(label = "Model") { RaftSelectTrigger("Claude Sonnet", {}) }
            }
        }
    }
}

/**
 * [RaftField] with [RaftFieldDescriptionPosition.BelowLabel] (web ActionCardChoiceField): the
 * description under the label, above the options, and still there with the error under them.
 */
@VCase("ds.field.description-below-label")
@Composable
fun FieldDescriptionBelowLabel() {
    Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
        Column(Modifier.width(310.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            RaftField(label = "Which time zone?", description = "All times are UTC.", descriptionPosition = RaftFieldDescriptionPosition.BelowLabel) {
                RaftTextField("UTC", {})
            }
            RaftField(
                label = "Which time zone?",
                description = "All times are UTC.",
                error = "Choose an option first.",
                required = true,
                descriptionPosition = RaftFieldDescriptionPosition.BelowLabel,
            ) { RaftTextField("", {}, placeholder = "UTC") }
        }
        Column(Modifier.width(310.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Caption("The default: under the control, the error in its place")
            RaftField(label = "Which time zone?", description = "All times are UTC.", error = "Choose an option first.") {
                RaftTextField("", {}, placeholder = "UTC")
            }
            RaftField(label = "Which time zone?", description = "All times are UTC.", enabled = false, descriptionPosition = RaftFieldDescriptionPosition.BelowLabel) {
                RaftTextField("UTC", {})
            }
        }
    }
}

@VCase("ds.dialog-form.gallery")
@Composable
fun DialogFormGallery() {
    Row(horizontalArrangement = Arrangement.spacedBy(32.dp), verticalAlignment = Alignment.Top) {
        Box(Modifier.width(358.dp).padding(bottom = 24.dp)) {
            RaftDialogSurface(
                title = "Create Channel",
                onClose = {},
                footer = {
                    RaftButton("Cancel", {}, variant = RaftButtonVariant.Ghost, size = RaftButtonSize.Lg)
                    RaftButton("Create Channel", {}, variant = RaftButtonVariant.Primary, size = RaftButtonSize.Lg)
                },
            ) {
                RaftField(label = "Name") { RaftTextField("launch-week", {}, prefix = "#") }
                RaftField(label = "Description", optional = true, description = "Shown in channel discovery.") {
                    RaftTextField("", {}, placeholder = "What is this channel about?")
                }
                RaftCheckboxRow("Make private", checked = false, onCheckedChange = {}, description = "Only invited people can find it.")
            }
        }
        Box(Modifier.width(358.dp).padding(bottom = 24.dp)) {
            RaftDialogSurface(
                title = "Create Agent",
                onClose = {},
                footer = {
                    RaftButton("Cancel", {}, variant = RaftButtonVariant.Ghost, size = RaftButtonSize.Lg)
                    RaftButton("Create Agent", {}, variant = RaftButtonVariant.Primary, size = RaftButtonSize.Lg)
                },
            ) {
                RaftField(label = "Name", error = "Enter a name for the agent.") {
                    RaftTextField("", {}, placeholder = "Wug")
                }
                RaftField(label = "Runtime") { RaftSelectTrigger(null, {}, placeholder = "Select a runtime") }
                RaftBanner("Agents run on this computer while the app is open.", RaftBannerStatus.Info, size = RaftBannerSize.Sm)
            }
        }
    }
}

/**
 * raft-ui DialogFooter (#673, #727): a footer whose row fits stays one row at the end; one
 * that doesn't (a long confirm label in a narrow dialog) stacks full width, the confirm on
 * top, and the ghost Cancel takes the ink frame. A sheet's actions are always stacked.
 */
@VCase("ds.dialog-footer-stacked.gallery")
@Composable
fun DialogFooterStackedGallery() {
    Row(horizontalArrangement = Arrangement.spacedBy(32.dp), verticalAlignment = Alignment.Top) {
        Box(Modifier.width(300.dp).padding(bottom = 24.dp)) {
            RaftDialogSurface(
                title = "Leave Channel",
                description = "You can join it again from the channel list.",
                footer = {
                    RaftButton("Cancel", {}, variant = RaftButtonVariant.Ghost, size = RaftButtonSize.Lg)
                    RaftButton("Leave Channel", {}, variant = RaftButtonVariant.Danger, size = RaftButtonSize.Lg)
                },
            )
        }
        Box(Modifier.width(300.dp).padding(bottom = 24.dp)) {
            RaftDialogSurface(
                title = "Archive Channel",
                description = "Nobody can post in it until it is restored.",
                footer = {
                    RaftButton("Keep Channel", {}, variant = RaftButtonVariant.Ghost, size = RaftButtonSize.Lg)
                    RaftButton("Archive #release-review", {}, variant = RaftButtonVariant.Warning, size = RaftButtonSize.Lg)
                },
            )
        }
        Box(Modifier.width(300.dp).padding(bottom = 24.dp)) {
            RaftSheetSurface(
                title = "Turn On Notifications",
                description = "Get told when an agent needs you.",
                actions = {
                    RaftButton("Turn On", {}, Modifier.fillMaxWidth(), variant = RaftButtonVariant.Primary, size = RaftButtonSize.Lg)
                    RaftButton("Not Now", {}, Modifier.fillMaxWidth(), variant = RaftButtonVariant.Ghost, size = RaftButtonSize.Lg)
                },
            )
        }
    }
}

@VCase("ds.checkbox.gallery")
@Composable
fun CheckboxGallery() {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Caption("Unchecked, checked, indeterminate x rest, focused, disabled")
        Row(horizontalArrangement = Arrangement.spacedBy(20.dp), verticalAlignment = Alignment.CenterVertically) {
            listOf(false to false, true to false, false to true).forEach { (checked, mixed) ->
                RaftCheckbox(checked, {}, indeterminate = mixed)
                StateCell(focused = true) { RaftCheckbox(checked, {}, indeterminate = mixed) }
                RaftCheckbox(checked, {}, indeterminate = mixed, enabled = false)
            }
        }
        Caption("Indicator (check marker): square, circle x unchecked, checked, indeterminate, disabled")
        Row(horizontalArrangement = Arrangement.spacedBy(20.dp), verticalAlignment = Alignment.CenterVertically) {
            listOf(RaftCheckboxShape.Square, RaftCheckboxShape.Circle).forEach { shape ->
                RaftCheckboxIndicator(checked = false, shape = shape)
                RaftCheckboxIndicator(checked = true, shape = shape)
                RaftCheckboxIndicator(checked = false, shape = shape, indeterminate = true)
                RaftCheckboxIndicator(checked = true, shape = shape, enabled = false)
            }
        }
        Caption("components.ui.check-marker.states")
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            listOf(
                Triple("Square checked", true, RaftCheckboxShape.Square),
                Triple("Square unchecked", false, RaftCheckboxShape.Square),
                Triple("Circle yellow", true, RaftCheckboxShape.Circle),
            ).forEach { (label, checked, shape) ->
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    RaftCheckboxIndicator(checked = checked, shape = shape)
                    RaftText(label, style = RaftTheme.typography.callout.copy(fontWeight = FontWeight.Bold))
                }
            }
        }
        Caption("Rows: label, description, focused, disabled")
        Column(Modifier.width(340.dp)) {
            RaftCheckboxRow("As task", checked = true, onCheckedChange = {})
            RaftCheckboxRow("Notify the channel", checked = false, onCheckedChange = {}, description = "Everyone in #design gets a notification.")
            StateCell(focused = true) { RaftCheckboxRow("Pin to the top", checked = false, onCheckedChange = {}) }
            RaftCheckboxRow("Disabled checked", checked = true, onCheckedChange = {}, enabled = false)
        }
        Caption("A label that wraps: the box stays on its first line")
        Column(Modifier.width(200.dp)) {
            RaftCheckboxRow("Notify everyone in the channel when this is done", checked = true, onCheckedChange = {})
        }
        Caption("FieldItem md, sm; wrapping label; with a description")
        Column(Modifier.width(240.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            RaftFieldItem("Send as a task") { RaftCheckbox(true, {}) }
            RaftFieldItem("Send as a task", size = RaftFieldLabelSize.Sm) { RaftCheckbox(true, {}) }
            RaftFieldItem("A label long enough that it has to wrap onto a second line") { RaftCheckbox(false, {}) }
            RaftFieldItem("Send as a task", description = "Leaving this off posts an ordinary message.") { RaftCheckbox(false, {}) }
        }
    }
}

@VCase("ds.radio.gallery")
@Composable
fun RadioGallery() {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Caption("Off, on x rest, focused, disabled")
        Row(horizontalArrangement = Arrangement.spacedBy(20.dp), verticalAlignment = Alignment.CenterVertically) {
            listOf(false, true).forEach { selected ->
                RaftRadio(selected, {})
                StateCell(focused = true) { RaftRadio(selected, {}) }
                RaftRadio(selected, {}, enabled = false)
            }
        }
        Caption("RadioGroup rows and the warning under them (reset agent)")
        Column(Modifier.width(360.dp)) {
            RaftRadioGroup {
                RaftRadioRow("Restart", selected = true, onClick = {}, description = "Stops the agent and starts it again. Nothing is lost.")
                RaftRadioRow("Reset session", selected = false, onClick = {}, description = "Starts a new conversation. Its memory stays.")
                RaftRadioRow("Full reset", selected = false, onClick = {}, description = "Clears memory and files. You can't undo this.", enabled = false)
            }
            RaftBanner("Wug stops for a few seconds while it restarts.", RaftBannerStatus.Warning, size = RaftBannerSize.Sm)
        }
        Caption("FieldItem md, sm: the radio on the label's first line")
        RaftRadioGroup(Modifier.width(240.dp)) {
            RaftFieldItem("Everyone", Modifier.padding(vertical = 4.dp)) { RaftRadio(true, {}) }
            RaftFieldItem("Only people I follow", Modifier.padding(vertical = 4.dp), size = RaftFieldLabelSize.Sm) { RaftRadio(false, {}) }
        }
    }
}

@VCase("ds.switch.gallery")
@Composable
fun SwitchGallery() {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Caption("Off, on x rest, focused, disabled")
        Row(horizontalArrangement = Arrangement.spacedBy(20.dp), verticalAlignment = Alignment.CenterVertically) {
            listOf(false, true).forEach { on ->
                RaftSwitch(on, {})
                StateCell(focused = true) { RaftSwitch(on, {}) }
                RaftSwitch(on, {}, enabled = false)
            }
        }
        Caption("In settings rows")
        RaftListRowGroup(Modifier.width(360.dp)) {
            RaftListRow("Desktop notifications", variant = RaftListRowVariant.Plain, trailing = { RaftSwitch(true, {}) })
            RaftListRow(
                "Sound",
                variant = RaftListRowVariant.Plain,
                divider = true,
                description = "Play a sound for mentions.",
                trailing = { RaftSwitch(false, {}) },
            )
        }
        Caption("FieldItem md, sm, with a description: the 30dp switch on the label's first line")
        Column(Modifier.width(280.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            RaftFieldItem("Send as a task") { RaftSwitch(true, {}) }
            RaftFieldItem("Send as a task", size = RaftFieldLabelSize.Sm) { RaftSwitch(false, {}) }
            RaftFieldItem("Send as a task", description = "Leaving this off posts an ordinary message.") { RaftSwitch(false, {}) }
        }
    }
}

/** raft-ui `PanelToggleAction` (raft-design panel.md): off is a ghost icon button, on a yellow sticker. */
@VCase("ds.icon-toggle-button.gallery")
@Composable
fun IconToggleButtonGallery() {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Caption("Off, on x rest, pressed, focused, disabled (lg 44dp)")
        listOf(false, true).forEach { on ->
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                val tooltip = if (on) "Close Files" else "Files"
                RaftIconToggleButton(on, {}, tooltip) { RaftGlyphIcon(RaftGlyph.File, size = 22.dp) }
                StateCell(pressed = true) { RaftIconToggleButton(on, {}, tooltip) { RaftGlyphIcon(RaftGlyph.File, size = 22.dp) } }
                StateCell(focused = true) { RaftIconToggleButton(on, {}, tooltip) { RaftGlyphIcon(RaftGlyph.File, size = 22.dp) } }
                RaftIconToggleButton(on, {}, tooltip, enabled = false) { RaftGlyphIcon(RaftGlyph.File, size = 22.dp) }
            }
        }
        Caption("A top bar: Search, Tasks (on), Files, Settings")
        Row(
            Modifier.width(360.dp).height(56.dp).background(RaftTheme.colors.layerCanvas).padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RaftIconButton(onClick = {}, tooltip = "Search", variant = RaftButtonVariant.Ghost, size = RaftIconButtonSize.Lg) {
                RaftGlyphIcon(RaftGlyph.Search, size = 22.dp)
            }
            RaftIconToggleButton(true, {}, "Close Tasks") { RaftGlyphIcon(RaftGlyph.Check, size = 22.dp) }
            RaftIconToggleButton(false, {}, "Files") { RaftGlyphIcon(RaftGlyph.File, size = 22.dp) }
            RaftIconButton(onClick = {}, tooltip = "Settings", variant = RaftButtonVariant.Ghost, size = RaftIconButtonSize.Lg) {
                RaftGlyphIcon(RaftGlyph.Ellipsis, size = 22.dp)
            }
        }
    }
}

@VCase("ds.tabs.gallery")
@Composable
fun TabsGallery() {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Caption("Default: selected, rest, pressed, focused, disabled")
        RaftTabs {
            RaftTab("Workspace", selected = true, onClick = {}, icon = { RaftGlyphIcon(RaftGlyph.Copy) })
            RaftTab("Profile", selected = false, onClick = {}, icon = { RaftGlyphIcon(RaftGlyph.Info) })
            StateCell(pressed = true) { RaftTab("Activity", selected = false, onClick = {}) }
            StateCell(focused = true) { RaftTab("Tasks", selected = false, onClick = {}) }
            RaftTab("Billing", selected = false, onClick = {}, enabled = false)
        }
        Caption("Selected pressed, selected focused")
        RaftTabs {
            StateCell(pressed = true) { RaftTab("Workspace", selected = true, onClick = {}) }
            StateCell(focused = true) { RaftTab("Profile", selected = true, onClick = {}) }
        }
        Caption("Tab strip of a panel (agent detail), 390dp")
        Box(Modifier.width(390.dp)) {
            RaftTabStrip {
                RaftTab("Profile", selected = false, onClick = {})
                RaftTab("Workspace", selected = true, onClick = {}, icon = { RaftGlyphIcon(RaftGlyph.Copy) })
                RaftTab("Activity", selected = false, onClick = {})
                RaftTab("Settings", selected = false, onClick = {})
            }
        }
        Caption("Overflowing strip, 260dp: first tab selected and focused, the end fades")
        Box(Modifier.width(260.dp)) {
            RaftTabStrip {
                StateCell(focused = true) { RaftTab("Profile", selected = true, onClick = {}) }
                RaftTab("Workspace", selected = false, onClick = {})
                RaftTab("Activity", selected = false, onClick = {})
                RaftTab("Settings", selected = false, onClick = {})
                RaftTab("Billing", selected = false, onClick = {})
            }
        }
        Caption("Underline: selected, rest, pressed, focused, disabled")
        RaftTabs(variant = RaftTabsVariant.Underline) {
            RaftTab("Messages", selected = true, onClick = {})
            RaftTab("Files", selected = false, onClick = {})
            StateCell(pressed = true) { RaftTab("Tasks", selected = false, onClick = {}) }
            StateCell(focused = true) { RaftTab("Pins", selected = false, onClick = {}) }
            RaftTab("Links", selected = false, onClick = {}, enabled = false)
        }
    }
}

// Frames for the overflowing track to scroll its selected segment into view.
@VCase("ds.segmented-control.gallery", settleFrames = 3, frameIntervalMs = 0)
@Composable
fun SegmentedControlGallery() {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Caption("Segments with counts")
        RaftSegmentedControl {
            RaftSegment("All", selected = false, onClick = {}, count = "24")
            RaftSegment("Mentions", selected = true, onClick = {}, count = "3")
            RaftSegment("Unread", selected = false, onClick = {}, count = "9")
        }
        Caption("Pressed, selected pressed, focused, disabled")
        RaftSegmentedControl {
            StateCell(pressed = true) { RaftSegment("Light", selected = false, onClick = {}) }
            StateCell(pressed = true) { RaftSegment("Dark", selected = true, onClick = {}) }
            StateCell(focused = true) { RaftSegment("System", selected = false, onClick = {}) }
            RaftSegment("Custom", selected = false, onClick = {}, enabled = false)
        }
        Caption("Full width, 342dp")
        RaftSegmentedControl(Modifier.width(342.dp)) {
            RaftSegment("Light", selected = true, onClick = {}, modifier = Modifier.weight(1f))
            RaftSegment("Dark", selected = false, onClick = {}, modifier = Modifier.weight(1f))
            RaftSegment("System", selected = false, onClick = {}, modifier = Modifier.weight(1f))
        }
        Caption("In a 200dp row: the track shrinks to it, the segments scroll, Unread in view")
        Column(Modifier.width(200.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            RaftSegmentedControl {
                RaftSegment("All", selected = false, onClick = {}, count = "24")
                RaftSegment("Mentions", selected = false, onClick = {}, count = "3")
                RaftSegment("Unread", selected = true, onClick = {}, count = "9")
            }
            // The row's 200dp.
            Box(Modifier.fillMaxWidth().height(2.dp).background(RaftTheme.colors.foregroundHint))
        }
        Caption("ToggleGroup: two pressed, focused, disabled")
        RaftToggleGroup {
            RaftToggleGroupItem("Bold", pressed = true, onPressedChange = {})
            RaftToggleGroupItem("Italic", pressed = true, onPressedChange = {})
            StateCell(focused = true) { RaftToggleGroupItem("Code", pressed = false, onPressedChange = {}) }
            RaftToggleGroupItem("Quote", pressed = false, onPressedChange = {}, enabled = false)
        }
    }
}

@VCase("ds.text-link.gallery")
@Composable
fun TextLinkGallery() {
    val colors = RaftTheme.colors
    val type = RaftTheme.typography
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        listOf(RaftTextLinkVariant.Muted, RaftTextLinkVariant.Strong).forEach { variant ->
            Caption("${variant.name}: rest, pressed, focused, disabled (text-footnote)")
            Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                RaftTextLink("Forgot Password", {}, variant = variant, style = type.footnote)
                StateCell(pressed = true) { RaftTextLink("Forgot Password", {}, variant = variant, style = type.footnote) }
                StateCell(focused = true) { RaftTextLink("Forgot Password", {}, variant = variant, style = type.footnote) }
                RaftTextLink("Log Out", {}, variant = variant, style = type.footnote, enabled = false)
            }
        }
        Caption("Takes the size of the text around it: caption, footnote, callout, body")
        Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            listOf(type.caption, type.footnote, type.callout, type.body).forEach { RaftTextLink("See All", {}, style = it) }
        }
        Caption("Inside a sentence (strong): rest, pressed, focused")
        listOf(false to false, true to false, false to true).forEach { (pressed, focused) ->
            StateCell(pressed = pressed, focused = focused) { Sentence(type.footnote, colors.foregroundMuted) }
        }
        Caption("In body text, wrapping at 240dp: the link wraps with the words (raft-design #1306) and the line keeps its height")
        RaftText(
            buildAnnotatedString {
                append("Your trial ends in three days. To keep your agents running, ")
                appendRaftTextLink("Choose a Plan", {})
                append(" or talk to us.")
            },
            Modifier.width(240.dp),
            style = type.body,
        )
        Caption("Centred under a full-width button (fillMaxWidth, TextAlign.Center)")
        Column(Modifier.width(340.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            RaftButton("Sign In", {}, variant = RaftButtonVariant.Primary, size = RaftButtonSize.Xl, modifier = Modifier.fillMaxWidth())
            RaftText(
                buildAnnotatedString {
                    append("Don't have an account? ")
                    appendRaftTextLink("Create One", {})
                },
                Modifier.fillMaxWidth(),
                style = type.footnote,
                color = colors.foregroundMuted,
                textAlign = TextAlign.Center,
            )
        }
        Caption("A link longer than its line wraps; each line is underlined")
        RaftText(
            buildAnnotatedString {
                appendRaftTextLink("Choose a Plan for Your Whole Team", {})
                append(" now")
            },
            Modifier.width(150.dp),
            style = type.footnote,
        )
        Caption("Banner: a text action inside the description")
        RaftBanner(
            buildAnnotatedString {
                append("Remove an inactive machine before adding another. ")
                appendRaftTextLink("Manage Machines", {})
            },
            RaftBannerStatus.Warning,
            title = "Plan limit reached",
            modifier = Modifier.width(340.dp),
        )
    }
}

@Composable
private fun Sentence(style: TextStyle, color: androidx.compose.ui.graphics.Color) {
    RaftText(
        buildAnnotatedString {
            append("Don't have an account? ")
            appendRaftTextLink("Create One", {})
        },
        style = style,
        color = color,
    )
}

/** raft-ui WorkspaceButton on the frame: at rest, open (its list showing), another server unread. */
@VCase("ds.workspace-button.gallery")
@Composable
fun WorkspaceButtonGallery() {
    Column(
        Modifier.background(RaftTheme.colors.layerFrame).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Caption("Rest, open, another server unread, open + unread")
        listOf(false to false, true to false, false to true, true to true).forEach { (open, unread) ->
            RaftWorkspaceButton(
                name = "Botiverse",
                onClick = {},
                open = open,
                avatar = {
                    RaftAvatarBadgeBox(
                        size = RaftAvatarSize.Sm,
                        position = RaftAvatarBadgePosition.TopRight,
                        badge = { if (unread) RaftAvatarAttentionLight(RaftAvatarSize.Sm, cutout = RaftTheme.colors.layerCanvas) },
                    ) { RaftAvatar(RaftAvatarType.Human, RaftAvatarSize.Sm, initials = "B") }
                },
            )
        }
    }
}

@VCase("ds.select.gallery")
@Composable
fun SelectGallery() {
    Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
        Column(Modifier.width(310.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Caption("Select trigger: value, placeholder, pressed")
            RaftSelectTrigger("Codex", {})
            RaftSelectTrigger(null, {}, placeholder = "Select a role")
            StateCell(pressed = true) { RaftSelectTrigger("Codex", {}) }
            Caption("Focused, invalid, disabled")
            StateCell(focused = true) { RaftSelectTrigger("Codex", {}) }
            RaftSelectTrigger(null, {}, placeholder = "Select a role", invalid = true)
            RaftSelectTrigger(null, {}, placeholder = "Select…", enabled = false)
        }
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Caption("PickerTriggerButton: rest, applied (info-soft)")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                RaftPickerTriggerButton("Status", {})
                RaftPickerTriggerButton("Status: Open", {}, hasValue = true)
            }
            Caption("Pressed, applied pressed, focused")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StateCell(pressed = true) { RaftPickerTriggerButton("Assignee", {}) }
                StateCell(pressed = true) { RaftPickerTriggerButton("Assignee: Wug", {}, hasValue = true) }
                StateCell(focused = true) { RaftPickerTriggerButton("Channel", {}) }
            }
            Caption("Invalid, disabled, icon, no chevron")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                RaftPickerTriggerButton("Due date", {}, invalid = true)
                RaftPickerTriggerButton("Label", {}, enabled = false)
                RaftPickerTriggerButton("Mine", {}, hasValue = true, showIndicator = false, leadingIcon = { RaftGlyphIcon(RaftGlyph.AtSign, size = 14.dp) })
            }
            Caption("Applied, a press removes it (×): a search's fixed scope")
            RaftPickerTriggerButton(
                "In #wg-stage",
                {},
                hasValue = true,
                endMark = RaftPickerTriggerEndMark.Remove,
                leadingIcon = { RaftGlyphIcon(RaftGlyph.Hash, size = 14.dp) },
            )
            Caption("Control height, icon only (web h-control w-control): rest, applied, two marks")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                RaftPickerTriggerButton(onClick = {}) { RaftGlyphIcon(RaftGlyph.ArrowUpDown, size = 18.dp) }
                RaftPickerTriggerButton(onClick = {}, hasValue = true) { RaftGlyphIcon(RaftGlyph.ArrowUpDown, size = 18.dp) }
                RaftPickerTriggerButton(onClick = {}, horizontalPadding = 8.dp) {
                    RaftGlyphIcon(RaftGlyph.Hash, size = 16.dp)
                    RaftGlyphIcon(RaftGlyph.AtSign, size = 16.dp)
                }
            }
            // A scrolling filter row measures its triggers at an unbounded width: each keeps
            // its whole label (a weighted label once measured to nothing, icon-only chips).
            Caption("In a scrolling row; capped at 200dp, the label ellipsizes")
            Row(Modifier.width(360.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                RaftPickerTriggerButton("Scope", {}, leadingIcon = { RaftGlyphIcon(RaftGlyph.AtSign, size = 14.dp) })
                RaftPickerTriggerButton("design", {}, hasValue = true, leadingIcon = { RaftGlyphIcon(RaftGlyph.Hash, size = 14.dp) })
                RaftPickerTriggerButton("Relevant", {}, leadingIcon = { RaftGlyphIcon(RaftGlyph.ArrowUpDown, size = 14.dp) })
                RaftPickerTriggerButton("Clear All", {}, showIndicator = false)
            }
            RaftPickerTriggerButton(
                "proj-mobile-design-system-migration",
                {},
                modifier = Modifier.widthIn(max = 200.dp),
                hasValue = true,
                leadingIcon = { RaftGlyphIcon(RaftGlyph.Hash, size = 14.dp) },
            )
        }
    }
}

/** slock ThreadsInbox: the applied filter beside its Filter trigger, its × back to All. */
@VCase("ds.filter-chip.gallery")
@Composable
fun FilterChipGallery() {
    Column(Modifier.width(320.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Caption("Filter trigger with its applied-filter chip, icon and no icon")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            RaftPickerTriggerButton("Filter", {})
            RaftFilterChip("Mentions", {}, removeLabel = "Clear filter", leadingIcon = { RaftGlyphIcon(RaftGlyph.AtSign, size = 14.dp) })
        }
        RaftFilterChip("Unread", {}, removeLabel = "Clear filter")
        Caption("A long label truncates before the ×")
        RaftFilterChip("Assignee: Wug the extremely long name", {}, removeLabel = "Clear filter", modifier = Modifier.width(200.dp))
    }
}

@VCase("ds.menu.gallery")
@Composable
fun MenuGallery() {
    Row(horizontalArrangement = Arrangement.spacedBy(32.dp), verticalAlignment = Alignment.Top) {
        Column(Modifier.width(260.dp).padding(bottom = 24.dp)) {
            Caption("Menu: highlighted (pressed), focused, disabled, divider", Modifier.padding(bottom = 8.dp))
            RaftMenuSurface(Modifier.fillMaxWidth()) {
                RaftMenuItem("Open Channel", {}, shortcut = "⌘K", leadingIcon = { RaftGlyphIcon(RaftGlyph.ChevronRight) })
                StateCell(pressed = true) { RaftMenuItem("Mark as Read", {}, leadingIcon = { RaftGlyphIcon(RaftGlyph.Check) }) }
                StateCell(focused = true) { RaftMenuItem("Copy Link", {}, leadingIcon = { RaftGlyphIcon(RaftGlyph.Copy) }) }
                RaftMenuItem("Archive Channel", {}, enabled = false)
                RaftMenuItem("Delete Message", {}, divider = true)
                RaftMenuSeparator()
                RaftMenuLabel("Sort by")
                RaftMenuItem("Recent Activity", {}, checked = true)
                RaftMenuItem("Name", {})
            }
        }
        Column(Modifier.width(260.dp).padding(bottom = 24.dp)) {
            Caption("Selection popover: focused search row", Modifier.padding(bottom = 8.dp))
            StateCell(focused = true) {
                RaftMenuSurface(
                    Modifier.fillMaxWidth(),
                    header = { RaftMenuSearchField("des", {}, placeholder = "Search channels") },
                ) {
                    CompositionLocalProvider(LocalRaftFocusedPreview provides false) {
                        RaftMenuItem("design", {}, checked = true)
                        RaftMenuItem("visual-testing", {})
                        RaftMenuItem("archived channel", {}, enabled = false)
                    }
                }
            }
        }
    }
}

@VCase("ds.overlays.gallery")
@Composable
fun OverlaysGallery() {
    Row(horizontalArrangement = Arrangement.spacedBy(32.dp), verticalAlignment = Alignment.Top) {
        Column(Modifier.width(358.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Caption("Dialog sm: a decision")
            RaftDialogSurface(
                title = "Leave #design?",
                size = RaftDialogSize.Sm,
                description = "You can join again any time from Browse Channels.",
                footer = {
                    RaftButton("Stay", {}, variant = RaftButtonVariant.Ghost, size = RaftButtonSize.Lg)
                    RaftButton("Leave Channel", {}, variant = RaftButtonVariant.Warning, size = RaftButtonSize.Lg)
                },
            )
            Caption("Toast: title only, avatar and action, intents", Modifier.padding(top = 20.dp))
            RaftToast("Link copied.")
            RaftToast(
                "Wug finished reviewing #25.",
                icon = { RaftAvatar(RaftAvatarType.Agent, RaftAvatarSize.Xs, initials = "W") },
                actionLabel = "View",
                onAction = {},
            )
            RaftToast(
                "Settings saved.",
                description = "Your teammates see the new name now.",
                intent = RaftToastIntent.Success,
            )
            RaftToast("Copied the link to #25.", intent = RaftToastIntent.Info)
            RaftToast("Wug is offline. Messages wait until it's back.", intent = RaftToastIntent.Warning)
            RaftToast("Couldn't save the settings.", intent = RaftToastIntent.Error, actionLabel = "Retry", onAction = {})
            Caption("Foreground banner (popover surface)", Modifier.padding(top = 8.dp))
            RaftToast(
                "Ada in #design",
                description = "The new tabs are in. Can you review?",
                surface = RaftToastSurface.Popover,
                icon = { RaftAvatar(RaftAvatarType.Human, RaftAvatarSize.Xs, initials = "A") },
                modifier = Modifier.padding(bottom = 24.dp),
            )
        }
        Column(Modifier.width(358.dp)) {
            Caption("Bottom sheet", Modifier.padding(bottom = 12.dp))
            RaftSheetSurface(
                title = "Switch server",
                description = "Pick the server to open.",
                actions = {
                    RaftButton("Got It", {}, variant = RaftButtonVariant.Primary, size = RaftButtonSize.Lg, modifier = Modifier.fillMaxWidth())
                },
            ) {
                RaftRadioGroup {
                    RaftRadioRow("Raft Labs", selected = true, onClick = {})
                    RaftRadioRow("Acme", selected = false, onClick = {})
                }
            }
        }
    }
}

/**
 * [RaftDialogSheetCenteredSurface]: the same dialog on a tablet or a large screen (raft-ui:
 * "On a desktop and a tablet every dialog stays centered"): the title with × at its end,
 * the list, and a footer with a ghost Cancel and the commit button.
 */
@VCase("ds.dialog-sheet-centered.gallery")
@Composable
fun DialogSheetCenteredGallery() {
    Column {
        Caption("Tablet / large screen: centred, Cancel + commit in the footer", Modifier.padding(bottom = 12.dp))
        RaftDialogSheetCenteredSurface(
            title = "Pinned",
            commitLabel = "Save",
            onCommit = {},
            onClose = {},
            modifier = Modifier.width(448.dp),
        ) {
            listOf("proj-uiux", "design", "launch-week", "Mahua").forEach { name ->
                RaftText(name, Modifier.padding(horizontal = 20.dp, vertical = 10.dp), style = RaftTheme.typography.callout)
            }
        }
    }
}

/**
 * [RaftDialogSheetCenteredSurface]'s footer as a question card uses it (web ActionCardFormSheet):
 * no commit button with Cancel still there (a lone single choice), and "Submitted · Undo" at the
 * footer's start with Cancel left out while the answer waits.
 */
@VCase("ds.dialog-sheet-centered.footer")
@Composable
fun DialogSheetCenteredFooter() {
    Column(verticalArrangement = Arrangement.spacedBy(24.dp)) {
        Caption("No commit button: Cancel stays")
        RaftDialogSheetCenteredSurface(
            title = "Which time zone?",
            commitLabel = null,
            onCommit = {},
            onClose = {},
            modifier = Modifier.width(448.dp),
        ) {
            RaftText("UTC", Modifier.padding(horizontal = 20.dp, vertical = 10.dp), style = RaftTheme.typography.callout)
        }
        Caption("footerStart \"Submitted · Undo\", cancelVisible = false, no commit")
        RaftDialogSheetCenteredSurface(
            title = "Which time zone?",
            commitLabel = null,
            onCommit = {},
            onClose = {},
            modifier = Modifier.width(448.dp),
            cancelVisible = false,
            footerStart = {
                RaftText("Submitted · ", style = RaftTheme.typography.callout, color = RaftTheme.colors.foregroundMuted)
                RaftButton(text = "Undo", onClick = {}, variant = RaftButtonVariant.Ghost, size = RaftButtonSize.Md)
            },
        ) {
            RaftText("UTC", Modifier.padding(horizontal = 20.dp, vertical = 10.dp), style = RaftTheme.typography.callout)
        }
        Caption("footerStart beside Back and Next")
        RaftDialogSheetCenteredSurface(
            title = "Question 2 of 3",
            commitLabel = "Next",
            onCommit = {},
            onClose = {},
            modifier = Modifier.width(448.dp),
            onBack = {},
            backLabel = "Back",
            footerStart = { RaftText("Draft saved", style = RaftTheme.typography.footnote, color = RaftTheme.colors.foregroundMuted) },
        ) {
            RaftText("UTC", Modifier.padding(horizontal = 20.dp, vertical = 10.dp), style = RaftTheme.typography.callout)
        }
    }
}

/**
 * [RaftDialogSheetSurface]: a dialog with a long list on a phone (raft-ui Dialog "On a
 * phone", 2026-10-21): × at the start, the title, the pink commit button (or `headerEnd`
 * when `commitLabel == null`, e.g. Undo) at the end of a 56dp head with a seam, no footer;
 * the list fills the rest. The window gives it 90% of its height; the fixture gives it a height.
 */
@VCase("ds.dialog-sheet.gallery")
@Composable
fun DialogSheetGallery() {
    Column(verticalArrangement = Arrangement.spacedBy(32.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(32.dp), verticalAlignment = Alignment.Top) {
            Column(Modifier.width(358.dp)) {
                Caption("Sheet: commit enabled", Modifier.padding(bottom = 12.dp))
                RaftDialogSheetSurface(
                    title = "Pinned",
                    commitLabel = "Save",
                    onCommit = {},
                    onClose = {},
                    modifier = Modifier.height(320.dp),
                ) {
                    listOf("proj-uiux", "design", "launch-week", "Mahua").forEach { name ->
                        RaftText(name, Modifier.padding(horizontal = 16.dp, vertical = 10.dp), style = RaftTheme.typography.callout)
                    }
                }
            }
            Column(Modifier.width(358.dp)) {
                Caption("Commit disabled (while a row is held), long title", Modifier.padding(bottom = 12.dp))
                RaftDialogSheetSurface(
                    title = "A long section title that does not fit the head",
                    commitLabel = "Save",
                    onCommit = {},
                    onClose = {},
                    commitEnabled = false,
                    modifier = Modifier.height(320.dp),
                ) {}
            }
            Column(Modifier.width(358.dp)) {
                Caption("Committing: × and commit disabled (web closeDisabled)", Modifier.padding(bottom = 12.dp))
                RaftDialogSheetSurface(
                    title = "Install App",
                    commitLabel = "Install",
                    onCommit = {},
                    onClose = {},
                    commitEnabled = false,
                    closeEnabled = false,
                    modifier = Modifier.height(320.dp),
                ) {}
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(32.dp), verticalAlignment = Alignment.Top) {
            Column(Modifier.width(358.dp)) {
                Caption("Commit running (loading), × disabled", Modifier.padding(bottom = 12.dp))
                // The spinner holds its first step, as every captured spinner does.
                CompositionLocalProvider(LocalRaftSpinnerStillStep provides 0) {
                    RaftDialogSheetSurface(
                        title = "Change avatar",
                        commitLabel = "Save",
                        onCommit = {},
                        onClose = {},
                        commitLoading = true,
                        closeEnabled = false,
                        modifier = Modifier.height(320.dp),
                    ) {}
                }
            }
            Column(Modifier.width(358.dp)) {
                Caption("Header end (commitLabel = null, e.g. Undo)", Modifier.padding(bottom = 12.dp))
                RaftDialogSheetSurface(
                    title = "Choose a deployment window",
                    commitLabel = null,
                    onCommit = {},
                    onClose = {},
                    headerEnd = {
                        RaftButton(
                            text = "Undo",
                            onClick = {},
                            size = RaftButtonSize.Compact,
                            widenTouchTarget = true,
                        )
                    },
                    modifier = Modifier.height(320.dp),
                ) {
                    listOf("Tuesday 10:00", "Wednesday 15:00", "Thursday 10:00").forEach { name ->
                        RaftText(name, Modifier.padding(horizontal = 16.dp, vertical = 10.dp), style = RaftTheme.typography.callout)
                    }
                }
            }
        }
    }
}

/**
 * [RaftDialogSheetSurface] as tall as its content (Kirby, 2026-11-27 in #proj-mobile:c2a6f94a):
 * each frame is a 600dp phone window's bottom, the sheet capped at 540dp (its 90%). One field
 * leaves a short sheet; [RaftDialogSheetLink] ends the body with a labeled "or" separator above
 * a full-width `Default` `Lg` navigation row (icon, regular-weight label, trailing chevron); a
 * long list stops at the cap and scrolls inside. Last, the same link at the centred dialog's
 * footer start, as the web's `DialogSheetFooterLink`.
 */
@VCase("ds.dialog-sheet.fit")
@Composable
fun DialogSheetFit() {
    @Composable
    fun PhoneFrame(caption: String, sheet: @Composable (Modifier) -> Unit) {
        Column(Modifier.width(358.dp)) {
            Caption(caption, Modifier.padding(bottom = 12.dp))
            Box(Modifier.width(358.dp).height(600.dp).background(RaftTheme.scrim), contentAlignment = Alignment.BottomCenter) {
                sheet(Modifier.heightIn(max = 540.dp))
            }
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(32.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(32.dp), verticalAlignment = Alignment.Top) {
            PhoneFrame("One field: as tall as its content") { modifier ->
                RaftDialogSheetSurface(title = "Invite people", commitLabel = "Next", onCommit = {}, onClose = {}, modifier = modifier) {
                    RaftTextField("", {}, Modifier.fillMaxWidth().padding(16.dp), placeholder = "name@example.com")
                }
            }
            PhoneFrame("footerLink: or + navigation row") { modifier ->
                RaftDialogSheetSurface(
                    title = "Invite people",
                    commitLabel = "Next",
                    onCommit = {},
                    onClose = {},
                    modifier = modifier,
                    footerLink =
                        RaftDialogSheetLink(
                            label = "Connect your other servers",
                            onClick = {},
                            icon = { RaftGlyphIcon(RaftGlyph.Cpu, size = 16.dp) },
                        ),
                ) {
                    RaftTextField("", {}, Modifier.fillMaxWidth().padding(16.dp), placeholder = "name@example.com")
                }
            }
            PhoneFrame("A long list stops at 90% and scrolls") { modifier ->
                RaftDialogSheetSurface(title = "Review", commitLabel = "Send", onCommit = {}, onClose = {}, modifier = modifier) {
                    LazyColumn {
                        items(40) { index ->
                            RaftText("person-${index + 1}@example.com", Modifier.padding(horizontal = 16.dp, vertical = 10.dp), style = RaftTheme.typography.callout)
                        }
                    }
                }
            }
        }
        Column {
            Caption("Centred: footerLink at the footer's start", Modifier.padding(bottom = 12.dp))
            RaftDialogSheetCenteredSurface(
                title = "Invite people",
                commitLabel = "Next",
                onCommit = {},
                onClose = {},
                modifier = Modifier.width(448.dp),
                footerLink = RaftDialogSheetLink(label = "Connect your other servers", onClick = {}),
            ) {
                RaftTextField("", {}, Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), placeholder = "name@example.com")
            }
        }
    }
}

/**
 * [RaftSheetSurface] with the header × (raft-ui DrawerClose) and two actions side by side
 * (`rowActions`), as the web Select Text sheet: Copy and Quote, outline, `Lg`, each with its
 * icon. Next to it the × with a long title that wraps.
 */
@VCase("ds.sheet-close-row-actions.gallery")
@Composable
fun SheetCloseRowActionsGallery() {
    Row(horizontalArrangement = Arrangement.spacedBy(32.dp), verticalAlignment = Alignment.Top) {
        Column(Modifier.width(358.dp)) {
            Caption("× and row actions", Modifier.padding(bottom = 12.dp))
            RaftSheetSurface(
                title = "Select Text",
                // The window caps a sheet at 82% of its height; a fixture bounds it here.
                modifier = Modifier.heightIn(max = 360.dp),
                description = "Long-press to select text",
                onClose = {},
                rowActions = {
                    RaftButton(
                        "Copy",
                        {},
                        Modifier.weight(1f),
                        size = RaftButtonSize.Lg,
                        leadingIcon = { RaftGlyphIcon(RaftGlyph.Copy, size = 16.dp) },
                    )
                    RaftButton("Quote", {}, Modifier.weight(1f), size = RaftButtonSize.Lg)
                },
            ) {
                RaftText("Ada · 10:42", style = RaftTheme.typography.footnote, color = RaftTheme.colors.foregroundMuted)
                RaftText("Ship the **sheet** today.\n\n- Copy\n- Quote", style = RaftTheme.typography.body)
            }
        }
        Column(Modifier.width(358.dp)) {
            Caption("× with a long title", Modifier.padding(bottom = 12.dp))
            RaftSheetSurface(
                title = "A long sheet title that wraps onto a second line",
                modifier = Modifier.heightIn(max = 360.dp),
                onClose = {},
                rowActions = {
                    RaftButton("Copy", {}, Modifier.weight(1f), size = RaftButtonSize.Lg)
                    RaftButton("Quote", {}, Modifier.weight(1f), size = RaftButtonSize.Lg)
                },
            )
        }
    }
}

/**
 * [RaftDrawerSurface]: the Drawer holding a panel of its own (the assistant's panel on a
 * phone): top radius 16, the seam ring, and the caller's head and body filling it. The window
 * gives it 82% of its height; the fixture gives it a height.
 */
@VCase("ds.drawer.gallery")
@Composable
fun DrawerGallery() {
    Column(Modifier.width(358.dp)) {
        Caption("Drawer: the caller's head and body", Modifier.padding(bottom = 12.dp))
        RaftDrawerSurface(Modifier.height(320.dp)) {
            Row(
                Modifier.fillMaxWidth().height(56.dp).padding(start = 16.dp, end = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RaftText("Otto", Modifier.weight(1f), style = RaftTheme.typography.headline)
                RaftIconButton(onClick = {}, tooltip = "Collapse", variant = RaftButtonVariant.Ghost) {
                    RaftGlyphIcon(RaftGlyph.ChevronDown, size = 18.dp)
                }
            }
            Box(Modifier.fillMaxWidth().height(RaftStroke.Hairline).background(RaftTheme.colors.lineSeam))
            Column(Modifier.weight(1f).fillMaxWidth().background(RaftTheme.colors.layerCanvas).padding(16.dp)) {
                RaftText("The body fills the rest of the drawer.", style = RaftTheme.typography.body)
            }
        }
    }
}

/**
 * [RaftDrawerSurface] with [RaftDrawerFill.Canvas]: a panel on the canvas fills the whole
 * sheet with it, the grab handle's strip included, so in dark mode the strip is not a lighter
 * band over the head (the assistant's panel, #proj-mobile:#134).
 */
@VCase("ds.drawer-canvas.gallery")
@Composable
fun DrawerCanvasGallery() {
    Column(Modifier.width(358.dp)) {
        Caption("Drawer, canvas fill: one layer from the handle down", Modifier.padding(bottom = 12.dp))
        RaftDrawerSurface(Modifier.height(320.dp), fill = RaftDrawerFill.Canvas) {
            Row(
                Modifier.fillMaxWidth().height(56.dp).padding(start = 16.dp, end = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RaftText("Otto", Modifier.weight(1f), style = RaftTheme.typography.headline)
                RaftIconButton(onClick = {}, tooltip = "Collapse", variant = RaftButtonVariant.Ghost) {
                    RaftGlyphIcon(RaftGlyph.ChevronDown, size = 18.dp)
                }
            }
            Box(Modifier.fillMaxWidth().height(RaftStroke.Hairline).background(RaftTheme.colors.lineSeam))
            Column(Modifier.weight(1f).fillMaxWidth().padding(16.dp)) {
                RaftText("The body fills the rest of the drawer.", style = RaftTheme.typography.body)
            }
        }
    }
}

/**
 * A [build.raft.designsystem.components.RaftDrawer] with detents (raft-ui Drawer `snapPoints`): the
 * web message sheet's three heights, 48%, 72% and 82% ([RaftDrawerDetent.Default]) of a window, each drawn as
 * [RaftDrawerSurface] at the bottom of a 300dp window over the canvas. A drag moves it between
 * them and it settles at the nearest, or the next one in a fling's direction.
 */
@VCase("ds.drawer-detents.gallery")
@Composable
fun DrawerDetentsGallery() {
    val windowHeight = 300.dp
    Column(Modifier.width(358.dp)) {
        Caption("Drawer detents: 48%, 72%, 82% of the window", Modifier.padding(bottom = 12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(RaftDrawerDetent.Fraction(0.48f), RaftDrawerDetent.Fraction(0.72f), RaftDrawerDetent.Fraction(0.82f)).forEach { detent ->
                Column(Modifier.weight(1f)) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(windowHeight)
                            .background(RaftTheme.colors.layerCanvas)
                            .border(RaftStroke.Hairline, RaftTheme.colors.lineSeam),
                        contentAlignment = Alignment.BottomCenter,
                    ) {
                        RaftDrawerSurface(Modifier.height(windowHeight * detent.fraction)) {
                            Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
                                RaftText("Reply in thread", style = RaftTheme.typography.callout)
                                RaftText("Copy text", style = RaftTheme.typography.callout)
                                RaftText("Select text", style = RaftTheme.typography.callout)
                            }
                        }
                    }
                    Caption("${(detent.fraction * 100).toInt()}%", Modifier.padding(top = 6.dp))
                }
            }
        }
    }
}

/**
 * [RaftPopoverSurface]: the 300dp rename popover (field, ghost Cancel, Default confirm),
 * and a hugging list panel with edge-to-edge rows (no padding) under a search header.
 */
@VCase("ds.popover-surface.gallery")
@Composable
fun PopoverSurfaceGallery() {
    Row(horizontalArrangement = Arrangement.spacedBy(32.dp), verticalAlignment = Alignment.Top) {
        Column(Modifier.padding(bottom = 24.dp)) {
            Caption("Popover: 300dp, 16dp padding", Modifier.padding(bottom = 8.dp))
            RaftPopoverSurface {
                RaftField(label = "Channel name") { RaftTextField("design-lab", {}, prefix = "/") }
                Row(
                    Modifier.fillMaxWidth().padding(top = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                ) {
                    RaftButton("Cancel", {}, variant = RaftButtonVariant.Ghost)
                    RaftButton("Rename", {})
                }
            }
        }
        Column(Modifier.width(280.dp).padding(bottom = 24.dp)) {
            Caption("Panel: no width, no padding, header", Modifier.padding(bottom = 8.dp))
            RaftPopoverSurface(
                width = null,
                contentPadding = PaddingValues(0.dp),
                header = { RaftMenuSearchField("", {}, placeholder = "Search servers") },
            ) {
                RaftListRow("Raft Labs", variant = RaftListRowVariant.Plain, onClick = {}, selected = true)
                RaftListRow("Acme", variant = RaftListRowVariant.Plain, onClick = {}, divider = true)
            }
        }
    }
}

/**
 * [RaftDialogHeader] on its own over a caller's body (a modal over a list): title only,
 * with ×, with a description, and a title that wraps beside the ×.
 */
@VCase("ds.dialog-header.gallery")
@Composable
fun DialogHeaderGallery() {
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        DialogHeaderCell { RaftDialogHeader("Members") }
        DialogHeaderCell { RaftDialogHeader("Members", onClose = {}) }
        DialogHeaderCell { RaftDialogHeader("Forward Message", description = "Pick where to send it.", onClose = {}) }
        DialogHeaderCell { RaftDialogHeader("Connect a computer to run agents on your own machine", onClose = {}) }
    }
}

@Composable
private fun DialogHeaderCell(header: @Composable () -> Unit) {
    Column(Modifier.width(358.dp).background(RaftTheme.colors.layerPopover)) {
        header()
        RaftText(
            "Body starts 6dp under the header.",
            Modifier.padding(start = 20.dp, end = 20.dp, top = 6.dp, bottom = 20.dp),
            style = RaftTheme.typography.subhead,
            color = RaftTheme.colors.foregroundMuted,
        )
    }
}

/**
 * A real [RaftDropdownMenu] and an open [RaftSelect] in their popups, in a window much
 * wider than the menu: the popup hugs its rows (and the select's list its trigger)
 * instead of taking the window's width.
 */
@VCase("ds.menu-popup.gallery", settleFrames = 2, frameIntervalMs = 0)
@Composable
fun MenuPopupGallery() {
    // Opened by touch: no row focused, so the frame doesn't depend on the input mode.
    CompositionLocalProvider(LocalInputModeManager provides TouchMode) {
    Box(Modifier.size(720.dp, 330.dp)) {
        Box {
            RaftPickerTriggerButton("Sort", {})
            RaftDropdownMenu(expanded = true, onDismissRequest = {}) {
                RaftMenuItem("Recent Activity", {}, checked = true)
                RaftMenuItem("Name", {})
                RaftMenuSeparator()
                RaftMenuItem("Mark All as Read", {}, shortcut = "⇧⌘A")
            }
        }
        Box(Modifier.align(Alignment.TopEnd).width(300.dp)) {
            RaftSelectOpen()
        }
    }
    }
}

/**
 * An open [RaftSelect] whose options carry leading icons and whose list ends with an action
 * row after a separator (raft-ui `SelectItemLeading` / `SelectActionItem`; slock #15500, the
 * channel settings "Sidebar section" select with its "New section" row).
 */
@VCase("ds.select-popup-actions.gallery", settleFrames = 2, frameIntervalMs = 0)
@Composable
fun SelectPopupActionsGallery() {
    CompositionLocalProvider(LocalInputModeManager provides TouchMode) {
        Box(Modifier.size(340.dp, 260.dp)) {
            Box(Modifier.width(300.dp)) {
                RaftSelectTrigger("Launch", {}, expanded = true)
                RaftDropdownMenu(expanded = true, onDismissRequest = {}, width = 300.dp, offset = 4.dp) {
                    RaftSelectOptions(
                        value = "Launch",
                        options = listOf("Channels", "Pinned", "Launch"),
                        optionLabel = { it },
                        onPick = {},
                        optionLeadingIcon = { option ->
                            { RaftGlyphIcon(if (option == "Pinned") RaftGlyph.Bookmark else RaftGlyph.Hash) }
                        },
                        action = RaftSelectAction("New section", onAction = {}, leadingIcon = { RaftGlyphIcon(RaftGlyph.Plus) }),
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
private object TouchMode : InputModeManager {
    override val inputMode: InputMode = InputMode.Touch

    override fun requestInputMode(inputMode: InputMode): Boolean = false
}

@Composable
private fun RaftSelectOpen() {
    // RaftSelect opens on a tap; the fixture opens it straight away.
    var value by remember { mutableStateOf<String?>("Codex") }
    Box {
        RaftSelectTrigger(value, {}, expanded = true)
        RaftDropdownMenu(expanded = true, onDismissRequest = {}, width = 300.dp, offset = 4.dp) {
            listOf("Claude Code", "Codex", "Gemini CLI").forEach { option ->
                RaftMenuItem(option, { value = option }, checked = option == value)
            }
        }
    }
}

/** 200% font scale: fields, triggers, tabs and choice rows grow instead of clipping. */
@VCase("ds.large-font.gallery")
@Composable
fun LargeFontGallery() {
    val density = LocalDensity.current
    CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
        Column(Modifier.width(420.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            RaftField(label = "Name") { RaftTextField("Wug", {}) }
            RaftField(label = "Runtime") { RaftSelectTrigger("Codex", {}) }
            RaftTabs {
                RaftTab("Profile", selected = true, onClick = {})
                RaftTab("Tasks", selected = false, onClick = {})
            }
            RaftTabs(variant = RaftTabsVariant.Underline) {
                RaftTab("Messages", selected = true, onClick = {})
                RaftTab("Files", selected = false, onClick = {})
            }
            RaftPickerTriggerButton("Status", {})
            RaftCheckboxRow("Make private", checked = true, onCheckedChange = {})
        }
    }
}

// Fixture parts ------------------------------------------------------------------

@Composable
private fun StateCell(pressed: Boolean = false, focused: Boolean = false, content: @Composable () -> Unit) {
    CompositionLocalProvider(
        LocalRaftPressedPreview provides pressed,
        LocalRaftFocusedPreview provides focused,
        content = content,
    )
}
