package build.raft.app.data

import build.raft.app.markdown.raftMermaidDiagramFilename
import build.raft.app.model.MemberId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class AgentSkillsAndMermaidToolbarTest {
    private val agentId = MemberId("agent-1")

    @Test
    fun parseSharedAgentSkillsOrdersBuiltinGlobalWorkspaceOmitsEmptyAndPreservesState() {
        val body =
            """
            {
              "state": "stale",
              "global": [],
              "workspace": [
                {
                  "name": "deploy",
                  "displayName": "Deploy",
                  "description": "Ship to prod",
                  "userInvocable": true,
                  "sourcePath": ".agents/skills"
                }
              ],
              "builtin": [
                {
                  "name": "simplify",
                  "displayName": "Simplify",
                  "description": "Code cleanup",
                  "userInvocable": true,
                  "sourcePath": ""
                }
              ]
            }
            """.trimIndent()

        val snapshot = assertNotNull(parseSharedAgentSkillsSnapshot(body, agentId))
        assertEquals(AgentSkillsState.Stale, snapshot.state)
        assertEquals(listOf("Builtin", "Workspace"), snapshot.groups.map { it.title })
        assertEquals(listOf(""), snapshot.groups[0].paths.map { it.path })
        assertEquals(listOf(".agents/skills"), snapshot.groups[1].paths.map { it.path })
    }

    @Test
    fun parseSharedAgentSkillsRecognizesUnavailableAndDefaultsToOk() {
        val unavailable =
            assertNotNull(
                parseSharedAgentSkillsSnapshot(
                    """{"state":"unavailable","builtin":[],"global":[],"workspace":[]}""",
                    agentId,
                )
            )
        assertEquals(AgentSkillsState.Unavailable, unavailable.state)
        assertTrue(unavailable.groups.isEmpty())

        val okEmpty =
            assertNotNull(
                parseSharedAgentSkillsSnapshot(
                    """{"global":[],"workspace":[]}""",
                    agentId,
                )
            )
        assertEquals(AgentSkillsState.Ok, okEmpty.state)
        assertTrue(okEmpty.groups.isEmpty())
    }

    @Test
    fun sharedAgentDetailStoreSetAgentSkillsReplacesSkillsInPlace() {
        val initialDetail =
            AgentDetailSnapshot(
                agentId = agentId,
                directMessages = emptyList(),
                reminders = emptyList(),
                activity = emptyList(),
                skills = AgentSkillsSnapshot(agentId = agentId, state = AgentSkillsState.LoadFailed),
            )
        val store =
            SharedAgentDetailStore(
                initialState =
                    SharedAgentDetailState(
                        agentId = agentId,
                        detail = initialDetail,
                    ),
            )
        val freshSkills =
            AgentSkillsSnapshot(
                agentId = agentId,
                state = AgentSkillsState.Ok,
                groups =
                    listOf(
                        AgentSkillGroup(
                            title = "Builtin",
                            count = 1,
                            paths = listOf(AgentSkillPathGroup(path = "", count = 1, skills = listOf(AgentSkillSummary(name = "Simplify")))),
                        )
                    ),
            )
        store.dispatch(SharedAgentDetailIntent.SetAgentSkills(agentId, freshSkills))
        val updated = assertNotNull(store.state.value.detail)
        assertEquals(AgentSkillsState.Ok, updated.skills.state)
        assertEquals(1, updated.skills.groups.size)
        assertEquals("Builtin", updated.skills.groups.single().title)
    }

    @Test
    fun raftMermaidDiagramFilenameMatchesWebFnv1aHash() {
        val first = raftMermaidDiagramFilename("graph TD\nA-->B", "mmd")
        val second = raftMermaidDiagramFilename("graph TD\nA-->B", ".mmd")
        val other = raftMermaidDiagramFilename("graph LR\nA-->B", "mmd")
        assertEquals(first, second)
        assertTrue(first.matches(Regex("^mermaid-[0-9a-f]{8}\\.mmd$")), "Unexpected filename: $first")
        assertTrue(first != other)
        // Known FNV-1a 32-bit vector for empty string is 0x811c9dc5
        assertEquals("mermaid-811c9dc5.mmd", raftMermaidDiagramFilename("", "mmd"))
        // Known FNV-1a 32-bit vector for "a" is 0xe40c292c
        assertEquals("mermaid-e40c292c.mmd", raftMermaidDiagramFilename("a", "mmd"))
    }
}
