package build.raft.app

import build.raft.app.data.REGISTERED_SERVER_FEATURE_FLAG_KEYS
import build.raft.app.model.AvatarReference
import build.raft.app.model.appAvatarWireValueOrNull
import build.raft.app.model.raftShownHumanAvatarWireValueOrNull
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * The fallback rules [RaftAppAvatar] applies per kind, web `AvatarSlot` (botiverse/slock
 * `components/ui/AvatarSlot.tsx`, `agent/PixelAvatar.tsx` `AgentAvatar`, `member/PersonAvatar.tsx`):
 * which wire value a face draws, and what it shows without one or when its image fails.
 */
class RaftAvatarKindTest {
    @Test
    fun anAgentAlwaysHasAFaceAndFallsBackToTheRobot() {
        for (none in listOf(null, "", "   ", "gravatar:abc", "https://www.gravatar.com/avatar/abc")) {
            assertEquals("pixel:robot", raftAvatarFaceWireValue(RaftAvatarKind.Agent, none), "agent wire=$none")
        }
        assertEquals("pixel:cat", raftAvatarFaceWireValue(RaftAvatarKind.Agent, " pixel:cat "))
        assertEquals("https://cdn.example/agent.png", raftAvatarFaceWireValue(RaftAvatarKind.Agent, "https://cdn.example/agent.png"))
        assertEquals(AvatarReference.Pixel("cat"), AvatarReference.fromWireValue("pixel:cat"))
        assertEquals(AvatarReference.Random("seed-1"), AvatarReference.fromWireValue("pixel:random:seed-1"))
        assertNotNull(raftPixelAvatarRaster("pixel:cat"))
        assertNotNull(raftPixelAvatarRaster("pixel:robot"))
        assertNotNull(raftPixelAvatarRaster("pixel:random:seed-1"))
        // No image, or one that fails: the robot, never the agent's initials.
        assertEquals(RaftAvatarFallbackFace.DefaultPixel, raftAvatarFallbackFace(RaftAvatarKind.Agent, initials = "KI"))
    }

    @Test
    fun aPersonShowsOnlyTheirStoredAvatarElseThePlaceholder() {
        assertEquals(
            "https://app.example/api/avatars/users/abc123.webp",
            raftAvatarFaceWireValue(RaftAvatarKind.Human, "https://app.example/api/avatars/users/abc123.webp"),
        )
        assertEquals("/avatars/users/abc123.webp", raftAvatarFaceWireValue(RaftAvatarKind.Human, "/avatars/users/abc123.webp"))
        // An old social-provider picture, a retired pixel-human: value, a pixel key, a retired Gravatar, nothing: no face.
        for (
            none in listOf(
                null,
                "",
                "https://lh3.googleusercontent.com/a/x",
                "pixel:robot",
                "gravatar:abc",
                "pixel-human:v1:yellow.2.short.ink.wink.cap.none",
                "pixel-human:v1:sky.3.bun.brown.calm.none.none/auto",
            )
        ) {
            assertEquals(null, raftAvatarFaceWireValue(RaftAvatarKind.Human, none), "human wire=$none")
        }
        // No image, or one that fails: the placeholder person, never initials.
        assertEquals(RaftAvatarFallbackFace.Placeholder, raftAvatarFallbackFace(RaftAvatarKind.Human, initials = "AL"))
    }

    @Test
    fun retiredPixelHumanAvatarUrlIsIgnoredAndNeverParsedOrRasterized() {
        val retiredValues =
            listOf(
                "pixel-human:v1:yellow.2.short.ink.wink.cap.none",
                "pixel-human:v1:sky.3.bun.brown.calm.none.none/auto",
                "pixel-human:v2:future.recipe",
                "  PIXEL-HUMAN:v1:yellow.2.short.ink.wink.cap.none  ",
            )
        for (wire in retiredValues) {
            assertNull(AvatarReference.fromWireValue(wire), "fromWireValue($wire)")
            assertNull(wire.appAvatarWireValueOrNull(), "appAvatarWireValueOrNull($wire)")
            assertNull(wire.raftShownHumanAvatarWireValueOrNull(), "raftShownHumanAvatarWireValueOrNull($wire)")
            assertNull(raftAvatarFaceWireValue(RaftAvatarKind.Human, wire), "raftAvatarFaceWireValue(Human, $wire)")
            assertNull(raftAvatarFaceWireValue(RaftAvatarKind.Labeled, wire), "raftAvatarFaceWireValue(Labeled, $wire)")
            assertEquals(
                "pixel:robot",
                raftAvatarFaceWireValue(RaftAvatarKind.Agent, wire),
                "raftAvatarFaceWireValue(Agent, $wire)",
            )
            assertNull(raftPixelAvatarRaster(wire), "raftPixelAvatarRaster($wire)")
        }
        assertFalse("human_avatar_builder_v0" in REGISTERED_SERVER_FEATURE_FLAG_KEYS)
    }

    @Test
    fun aLabeledFaceShowsAnyImageElseItsInitials() {
        assertEquals("https://slack.example/u.png", raftAvatarFaceWireValue(RaftAvatarKind.Labeled, "https://slack.example/u.png"))
        assertEquals("pixel:cat", raftAvatarFaceWireValue(RaftAvatarKind.Labeled, "pixel:cat"))
        assertEquals(null, raftAvatarFaceWireValue(RaftAvatarKind.Labeled, " "))
        assertEquals(null, raftAvatarFaceWireValue(RaftAvatarKind.Labeled, "gravatar:abc"))
        assertEquals(RaftAvatarFallbackFace.Initials, raftAvatarFallbackFace(RaftAvatarKind.Labeled, initials = "S"))
        // No letter to take: the placeholder.
        assertEquals(RaftAvatarFallbackFace.Placeholder, raftAvatarFallbackFace(RaftAvatarKind.Labeled, initials = ""))
    }
}
