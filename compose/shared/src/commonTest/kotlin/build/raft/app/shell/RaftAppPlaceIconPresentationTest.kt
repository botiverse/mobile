package build.raft.app.shell

import build.raft.app.thread.ConnectedAppLogoImageState
import build.raft.app.thread.ConnectedAppLogoPainterEvent
import build.raft.app.thread.initialConnectedAppLogoImageState
import build.raft.app.thread.reduceConnectedAppLogoImageState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * raft-design AppRail "An App's monochrome icon" (#proj-apps:#152): the places lists draw the
 * monochrome icon as a glyph once it has loaded, and the coloured logo while it loads, when the
 * field is null, or when the image fails to load (never an empty box).
 */
class RaftAppPlaceIconPresentationTest {
    private val mono = "https://api.raft.test/api/integration-icons/stamp-mono.webp"

    @Test
    fun nullOrBlankMonochromeIconKeepsTheLogo() {
        for (url in listOf(null, "", "   ")) {
            val state = initialConnectedAppLogoImageState(url)
            assertEquals(RaftAppPlaceIconPresentation.Logo, raftAppPlaceIconPresentation(url, state), "url=$url")
        }
    }

    @Test
    fun monochromeIconKeepsTheLogoWhileLoadingAndIsTheGlyphOnceLoaded() {
        val loading = initialConnectedAppLogoImageState(mono)
        assertEquals(ConnectedAppLogoImageState.Loading, loading)
        assertEquals(RaftAppPlaceIconPresentation.LogoWhileGlyphLoads, raftAppPlaceIconPresentation(mono, loading))
        val loaded = reduceConnectedAppLogoImageState(mono, ConnectedAppLogoPainterEvent.Success)
        assertEquals(RaftAppPlaceIconPresentation.Glyph, raftAppPlaceIconPresentation(mono, loaded))
    }

    @Test
    fun failedMonochromeIconFallsBackToTheLogo() {
        val failed = reduceConnectedAppLogoImageState(mono, ConnectedAppLogoPainterEvent.Error)
        assertEquals(ConnectedAppLogoImageState.Failed, failed)
        assertEquals(RaftAppPlaceIconPresentation.Logo, raftAppPlaceIconPresentation(mono, failed))
    }

    @Test
    fun nativeTabBarMarksOnlyADecodedMonochromeIconAsAGlyph() {
        val glyph = RaftNativeTabBarAvatar(1, 1, IntArray(1))
        val logo = RaftNativeTabBarAvatar(1, 1, IntArray(1))
        val items =
            listOf(
                RaftBottomTabItemPayload(key = "app:a", label = "A", isAppPlace = true, monochromeIconSource = mono),
                RaftBottomTabItemPayload(key = "app:b", label = "B", isAppPlace = true),
                RaftBottomTabItemPayload(key = "app:c", label = "C", isAppPlace = true, monochromeIconSource = mono),
                RaftBottomTabItemPayload(key = "home", label = "Home"),
            )
        val state =
            raftNativeTabBarState(
                items = items,
                visible = true,
                appAvatars = mapOf("app:a" to glyph, "app:b" to logo),
                appGlyphKeys = setOf("app:a", "app:c"),
            )
        val byKey = state.items.associateBy { it.key }
        assertTrue(byKey.getValue("app:a").avatarIsGlyph)
        assertEquals(glyph, byKey.getValue("app:a").avatar)
        assertFalse(byKey.getValue("app:b").avatarIsGlyph)
        // A glyph key with nothing decoded is not a glyph: the host keeps its own fallback.
        assertFalse(byKey.getValue("app:c").avatarIsGlyph)
        assertFalse(byKey.getValue("home").avatarIsGlyph)
    }
}
