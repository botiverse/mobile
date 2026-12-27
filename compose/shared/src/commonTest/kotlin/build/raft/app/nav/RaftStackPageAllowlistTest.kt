package build.raft.app.nav

import build.raft.app.AUTH_ABOUT_PAGE
import build.raft.app.AUTH_PROFILE_SETUP_PAGE
import build.raft.app.EXTERNAL_INVITE_PAGE
import build.raft.app.LOGIN_PAGE
import build.raft.app.RAFT_IN_APP_BROWSER_OUTBOUND_KEY
import build.raft.app.RAFT_IN_APP_BROWSER_PAGE
import build.raft.app.RAFT_IN_APP_BROWSER_TAB_ID_KEY
import build.raft.app.RAFT_IN_APP_BROWSER_URL_KEY
import build.raft.app.SERVER_JOIN_PAGE
import build.raft.app.settings.APP_UPDATE_PAGE
import build.raft.app.settings.AUTH_CHOOSE_SERVER_FROM_SHELL
import build.raft.app.settings.AUTH_CHOOSE_SERVER_PAGE
import build.raft.app.settings.HOME_ACTIVITY_PAGE
import build.raft.app.settings.RAFT_APP_SHELL_PAGE
import build.raft.app.settings.SETTINGS_NATIVE_DETAIL_PAGE
import build.raft.app.settings.SETTINGS_WEB_VIEW_PAGE
import build.raft.app.settings.SETTINGS_WEB_VIEW_SURFACE
import build.raft.app.settings.SettingsWebViewSurface
import build.raft.app.shell.RAFT_CLEAR_TO_SHELL_ROOT
import build.raft.app.thread.RAFT_MESSAGE_LINK_NOT_FOUND_PAGE
import build.raft.app.thread.RAFT_MESSAGE_LINK_PUBLIC_PREVIEW_PAGE
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Navigation 3 open routing: with the stack off every page keeps the host's way (an Android
 * Activity); with it on, every authenticated in-app page goes onto the stack by default except the
 * minimal explicit host-Activity-only exclusions ([RaftHostActivityOnlyPages]), non-clear-to-root
 * app shell launches, and replace-from-root window replacements.
 */
class RaftStackPageAllowlistTest {
    private fun data(vararg pairs: Pair<String, Any>) =
        JsonObject(pairs.associate { (k, v) -> k to if (v is Boolean) JsonPrimitive(v) else JsonPrimitive(v.toString()) })

    private val about = data("settingsPage" to "about", "slockShellInstanceId" to "shell-1")

    private fun route(
        pageName: String,
        pageData: JsonObject,
        enabled: Boolean = true,
        fromRoot: Boolean = true,
    ) = raftStackOpenRoute(enabled, pageName, pageData, fromRoot)

    @Test fun `stack off keeps every page on the host path`() {
        assertEquals(RaftStackOpenRoute.Host, route(SETTINGS_NATIVE_DETAIL_PAGE, about, enabled = false))
        assertEquals(RaftStackOpenRoute.Host, route(SETTINGS_NATIVE_DETAIL_PAGE, about, enabled = false, fromRoot = false))
        assertEquals(RaftStackOpenRoute.Host, route("compose_thread", data("channelId" to "c1"), enabled = false))
        assertEquals(RaftStackOpenRoute.Host, route(APP_UPDATE_PAGE, data(), enabled = false))
    }

    @Test fun `stack on opens authenticated pages on the stack by default including newly stacked pages`() {
        assertEquals(RaftStackOpenRoute.Stack, route(SETTINGS_NATIVE_DETAIL_PAGE, about))
        assertEquals(RaftStackOpenRoute.Stack, route(SETTINGS_NATIVE_DETAIL_PAGE, about, fromRoot = false))
        assertEquals(
            RaftStackOpenRoute.Stack,
            route(RAFT_IN_APP_BROWSER_PAGE, data(RAFT_IN_APP_BROWSER_URL_KEY to "https://stamp.build/pulls/1", RAFT_IN_APP_BROWSER_TAB_ID_KEY to "1")),
        )
        assertEquals(
            RaftStackOpenRoute.Stack,
            route(RAFT_IN_APP_BROWSER_PAGE, data(RAFT_IN_APP_BROWSER_URL_KEY to "https://example.org/doc", RAFT_IN_APP_BROWSER_OUTBOUND_KEY to true), fromRoot = false),
        )
        assertTrue(RAFT_IN_APP_BROWSER_PAGE in RaftStackCoveredKeepsSizePages)
        assertEquals(RaftStackOpenRoute.Stack, route(APP_UPDATE_PAGE, data()))
        assertEquals(RaftStackOpenRoute.Stack, route(EXTERNAL_INVITE_PAGE, data("externalInviteToken" to "tok-1")))
        assertEquals(RaftStackOpenRoute.Stack, route(SERVER_JOIN_PAGE, data("serverJoinToken" to "tok-2")))
        assertEquals(RaftStackOpenRoute.Stack, route(RAFT_MESSAGE_LINK_NOT_FOUND_PAGE, data()))
        assertEquals(RaftStackOpenRoute.Stack, route(RAFT_MESSAGE_LINK_PUBLIC_PREVIEW_PAGE, data("serverSlug" to "acme", "channelId" to "c1")))
        assertEquals(
            RaftStackOpenRoute.Stack,
            route(AUTH_CHOOSE_SERVER_PAGE, data(AUTH_CHOOSE_SERVER_FROM_SHELL to true)),
        )
        for (surface in SettingsWebViewSurface.entries.filter { it != SettingsWebViewSurface.Onboarding }) {
            assertEquals(
                RaftStackOpenRoute.Stack,
                route(SETTINGS_WEB_VIEW_PAGE, data(SETTINGS_WEB_VIEW_SURFACE to surface.diagnosticsName)),
                "expected WebView surface ${surface.diagnosticsName} on stack",
            )
        }
        assertEquals(RaftStackOpenRoute.Stack, route("compose_future_authenticated_page", data()))
    }

    @Test fun `explicit host only exclusions stay on the host path`() {
        assertEquals(RaftStackOpenRoute.Host, route(LOGIN_PAGE, data()))
        assertEquals(RaftStackOpenRoute.Host, route(LOGIN_PAGE, data(RAFT_REPLACE_CURRENT_PAGE to true), fromRoot = false))
        assertEquals(RaftStackOpenRoute.Host, route(AUTH_PROFILE_SETUP_PAGE, data()))
        assertEquals(RaftStackOpenRoute.Host, route(AUTH_ABOUT_PAGE, data()))
        assertEquals(RaftStackOpenRoute.Host, route(HOME_ACTIVITY_PAGE, data()))
        assertEquals(RaftStackOpenRoute.Host, route(AUTH_CHOOSE_SERVER_PAGE, data()))
        assertEquals(
            RaftStackOpenRoute.Host,
            route(AUTH_CHOOSE_SERVER_PAGE, data(AUTH_CHOOSE_SERVER_FROM_SHELL to false)),
        )
        assertEquals(
            RaftStackOpenRoute.Host,
            route(SETTINGS_WEB_VIEW_PAGE, data(SETTINGS_WEB_VIEW_SURFACE to SettingsWebViewSurface.Onboarding.diagnosticsName)),
        )
        assertEquals(
            RaftStackOpenRoute.Host,
            route(SETTINGS_WEB_VIEW_PAGE, data(SETTINGS_WEB_VIEW_SURFACE to " onboarding ")),
        )
        assertEquals(RaftStackOpenRoute.Host, route("", data()))
        assertEquals(RaftStackOpenRoute.Host, route("   ", data()))
    }

    @Test fun `replace current page from root uses host path while non root replaces on stack`() {
        assertEquals(
            RaftStackOpenRoute.Host,
            route(SETTINGS_NATIVE_DETAIL_PAGE, data("settingsPage" to "about", RAFT_REPLACE_CURRENT_PAGE to true), fromRoot = true),
        )
        assertEquals(
            RaftStackOpenRoute.Stack,
            route(SETTINGS_NATIVE_DETAIL_PAGE, data("settingsPage" to "about", RAFT_REPLACE_CURRENT_PAGE to true), fromRoot = false),
        )
    }

    @Test fun `in-app browser route identity distinguishes app tabs and cross-origin outbound child pages`() {
        val appTab1 =
            raftPageRouteIdentity(
                RAFT_IN_APP_BROWSER_PAGE,
                data(RAFT_IN_APP_BROWSER_URL_KEY to "https://stamp.build/pulls/1", RAFT_IN_APP_BROWSER_TAB_ID_KEY to "1"),
            )
        val appTab2 =
            raftPageRouteIdentity(
                RAFT_IN_APP_BROWSER_PAGE,
                data(RAFT_IN_APP_BROWSER_URL_KEY to "https://stamp.build/pulls/2", RAFT_IN_APP_BROWSER_TAB_ID_KEY to "2"),
            )
        val outboundChild =
            raftPageRouteIdentity(
                RAFT_IN_APP_BROWSER_PAGE,
                data(RAFT_IN_APP_BROWSER_URL_KEY to "https://docs.example.org/spec", RAFT_IN_APP_BROWSER_OUTBOUND_KEY to true),
            )
        val otherOutboundChild =
            raftPageRouteIdentity(
                RAFT_IN_APP_BROWSER_PAGE,
                data(RAFT_IN_APP_BROWSER_URL_KEY to "https://github.com/botiverse/mobile", RAFT_IN_APP_BROWSER_OUTBOUND_KEY to true),
            )
        assertNotEquals(appTab1, appTab2)
        assertNotEquals(appTab1, outboundChild)
        assertNotEquals(outboundChild, otherOutboundChild)
    }

    @Test fun `the app shell stays on host except when clearing to shell root`() {
        val allowAll = RaftStackHostOnlyPages { _, _ -> false }
        assertEquals(
            RaftStackOpenRoute.Host,
            raftStackOpenRoute(true, RAFT_APP_SHELL_PAGE, data(), fromRoot = false, hostOnlyPages = allowAll),
        )
        assertEquals(
            RaftStackOpenRoute.Stack,
            raftStackOpenRoute(
                true,
                RAFT_APP_SHELL_PAGE,
                data(RAFT_CLEAR_TO_SHELL_ROOT to true),
                fromRoot = false,
                hostOnlyPages = allowAll,
            ),
        )
    }
}
