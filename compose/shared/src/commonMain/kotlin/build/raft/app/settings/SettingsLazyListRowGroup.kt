package build.raft.app.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable

internal const val SettingsLazySectionHeaderContentType = "settings-collapsible-section-header"
internal const val SettingsLazySectionPreambleContentType = "settings-collapsible-section-preamble"
internal const val SettingsLazySectionSpacerContentType = "settings-section-spacer"

/**
 * Preserves expanded/collapsed state for a virtualized collapsible Settings section outside the
 * `LazyColumn` items so scrolling the header off-screen never resets the toggle, while waiting to
 * evaluate the default threshold until the section actually becomes [visible] (so async lists with
 * more than [SettingsArchiveDefaultCollapsedThreshold] rows still start collapsed once loaded).
 */
@Composable
internal fun rememberSettingsCollapsibleSectionExpanded(
    visible: Boolean,
    sectionKey: String,
    scopeKey: String?,
    itemCount: Int,
    forceExpanded: Boolean,
): MutableState<Boolean>? =
    if (visible) {
        rememberSaveable(sectionKey, scopeKey.orEmpty(), forceExpanded) {
            mutableStateOf(forceExpanded || itemCount <= SettingsArchiveDefaultCollapsedThreshold)
        }
    } else {
        null
    }
