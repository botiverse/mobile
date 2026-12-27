package build.raft.app.nav

import androidx.navigation3.runtime.NavEntry
import build.raft.app.AGENT_MIGRATION_LOG_PAGE
import build.raft.app.ARTIFACTS_HOME_PAGE
import build.raft.app.ASSISTANT_PAGE
import build.raft.app.AUTH_ABOUT_PAGE
import build.raft.app.AUTH_PROFILE_SETUP_PAGE
import build.raft.app.CHANNEL_SETTINGS_PAGE
import build.raft.app.EXTERNAL_INVITE_PAGE
import build.raft.app.LOGIN_PAGE
import build.raft.app.RAFT_ARTIFACT_VIEWER_PAGE
import build.raft.app.RAFT_FILE_PREVIEW_PAGE
import build.raft.app.RAFT_IN_APP_BROWSER_OUTBOUND_KEY
import build.raft.app.RAFT_IN_APP_BROWSER_PAGE
import build.raft.app.SERVER_JOIN_PAGE
import build.raft.app.SETTINGS_COMPUTERS_PAGE
import build.raft.app.TASK_PENDING_CONVERSATION_PAGE
import build.raft.app.authenticatedProductRoutePageNames
import build.raft.app.compat.pager.RaftPageRegistry
import build.raft.app.compat.pager.RaftPaneRole
import build.raft.app.compat.pager.raftPagePaneRoles
import build.raft.app.compat.pager.raftProductPageFactories
import build.raft.app.members.MEMBER_DETAIL_PAGE
import build.raft.app.settings.APP_UPDATE_PAGE
import build.raft.app.settings.AUTH_CHOOSE_SERVER_PAGE
import build.raft.app.settings.HOME_DRAFTS_PAGE
import build.raft.app.settings.HOME_SAVED_PAGE
import build.raft.app.settings.HOME_SEARCH_PAGE
import build.raft.app.settings.RAFT_APP_SHELL_PAGE
import build.raft.app.settings.RELEASE_NOTES_PAGE
import build.raft.app.settings.SETTINGS_ACCOUNT_PAGE
import build.raft.app.settings.SETTINGS_FEEDBACK_TICKETS_PAGE
import build.raft.app.settings.SETTINGS_HANDS_FEEDBACK_PAGE
import build.raft.app.settings.SETTINGS_LABS_PAGE
import build.raft.app.settings.SETTINGS_NATIVE_DETAIL_PAGE
import build.raft.app.settings.SETTINGS_STORAGE_PAGE
import build.raft.app.settings.SETTINGS_WEB_VIEW_PAGE
import build.raft.app.settings.SETTINGS_WEB_VIEW_SURFACE
import build.raft.app.settings.SettingsWebViewSurface
import build.raft.app.thread.RAFT_MESSAGE_LINK_NOT_FOUND_PAGE
import build.raft.app.thread.RAFT_MESSAGE_LINK_PUBLIC_PREVIEW_PAGE
import build.raft.app.thread.THREAD_FORWARD_BUNDLE_PAGE
import build.raft.app.thread.THREAD_MEMBERS_PAGE
import build.raft.app.thread.THREAD_PAGE
import build.raft.app.thread.THREAD_SETTINGS_PAGE
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Exhaustiveness and contract tests for [RaftPagePresentation] (#proj-mobile:#774 PR 2):
 * every registered `@Page` in `compose/shared/src/commonMain` must have an explicit presentation
 * (or be explicitly listed as a smoke/probe fixture), every authenticated production route must be
 * mapped, and legacy [RaftPaneRole] compatibility must remain intact.
 */
class RaftPagePresentationTest {
    @Test
    fun everyRegisteredPageIsExplicitlyAccountedFor() {
        val registered = raftProductPageFactories.keys
        val mapped = raftPagePresentations.keys
        val smokeAndProbe = raftSmokeAndProbePageNames

        val overlap = mapped intersect smokeAndProbe
        assertTrue(
            overlap.isEmpty(),
            "Pages must not appear in both raftPagePresentations and raftSmokeAndProbePageNames: $overlap",
        )

        val unmapped = registered - mapped - smokeAndProbe
        assertTrue(
            unmapped.isEmpty(),
            "Newly registered @Page entries must declare an explicit RaftPagePresentation: $unmapped",
        )

        val staleMapped = mapped - registered
        assertTrue(
            staleMapped.isEmpty(),
            "Stale entries in raftPagePresentations not present in raftProductPageFactories: $staleMapped",
        )

        val staleSmoke = smokeAndProbe - registered
        assertTrue(
            staleSmoke.isEmpty(),
            "Stale entries in raftSmokeAndProbePageNames not present in raftProductPageFactories: $staleSmoke",
        )
    }

    @Test
    fun everyAuthenticatedProductRouteHasAnExplicitPresentation() {
        val missing = authenticatedProductRoutePageNames - raftPagePresentations.keys
        assertTrue(
            missing.isEmpty(),
            "AuthenticatedProductRoute pages missing from raftPagePresentations: $missing",
        )
    }

    @Test
    fun supportingPagesDeclareExpectedSupportingSlots() {
        assertEquals(
            RaftPagePresentation.Supporting(RaftSupportingPaneSlot.Profile),
            RaftPageRegistry.presentation(MEMBER_DETAIL_PAGE),
        )
        assertEquals(
            RaftPagePresentation.Supporting(RaftSupportingPaneSlot.Details),
            RaftPageRegistry.presentation(CHANNEL_SETTINGS_PAGE),
        )
        assertEquals(
            RaftPagePresentation.Supporting(RaftSupportingPaneSlot.Details),
            RaftPageRegistry.presentation(THREAD_MEMBERS_PAGE),
        )
        assertEquals(
            RaftPagePresentation.Supporting(RaftSupportingPaneSlot.Details),
            RaftPageRegistry.presentation(THREAD_FORWARD_BUNDLE_PAGE),
        )
        assertEquals(
            RaftPagePresentation.Supporting(RaftSupportingPaneSlot.Artifact),
            RaftPageRegistry.presentation(RAFT_ARTIFACT_VIEWER_PAGE),
        )
        assertEquals(
            RaftPagePresentation.Supporting(RaftSupportingPaneSlot.Artifact),
            RaftPageRegistry.presentation(RAFT_IN_APP_BROWSER_PAGE),
        )
    }

    @Test
    fun detailSubStackAndLightboxAndFullWindowPagesMatchRfcContract() {
        val expectedDetailSubStack =
            listOf(
                THREAD_PAGE,
                TASK_PENDING_CONVERSATION_PAGE,
                THREAD_SETTINGS_PAGE,
                HOME_SEARCH_PAGE,
                HOME_SAVED_PAGE,
                HOME_DRAFTS_PAGE,
                ARTIFACTS_HOME_PAGE,
                ASSISTANT_PAGE,
                AGENT_MIGRATION_LOG_PAGE,
                SETTINGS_ACCOUNT_PAGE,
                SETTINGS_COMPUTERS_PAGE,
                SETTINGS_STORAGE_PAGE,
                SETTINGS_LABS_PAGE,
                SETTINGS_NATIVE_DETAIL_PAGE,
                SETTINGS_WEB_VIEW_PAGE,
                SETTINGS_FEEDBACK_TICKETS_PAGE,
                SETTINGS_HANDS_FEEDBACK_PAGE,
                RELEASE_NOTES_PAGE,
                APP_UPDATE_PAGE,
            )
        expectedDetailSubStack.forEach { pageName ->
            assertEquals(
                RaftPagePresentation.DetailSubStack,
                RaftPageRegistry.presentation(pageName),
                "expected DetailSubStack for $pageName",
            )
        }

        assertEquals(
            RaftPagePresentation.DialogLightbox,
            RaftPageRegistry.presentation(RAFT_FILE_PREVIEW_PAGE),
        )

        val expectedFullWindow =
            listOf(
                RAFT_APP_SHELL_PAGE,
                LOGIN_PAGE,
                AUTH_PROFILE_SETUP_PAGE,
                AUTH_CHOOSE_SERVER_PAGE,
                AUTH_ABOUT_PAGE,
                EXTERNAL_INVITE_PAGE,
                SERVER_JOIN_PAGE,
                RAFT_MESSAGE_LINK_NOT_FOUND_PAGE,
                RAFT_MESSAGE_LINK_PUBLIC_PREVIEW_PAGE,
            )
        expectedFullWindow.forEach { pageName ->
            assertEquals(
                RaftPagePresentation.FullWindow,
                RaftPageRegistry.presentation(pageName),
                "expected FullWindow for $pageName",
            )
        }
    }

    @Test
    fun routeParameterDependentPresentationsResolveContextCorrectly() {
        val onboardingData =
            JsonObject(
                mapOf(SETTINGS_WEB_VIEW_SURFACE to JsonPrimitive(SettingsWebViewSurface.Onboarding.diagnosticsName)),
            )
        assertEquals(
            RaftPagePresentation.FullWindow,
            RaftPageRegistry.presentation(SETTINGS_WEB_VIEW_PAGE, onboardingData),
        )
        for (surface in SettingsWebViewSurface.entries.filter { it != SettingsWebViewSurface.Onboarding }) {
            val surfaceData = JsonObject(mapOf(SETTINGS_WEB_VIEW_SURFACE to JsonPrimitive(surface.diagnosticsName)))
            assertEquals(
                RaftPagePresentation.DetailSubStack,
                RaftPageRegistry.presentation(SETTINGS_WEB_VIEW_PAGE, surfaceData),
                "expected DetailSubStack for settings WebView surface ${surface.diagnosticsName}",
            )
        }

        val outboundBrowserData = JsonObject(mapOf(RAFT_IN_APP_BROWSER_OUTBOUND_KEY to JsonPrimitive(true)))
        assertEquals(
            RaftPagePresentation.FullWindow,
            RaftPageRegistry.presentation(RAFT_IN_APP_BROWSER_PAGE, outboundBrowserData),
        )
        val inAppBrowserData = JsonObject(mapOf(RAFT_IN_APP_BROWSER_OUTBOUND_KEY to JsonPrimitive(false)))
        assertEquals(
            RaftPagePresentation.Supporting(RaftSupportingPaneSlot.Artifact),
            RaftPageRegistry.presentation(RAFT_IN_APP_BROWSER_PAGE, inAppBrowserData),
        )
    }

    @Test
    fun legacyPaneRolesStayConsistentAndBackwardsCompatible() {
        assertEquals(
            mapOf(
                CHANNEL_SETTINGS_PAGE to RaftPaneRole.Supporting,
                THREAD_MEMBERS_PAGE to RaftPaneRole.Supporting,
                MEMBER_DETAIL_PAGE to RaftPaneRole.Supporting,
                RAFT_ARTIFACT_VIEWER_PAGE to RaftPaneRole.Artifact,
                RAFT_IN_APP_BROWSER_PAGE to RaftPaneRole.Artifact,
            ),
            raftPagePaneRoles,
        )
        raftPagePaneRoles.forEach { (pageName, legacyRole) ->
            val presentation = RaftPageRegistry.presentation(pageName)
            assertTrue(
                presentation is RaftPagePresentation.Supporting,
                "legacy pane-roled page $pageName must have Supporting presentation",
            )
            when (legacyRole) {
                RaftPaneRole.Artifact ->
                    assertEquals(RaftSupportingPaneSlot.Artifact, presentation.slot)
                RaftPaneRole.Supporting ->
                    assertTrue(
                        presentation.slot == RaftSupportingPaneSlot.Profile ||
                            presentation.slot == RaftSupportingPaneSlot.Details,
                    )
                else -> Unit
            }
        }
        // Unmapped pages in legacy paneRole continue returning Window until PR 4-5 adopt RaftPaneNavDisplay.
        assertEquals(RaftPaneRole.Window, RaftPageRegistry.paneRole(SETTINGS_FEEDBACK_TICKETS_PAGE))
        assertEquals(RaftPaneRole.Window, RaftPageRegistry.paneRole(RAFT_FILE_PREVIEW_PAGE))
    }

    @Test
    fun navEntryMetadataCarriesBothLegacyPaneRoleAndTypedPresentation() {
        val feedbackEntry =
            NavEntry(
                key = SETTINGS_FEEDBACK_TICKETS_PAGE,
                metadata = raftPaneRoleMetadata(SETTINGS_FEEDBACK_TICKETS_PAGE),
            ) {}
        assertEquals(RaftPaneRole.Window, feedbackEntry.raftPaneRole())
        assertEquals(RaftPagePresentation.DetailSubStack, feedbackEntry.raftPagePresentation())

        val detailsEntry =
            NavEntry(
                key = CHANNEL_SETTINGS_PAGE,
                metadata = raftPaneRoleMetadata(CHANNEL_SETTINGS_PAGE),
            ) {}
        assertEquals(RaftPaneRole.Supporting, detailsEntry.raftPaneRole())
        assertEquals(
            RaftPagePresentation.Supporting(RaftSupportingPaneSlot.Details),
            detailsEntry.raftPagePresentation(),
        )

        val outboundBrowserEntry =
            NavEntry(
                key = RAFT_IN_APP_BROWSER_PAGE,
                metadata =
                    raftPaneRoleMetadata(
                        RAFT_IN_APP_BROWSER_PAGE,
                        JsonObject(mapOf(RAFT_IN_APP_BROWSER_OUTBOUND_KEY to JsonPrimitive(true))),
                    ),
            ) {}
        assertEquals(RaftPaneRole.Artifact, outboundBrowserEntry.raftPaneRole())
        assertEquals(RaftPagePresentation.FullWindow, outboundBrowserEntry.raftPagePresentation())

        val presentationOnlyEntry =
            NavEntry(
                key = RAFT_FILE_PREVIEW_PAGE,
                metadata = raftPagePresentationMetadata(RAFT_FILE_PREVIEW_PAGE),
            ) {}
        assertEquals(RaftPagePresentation.DialogLightbox, presentationOnlyEntry.raftPagePresentation())
        assertEquals(RaftPaneRole.Window, presentationOnlyEntry.raftPaneRole())
    }
}
