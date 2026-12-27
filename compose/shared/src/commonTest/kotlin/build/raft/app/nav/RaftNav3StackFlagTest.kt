package build.raft.app.nav

import build.raft.app.data.InMemoryRaftKeyValueStore
import build.raft.app.data.MOBILE_NAV3_STACK_FEATURE_FLAG_KEY
import build.raft.app.data.getBoolean
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The Navigation 3 stack switch: build default, server value or kill variant, local override, decided once per process. */
class RaftNav3StackFlagTest {
    private val store = InMemoryRaftKeyValueStore()

    @BeforeTest @AfterTest fun reset() = RaftNav3StackFlag.resetForTests()

    @Test fun `off by default`() {
        assertFalse(RaftNav3StackFlag.stored(store))
        assertFalse(RaftNav3StackFlag.launchDecision { store })
    }

    @Test fun `the last server evaluation of the key is kept and other keys are ignored`() {
        RaftNav3StackFlag.recordServerEvaluation(store, "server_labs_ui_v0", true)
        assertFalse(RaftNav3StackFlag.stored(store))
        RaftNav3StackFlag.recordServerEvaluation(store, MOBILE_NAV3_STACK_FEATURE_FLAG_KEY, true)
        assertTrue(RaftNav3StackFlag.stored(store))
        // Default-off debug builds turn off again when the server stops enabling the flag.
        RaftNav3StackFlag.recordServerEvaluation(store, MOBILE_NAV3_STACK_FEATURE_FLAG_KEY, false)
        assertFalse(RaftNav3StackFlag.stored(store))
    }

    @Test fun `the process keeps its launch decision until the next start`() {
        assertFalse(RaftNav3StackFlag.launchDecision { store })
        RaftNav3StackFlag.setLocalOverride(store, true)
        assertFalse(RaftNav3StackFlag.launchDecision { store }, "a switch must not change the open window")
        RaftNav3StackFlag.resetForTests() // next app start
        assertTrue(RaftNav3StackFlag.launchDecision { store })
    }

    @Test fun `a store failure reads off`() {
        assertFalse(RaftNav3StackFlag.launchDecision { error("no store yet") })
    }

    @Test fun `alpha and release builds default on while debug builds default off`() {
        assertTrue(RaftNav3StackFlag.stored(store, buildDefault = true))
        assertTrue(RaftNav3StackFlag.localOverride(store, buildDefault = true), "the developer switch shows on")
        assertFalse(RaftNav3StackFlag.stored(store, buildDefault = false))
        assertFalse(RaftNav3StackFlag.localOverride(store, buildDefault = false))
    }

    @Test fun `absent or default off server evaluation does not disable build default on`() {
        RaftNav3StackFlag.recordServerEvaluation(store, MOBILE_NAV3_STACK_FEATURE_FLAG_KEY, enabled = false, variant = null)
        assertFalse(store.getBoolean(RaftNav3StackFlag.KEY_SERVER_KILL, false))
        assertTrue(RaftNav3StackFlag.stored(store, buildDefault = true))
        assertFalse(RaftNav3StackFlag.stored(store, buildDefault = false))
    }

    @Test fun `server kill variant disables build default on and clears when flag turns off`() {
        for (variant in listOf("off", "kill", "disabled", " OFF ")) {
            RaftNav3StackFlag.recordServerEvaluation(store, MOBILE_NAV3_STACK_FEATURE_FLAG_KEY, enabled = true, variant = variant)
            assertTrue(store.getBoolean(RaftNav3StackFlag.KEY_SERVER_KILL, false), "variant $variant must arm kill switch")
            assertFalse(store.getBoolean(RaftNav3StackFlag.KEY_SERVER_LAST, false), "kill variant must not record server enabled")
            assertFalse(RaftNav3StackFlag.stored(store, buildDefault = true), "variant $variant must override buildDefault")
            assertFalse(RaftNav3StackFlag.stored(store, buildDefault = false))

            // Disabling or deleting the flag on the server clears the kill-switch and restores buildDefault.
            RaftNav3StackFlag.recordServerEvaluation(store, MOBILE_NAV3_STACK_FEATURE_FLAG_KEY, enabled = false, variant = null)
            assertFalse(store.getBoolean(RaftNav3StackFlag.KEY_SERVER_KILL, false))
            assertTrue(RaftNav3StackFlag.stored(store, buildDefault = true))
            assertFalse(RaftNav3StackFlag.stored(store, buildDefault = false))
        }
    }

    @Test fun `local developer override true wins over server kill switch`() {
        RaftNav3StackFlag.recordServerEvaluation(store, MOBILE_NAV3_STACK_FEATURE_FLAG_KEY, enabled = true, variant = "off")
        assertFalse(RaftNav3StackFlag.stored(store, buildDefault = true))

        RaftNav3StackFlag.setLocalOverride(store, true)
        assertTrue(RaftNav3StackFlag.stored(store, buildDefault = true))
        assertTrue(RaftNav3StackFlag.stored(store, buildDefault = false))

        RaftNav3StackFlag.setLocalOverride(store, false)
        assertFalse(RaftNav3StackFlag.stored(store, buildDefault = true))
    }

    @Test fun `non kill enabled server evaluation clears prior kill switch`() {
        RaftNav3StackFlag.recordServerEvaluation(store, MOBILE_NAV3_STACK_FEATURE_FLAG_KEY, enabled = true, variant = "kill")
        assertFalse(RaftNav3StackFlag.stored(store, buildDefault = true))

        RaftNav3StackFlag.recordServerEvaluation(store, MOBILE_NAV3_STACK_FEATURE_FLAG_KEY, enabled = true, variant = null)
        assertFalse(store.getBoolean(RaftNav3StackFlag.KEY_SERVER_KILL, false))
        assertTrue(RaftNav3StackFlag.stored(store, buildDefault = true))
        assertTrue(RaftNav3StackFlag.stored(store, buildDefault = false))
    }

    @Test fun `remote kill switch takes effect on next launch not mid process`() {
        RaftNav3StackFlag.buildDefaultOn = true
        assertTrue(RaftNav3StackFlag.launchDecision { store })

        RaftNav3StackFlag.recordServerEvaluation(store, MOBILE_NAV3_STACK_FEATURE_FLAG_KEY, enabled = true, variant = "off")
        assertTrue(RaftNav3StackFlag.launchDecision { store }, "kill switch must not change open window mid process")

        RaftNav3StackFlag.resetForTests()
        RaftNav3StackFlag.buildDefaultOn = true
        assertFalse(RaftNav3StackFlag.launchDecision { store }, "kill switch reverts to multi-Activity on next launch")
    }
}
