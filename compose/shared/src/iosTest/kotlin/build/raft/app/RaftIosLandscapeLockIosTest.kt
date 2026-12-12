package build.raft.app

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** #proj-workspace:#512: iOS side of the Artifact viewer's landscape lock and its RaftHost. */
class RaftIosLandscapeLockIosTest {
    private class Recorder : RaftIosOrientationApplier {
        val calls = mutableListOf<Boolean>()
        override fun applyLandscapeLock(landscape: Boolean) {
            calls += landscape
        }
    }

    @AfterTest
    fun reset() {
        RaftIosOrientationHost.apply(false)
        RaftIosOrientationHost.applier = null
    }

    @Test
    fun hostRecordsTheLockForTheAppDelegateAndForwardsIt() {
        val recorder = Recorder()
        RaftIosOrientationHost.applier = recorder
        RaftIosOrientationHost.apply(true)
        assertTrue(RaftIosOrientationHost.landscapeLocked)
        RaftIosOrientationHost.apply(false)
        assertFalse(RaftIosOrientationHost.landscapeLocked)
        assertEquals(listOf(true, false), recorder.calls)
    }

    @Test
    fun bridgeScriptAdvertisesTheConfiguredCapabilities() {
        val viewer = raftIosHostBridgeScript(raftArtifactViewerHostCapabilities(isPhone = true))
        assertTrue("capabilities:['viewport:orientation','navigation:back-intercept']" in viewer, viewer)
        assertFalse("raft-feedback-v1" in viewer)
        assertTrue("capabilities:['raft-feedback-v1']" in raftIosHostBridgeScript(RAFT_HOST_DEFAULT_CAPABILITIES))
    }
}
