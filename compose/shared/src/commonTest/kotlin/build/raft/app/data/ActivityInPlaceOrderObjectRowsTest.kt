package build.raft.app.data

import build.raft.app.model.ChannelId
import build.raft.app.model.InboxItemKind
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * slock#19542 (#raft-architecture:#94): the in-place check's `order` and the object rows (an Artifact's)
 * beside the judged row. A comment on an Artifact re-reads the list and the answer has its row at a newer
 * time, above the rows here: that moves no conversation row, so it is no order drift. An object row that is
 * the same on both sides still places the judged row.
 */
class ActivityInPlaceOrderObjectRowsTest {
    private val judged = activityItem("channel-1").copy(latestActivitySeq = "10")
    private val other = activityItem("channel-2").copy(latestActivitySeq = "5")

    private fun artifact(at: String) =
        activityItem("unused").copy(
            key = activityObjectRowKey("artifact", "artifact-0"),
            kind = InboxItemKind.Object,
            channelId = ChannelId("object:artifact-0"),
            latestActivityAt = at,
            lastMessageAt = at,
            latestActivitySeq = null,
            activityObject = ActivityObjectRow(objectKind = "artifact", objectId = "artifact-0", eventAt = at),
        )

    private fun ActivityInPlaceCheck.fields(): Map<String, String> =
        outcomeDetail.split(';').associate { it.substringBefore('=') to it.substringAfter('=', "") }

    private fun checkOf(local: List<InboxItem>, served: List<InboxItem>): ActivityInPlaceCheck {
        val check = ActivityInPlaceDriftCheck(nowMillis = { 0L })
        check.notePatched(judged, InboxRefreshTrigger.MessageNew)
        return check.check(local = local, served = served).single()
    }

    @Test
    fun anObjectRowTheAnswerMovesToTheTopIsNoOrderDrift() {
        val result = checkOf(
            local = listOf(judged, other, artifact("2026-12-16T09:00:00.000Z")),
            served = listOf(artifact("2026-12-16T10:01:00.000Z"), judged, other),
        )
        assertEquals("match", result.result, result.outcomeDetail)
        assertEquals("0/0" to "1", result.fields()["order"] to result.fields()["behind"])
    }

    @Test
    fun anObjectRowNewerHereThanInTheAnswerIsLeftOutToo() {
        val result = checkOf(
            local = listOf(artifact("2026-12-16T10:01:00.000Z"), judged, other),
            served = listOf(judged, artifact("2026-12-16T09:00:00.000Z"), other),
        )
        assertEquals("match", result.result, result.outcomeDetail)
        assertEquals("0/0" to "1", result.fields()["order"] to result.fields()["ahead"])
    }

    @Test
    fun aRowOnTheWrongSideOfAnUnchangedObjectRowIsStillOrderDrift() {
        val same = artifact("2026-12-16T10:00:00.000Z")
        val result = checkOf(local = listOf(judged, same, other), served = listOf(same, judged, other))
        assertEquals("order", result.result, result.outcomeDetail)
        assertEquals("0/1", result.fields()["order"])
    }
}
