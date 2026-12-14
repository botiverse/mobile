package build.raft.app.base

import kotlin.test.Test
import kotlin.test.assertEquals

class RaftPerformanceMarkerContractTest {
    @Test
    fun sanitizeMetadataRetainsAllowlistedNumericBooleanAndClosedSetValues() {
        val result =
            RaftPerformanceMarkerContract.sanitizeMetadata(
                mapOf(
                    "network_ms" to "150",
                    "recompose_layout_ms" to "12",
                    "queryLen" to "5",
                    "refresh" to "true",
                    "result" to "OK",
                    "kind" to "CHANNEL",
                    "tab" to "activity",
                    "from" to "home",
                    "to" to "tasks",
                ),
            )
        assertEquals(
            mapOf(
                "network_ms" to "150",
                "recompose_layout_ms" to "12",
                "queryLen" to "5",
                "refresh" to "true",
                "result" to "ok",
                "kind" to "channel",
                "tab" to "activity",
                "from" to "home",
                "to" to "tasks",
            ),
            result,
        )
    }

    @Test
    fun sanitizeMetadataDropsUnknownKeysRawIdsAndOutOfDomainValues() {
        val result =
            RaftPerformanceMarkerContract.sanitizeMetadata(
                mapOf(
                    "serverId" to "bccd5969-5c94-498c-9221-625f87d5ca12",
                    "title" to "Secret channel title",
                    "query" to "private search text",
                    "from" to "bccd5969-5c94-498c-9221-625f87d5ca12",
                    "to" to "094583f4-473f-41d2-91d5-2af511732d62",
                    "network_ms" to "-5",
                    "queryLen" to "12ms",
                    "refresh" to "yes",
                    "result" to "custom_error_with_user_info",
                    "messages" to "42",
                ),
            )
        assertEquals(mapOf("messages" to "42"), result)
    }

    @Test
    fun sanitizeSceneIdAcceptsSafeRouteOrShortHashAndRejectsRawIds() {
        assertEquals(
            "kuikly_home_search",
            RaftPerformanceMarkerContract.sanitizeSceneId("kuikly_home_search", "kuikly_home_search"),
        )
        assertEquals(
            "kuikly_thread:a1b2c3d4",
            RaftPerformanceMarkerContract.sanitizeSceneId("kuikly_thread:a1b2c3d4", "kuikly_thread"),
        )
        assertEquals(
            "kuikly_thread:unknown",
            RaftPerformanceMarkerContract.sanitizeSceneId("kuikly_thread:unknown", "kuikly_thread"),
        )
        assertEquals(
            "kuikly_thread",
            RaftPerformanceMarkerContract.sanitizeSceneId(
                rawSceneId = "kuikly_thread:bccd5969-5c94-498c-9221-625f87d5ca12",
                safeRoute = "kuikly_thread",
            ),
        )
        assertEquals(
            "kuikly_thread:deadbeef",
            RaftPerformanceMarkerContract.sanitizeSceneId(
                rawSceneId = "ch_secret_channel_id",
                safeRoute = "kuikly_thread",
                fallbackSceneId = "kuikly_thread:deadbeef",
            ),
        )
    }
}
