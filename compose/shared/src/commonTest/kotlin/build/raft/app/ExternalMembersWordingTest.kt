package build.raft.app

import build.raft.app.resources.Res
import build.raft.app.resources.channel_settings_members_external
import build.raft.app.resources.channel_settings_members_feishu
import build.raft.app.resources.channel_settings_members_slack
import build.raft.app.resources.thread_members_external
import build.raft.app.resources.thread_members_external_feishu
import build.raft.app.resources.thread_members_external_neutral
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A bridged channel's external members are named by their chat app (botiverse/slock #17896
 * `externalMemberWording.ts`): one distinct known provider names the group, mixed or unknown
 * providers read "external". Slack keeps its existing strings.
 */
class ExternalMembersWordingTest {
    @Test
    fun slackOnlyKeepsTheSlackWording() {
        assertEquals(ExternalMembersWording.Slack, externalMembersWording(listOf("slack")))
        assertEquals(ExternalMembersWording.Slack, externalMembersWording(listOf("slack", "slack", " Slack ")))
        assertEquals(Res.string.thread_members_external, ExternalMembersWording.Slack.participantsTitleResource())
        assertEquals(Res.string.channel_settings_members_slack, ExternalMembersWording.Slack.membersCountResource())
    }

    @Test
    fun feishuOnlyIsNamedFeishu() {
        assertEquals(ExternalMembersWording.Feishu, externalMembersWording(listOf("feishu", "feishu")))
        assertEquals(Res.string.thread_members_external_feishu, ExternalMembersWording.Feishu.participantsTitleResource())
        assertEquals(Res.string.channel_settings_members_feishu, ExternalMembersWording.Feishu.membersCountResource())
    }

    @Test
    fun mixedProvidersAreExternal() {
        assertEquals(ExternalMembersWording.External, externalMembersWording(listOf("slack", "feishu")))
        assertEquals(ExternalMembersWording.External, externalMembersWording(listOf("feishu", "slack", "feishu")))
        assertEquals(Res.string.thread_members_external_neutral, ExternalMembersWording.External.participantsTitleResource())
        assertEquals(Res.string.channel_settings_members_external, ExternalMembersWording.External.membersCountResource())
    }

    @Test
    fun unknownMissingOrNoProvidersAreExternal() {
        assertEquals(ExternalMembersWording.External, externalMembersWording(listOf("teams")))
        assertEquals(ExternalMembersWording.External, externalMembersWording(listOf("slack", "teams")))
        assertEquals(ExternalMembersWording.External, externalMembersWording(listOf(null)))
        assertEquals(ExternalMembersWording.External, externalMembersWording(listOf("slack", null)))
        assertEquals(ExternalMembersWording.External, externalMembersWording(emptyList()))
    }
}
