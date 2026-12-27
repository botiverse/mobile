package build.raft.app.composer

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import build.raft.app.ComposerAppliedTransformState
import build.raft.app.ComposerCopyReplacement
import build.raft.app.ComposerImmVisualSelectionSyncTracker
import build.raft.app.ComposerMentionAtomicBackspaceExpansion
import build.raft.app.ComposerMentionAtomicBackspaceState
import build.raft.app.ComposerMentionCandidate
import build.raft.app.ComposerMentionEditTracker
import build.raft.app.ComposerMentionPillRect
import build.raft.app.ComposerMentionTextLayoutMetrics
import build.raft.app.ComposerMentionUnit
import build.raft.app.ComposerMentionUnitStyle
import build.raft.app.ComposerRawCopyMapping
import build.raft.app.ComposerRawCopySelectionTracker
import build.raft.app.ComposerRenderedMentionSnapshot
import build.raft.app.ComposerStructuredMentionAgentType
import build.raft.app.ComposerStructuredMentionExternalType
import build.raft.app.ComposerStructuredMentionUserType
import build.raft.app.ComposerWrittenMentionHow
import build.raft.app.ComposerWrittenMentions
import build.raft.app.LiveMarkdownEditorTheme
import build.raft.app.MentionNamesakeCandidate
import build.raft.app.MentionNamesakeHandleAlpha
import build.raft.app.MentionNamesakeHandleFontScale
import build.raft.app.RaftComposerSuggestionTrigger
import build.raft.app.ThreadComposerMentionNicknamesController
import build.raft.app.buildComposerMentionUnits
import build.raft.app.buildLiveMarkdownRenderPlan
import build.raft.app.composerCaretAfterMentionUnit
import build.raft.app.composerDrawableMentionOccurrences
import build.raft.app.composerHandleOwners
import build.raft.app.composerMentionAtomicBackspaceRange
import build.raft.app.composerMentionPlaces
import build.raft.app.composerMentionsWritten
import build.raft.app.composerSuggestionTriggerOwnedByMentionUnit
import build.raft.app.composerWrittenMentionHandles
import build.raft.app.computeComposerMentionPillRects
import build.raft.app.computeComposerMentionScrollOffset
import build.raft.app.computeComposerRawCopyMapping
import build.raft.app.computeComposerRawCopyMappings
import build.raft.app.computeComposerVisualSelection
import build.raft.app.computeComposerVisualSelectionFromReplacements
import build.raft.app.threadComposerSuggestionTrigger
import build.raft.app.data.MENTION_NICKNAMES_FEATURE_FLAG_KEY
import build.raft.app.data.REGISTERED_SERVER_FEATURE_FLAG_KEYS
import build.raft.app.data.SERVER_FEATURE_FLAG_CLIENT_DEFAULT_ON_KEYS
import build.raft.app.data.SERVER_FEATURE_FLAG_LAST_KNOWN_KEYS
import build.raft.app.data.ThreadSendMessageMention
import build.raft.app.markdown.ThreadMarkdownTag
import build.raft.app.markdown.ThreadMarkdownTagKind
import build.raft.app.mentionNamesakeHandles
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.network.sync.DiagnosticFeatureFlagOverrideRegistry
import build.raft.app.network.sync.ReadStateV1DiagnosticOverrideController
import build.raft.app.thread.RaftThreadMemberItem
import build.raft.app.thread.threadMarkdownMentionDisplayLabels
import build.raft.app.threadComposerLiveMarkdownSpans
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ComposerMentionNicknamesTest {
    private val me = ThreadSendMessageMention(ComposerStructuredMentionUserType, "me", "artin")
    private val rose = ThreadSendMessageMention(ComposerStructuredMentionAgentType, "a-rose", "rose")
    private val ops = ThreadSendMessageMention(ComposerStructuredMentionAgentType, "a-ops", "ops")
    private val alice = ThreadSendMessageMention(ComposerStructuredMentionUserType, "u-alice", "alice")
    private val aliceAgent = ThreadSendMessageMention(ComposerStructuredMentionAgentType, "a-alice", "alice")
    private val lin = ThreadSendMessageMention(ComposerStructuredMentionUserType, "u-lin", "小林")
    private val linzi = ThreadSendMessageMention(ComposerStructuredMentionUserType, "u-linzi", "小林子")
    private val slackBob = ThreadSendMessageMention(ComposerStructuredMentionExternalType, "x-bob", "bob")

    private fun candidate(mention: ThreadSendMessageMention, displayName: String? = null) =
        ComposerMentionCandidate(type = mention.type, id = mention.id, name = mention.name, displayName = displayName)

    private fun resolveWritten(
        how: ComposerWrittenMentionHow,
        handles: List<String> = emptyList(),
        mentions: List<ThreadSendMessageMention> = emptyList(),
        mentionable: List<ThreadSendMessageMention>,
        others: List<ThreadSendMessageMention> = emptyList(),
    ): List<ThreadSendMessageMention> {
        val candidates = mentionable.map { candidate(it) }
        val owners = composerHandleOwners(candidates, others)
        return composerMentionsWritten(ComposerWrittenMentions(how = how, handles = handles, mentions = mentions), owners, candidates)
    }

    @Test
    fun featureFlagIsRegisteredDefaultOffAndInDiagnosticOverrides() {
        assertEquals("mention_nicknames_v0", MENTION_NICKNAMES_FEATURE_FLAG_KEY)
        assertTrue(MENTION_NICKNAMES_FEATURE_FLAG_KEY in REGISTERED_SERVER_FEATURE_FLAG_KEYS)
        assertFalse(MENTION_NICKNAMES_FEATURE_FLAG_KEY in SERVER_FEATURE_FLAG_CLIENT_DEFAULT_ON_KEYS)
        assertFalse(MENTION_NICKNAMES_FEATURE_FLAG_KEY in SERVER_FEATURE_FLAG_LAST_KNOWN_KEYS)
        val registry =
            DiagnosticFeatureFlagOverrideRegistry(
                nowMillis = { 1000L },
                readStateController = ReadStateV1DiagnosticOverrideController { 1000L },
            )
        assertTrue(MENTION_NICKNAMES_FEATURE_FLAG_KEY in registry.supportedKeys)
    }

    @Test
    fun namesakeHandlesDisambiguateSharedNicknamesAndRespectNfcCaseAndDeletedAgents() {
        val handles =
            mentionNamesakeHandles(
                listOf(
                    MentionNamesakeCandidate(ComposerStructuredMentionAgentType, "a1", "rose", "Kakyoin"),
                    MentionNamesakeCandidate(ComposerStructuredMentionAgentType, "a2", "lin-ops", "小林 "),
                    MentionNamesakeCandidate(ComposerStructuredMentionUserType, "u1", "lin-design", "小林"),
                    MentionNamesakeCandidate(ComposerStructuredMentionUserType, "u2", "chenmo", "陈默"),
                    MentionNamesakeCandidate(ComposerStructuredMentionUserType, "u3", "Rose", null),
                    // Same person listed twice must never self-collide.
                    MentionNamesakeCandidate(ComposerStructuredMentionUserType, "u2", "chenmo", "陈默"),
                    // External Slack member excluded.
                    MentionNamesakeCandidate(ComposerStructuredMentionExternalType, "x1", "slack-chen", "陈默"),
                )
            )
        assertEquals(mapOf("agent:a2" to "lin-ops", "user:u1" to "lin-design"), handles)

        // NFC equivalence: decomposed "e\u0301" matches composed "\u00E9".
        val nfcHandles =
            mentionNamesakeHandles(
                listOf(
                    MentionNamesakeCandidate(ComposerStructuredMentionUserType, "u1", "cafe-1", "Cafe\u0301"),
                    MentionNamesakeCandidate(ComposerStructuredMentionUserType, "u2", "cafe-2", "Caf\u00E9"),
                )
            )
        assertEquals(mapOf("user:u1" to "cafe-1", "user:u2" to "cafe-2"), nfcHandles)

        // Deleted agent makes nobody else a namesake, while its own old mention is disambiguated.
        val deletedHandles =
            mentionNamesakeHandles(
                listOf(
                    MentionNamesakeCandidate(ComposerStructuredMentionAgentType, "a1", "lin-old", "小林", isListed = false),
                    MentionNamesakeCandidate(ComposerStructuredMentionUserType, "u1", "lin-design", "小林", isListed = true),
                )
            )
        assertEquals(mapOf("agent:a1" to "lin-old"), deletedHandles)

        // A raw handle that equals another member's nickname collides.
        val handleAsNickname =
            mentionNamesakeHandles(
                listOf(
                    MentionNamesakeCandidate(ComposerStructuredMentionUserType, "u2", "atlas", null),
                    MentionNamesakeCandidate(ComposerStructuredMentionAgentType, "a1", "atlas-2", "atlas"),
                )
            )
        assertEquals(setOf("agent:a1", "user:u2"), handleAsNickname.keys)
    }

    @Test
    fun sentMessageDisplayLabelsAttachNamesakeHandlesOnlyWhenFlagEnabled() {
        val members =
            listOf(
                RaftThreadMemberItem(id = "u1", displayName = "小林", handle = "lin-design", kind = "human"),
                RaftThreadMemberItem(id = "a2", displayName = "小林", handle = "lin-ops", kind = "agent"),
                RaftThreadMemberItem(id = "u3", displayName = "陈默", handle = "chenmo", kind = "human"),
            )
        val serverMembers =
            listOf(
                MemberProfile(
                    id = MemberId("a-old"),
                    handle = "chen-old",
                    displayName = "陈默",
                    kind = MemberKind.Agent,
                    agentDeletedAt = "2026-12-01T00:00:00Z",
                )
            )
        val linTag = ThreadMarkdownTag("@lin-design", ThreadMarkdownTagKind.UserMention)
        val chenTag = ThreadMarkdownTag("@chenmo", ThreadMarkdownTagKind.UserMention)
        val oldChenTag = ThreadMarkdownTag("@chen-old", ThreadMarkdownTagKind.UserMention)

        val offLabels = threadMarkdownMentionDisplayLabels(members, emptyList(), serverMembers, mentionNicknamesEnabled = false)
        assertNull(offLabels.namesakeHandleFor(linTag))
        assertNull(offLabels.namesakeHandleFor(chenTag))

        val onLabels = threadMarkdownMentionDisplayLabels(members, emptyList(), serverMembers, mentionNicknamesEnabled = true)
        assertEquals("lin-design", onLabels.namesakeHandleFor(linTag))
        assertNull(onLabels.namesakeHandleFor(chenTag), "deleted agent must not make listed user a namesake")
        assertEquals("chen-old", onLabels.namesakeHandleFor(oldChenTag), "deleted agent's own old mention is disambiguated")
    }

    @Test
    fun handleOwnersAndWrittenMentionsMatchWebRules() {
        assertEquals(
            listOf(rose),
            resolveWritten(ComposerWrittenMentionHow.Typed, handles = listOf("rose", "rose", "nobody"), mentionable = listOf(rose, me), others = listOf(rose, me)),
        )
        // Duplicate handle names nobody across typed/pasted/restored.
        for (how in ComposerWrittenMentionHow.entries) {
            assertEquals(emptyList(), resolveWritten(how, handles = listOf("alice"), mentionable = listOf(alice, aliceAgent)))
            assertEquals(emptyList(), resolveWritten(how, handles = listOf("bob"), mentionable = listOf(slackBob)))
        }
        // Raft person with same handle as external member is named.
        val bobUser = ThreadSendMessageMention(ComposerStructuredMentionUserType, "u-bob", "bob")
        assertEquals(listOf(bobUser), resolveWritten(ComposerWrittenMentionHow.Pasted, handles = listOf("bob"), mentionable = listOf(slackBob, bobUser)))

        // Joint channel person sharing reader's handle names nobody when typed.
        val otherArtin = ThreadSendMessageMention(ComposerStructuredMentionUserType, "u-artin-2", "artin")
        assertEquals(emptyList(), resolveWritten(ComposerWrittenMentionHow.Typed, handles = listOf("artin"), mentionable = listOf(otherArtin), others = listOf(me, otherArtin)))

        // Pasted CJK suffix resolution.
        assertEquals(listOf(ops), resolveWritten(ComposerWrittenMentionHow.Pasted, handles = listOf("ops的"), mentionable = listOf(ops)))
        assertEquals(emptyList(), resolveWritten(ComposerWrittenMentionHow.Pasted, handles = listOf("小林子"), mentionable = listOf(lin)))
        val opsKun = ThreadSendMessageMention(ComposerStructuredMentionUserType, "u-ops-kun", "ops君")
        assertEquals(emptyList(), resolveWritten(ComposerWrittenMentionHow.Pasted, handles = listOf("ops君"), mentionable = listOf(ops), others = listOf(opsKun)))
        assertEquals(emptyList(), resolveWritten(ComposerWrittenMentionHow.Restored, handles = listOf("ops君"), mentionable = listOf(ops)))

        // Restored mention keeps its picked person while still mentionable.
        assertEquals(
            listOf(aliceAgent),
            resolveWritten(ComposerWrittenMentionHow.Restored, handles = listOf("alice"), mentions = listOf(aliceAgent), mentionable = listOf(alice, aliceAgent)),
        )
        assertEquals(
            listOf(slackBob),
            resolveWritten(ComposerWrittenMentionHow.Pasted, handles = listOf("bob"), mentions = listOf(slackBob), mentionable = listOf(slackBob)),
        )
    }

    @Test
    fun mentionPlacesPreferLongestMatchAndExcludeCodeEmailAndConversationRefs() {
        val places = composerMentionPlaces("@小林 @小林子", listOf("小林", "小林子"))
        assertEquals(listOf("小林" to 0, "小林子" to 4), places.map { it.name to it.from })

        assertEquals(emptyList(), composerMentionPlaces("@小林子", listOf("小林"), listOf("小林", "小林子")))
        assertEquals(
            listOf("小林" to 0, "小林" to 7),
            composerMentionPlaces("@小林的 草案@小林", listOf("小林"), listOf(lin.name, linzi.name)).map { it.name to it.from },
        )
        assertEquals(
            listOf("ops" to 6),
            composerMentionPlaces("@ops君 @ops", listOf("ops"), listOf("ops君")).map { it.name to it.from },
        )
        assertEquals(
            listOf("acme" to 43),
            composerMentionPlaces("ops@acme.com dm:@acme lounge:@acme `@acme` @acme. ok", listOf("acme")).map { it.name to it.from },
        )
        assertEquals(listOf("小林子", "ops君"), composerWrittenMentionHandles("ops@acme.com dm:@acme `@acme` @小林子, @ops君"))
        assertEquals(listOf("ops"), composerWrittenMentionHandles("@rose @ops", 6..9))
    }

    @Test
    fun editTrackerPreservesMentionAcrossPinyinImeCommitAndCutPaste() {
        val tracker = ComposerMentionEditTracker()
        val allHandles = setOf("rose", "alice")

        // Typing Pinyin right after `@rose` (`@rose` -> `@rosed` -> `@rosede` -> `@rose的`) restores `rose`.
        val step1 = tracker.onUserEdit("hi @rose", "hi @rosed", TextRange(9), TextRange(8, 9), listOf(rose), allHandles)
        assertNull(step1)
        val step2 = tracker.onUserEdit("hi @rosed", "hi @rosede", TextRange(10), TextRange(8, 10), emptyList(), allHandles)
        assertNull(step2)
        val step3 = tracker.onUserEdit("hi @rosede", "hi @rose的", TextRange(9), null, emptyList(), allHandles)
        assertNotNull(step3)
        assertEquals(listOf(rose), step3.mentions)

        // Cutting and pasting back into the same draft restores picked person even if ambiguous.
        val cut = tracker.onUserEdit("hi @alice ok", "", TextRange(0), null, listOf(aliceAgent), allHandles)
        assertNull(cut)
        val pasted = tracker.onUserEdit("", "hi @alice ok", TextRange(12), null, emptyList(), allHandles)
        assertNotNull(pasted)
        assertEquals(ComposerWrittenMentionHow.Pasted, pasted.how)
        assertEquals(listOf(aliceAgent), pasted.mentions)

        // New draft clears cut memory.
        tracker.forgetDraftState()
        val pastedAfterReset = tracker.onUserEdit("", "hi @alice ok", TextRange(12), null, emptyList(), allHandles)
        assertNotNull(pastedAfterReset)
        assertEquals(emptyList(), pastedAfterReset.mentions)
        assertEquals(listOf("alice"), pastedAfterReset.handles)
    }

    @Test
    fun atomicBackspaceAndAfterMentionUnitDetectionMatchWebBehavior() {
        val units =
            buildComposerMentionUnits(
                selectedMentions = listOf(rose),
                candidates = listOf(candidate(rose, "Kakyoin")),
                namesakeCandidates = listOf(MentionNamesakeCandidate(ComposerStructuredMentionAgentType, rose.id, rose.name, "Kakyoin")),
            )
        assertEquals("@Kakyoin", units["rose"]?.renderedText)
        assertTrue(composerCaretAfterMentionUnit("@rose", TextRange(5), units, setOf("rose"), null, null))
        assertFalse(composerCaretAfterMentionUnit("@rose", TextRange(5), units, setOf("rose"), null, activeTypedHandleStart = 0))
        assertEquals(0 until 5, composerMentionAtomicBackspaceRange("@rose", TextRange(5), units, setOf("rose"), null, null))
        assertNull(composerMentionAtomicBackspaceRange("@rose", TextRange(5), units, setOf("rose"), composingRange = TextRange(0, 5), activeTypedHandleStart = null))
    }

    @Test
    fun pickingSuggestionClearsTypedHandleSoBackspaceDeletesMentionAtomically() {
        val tracker = ComposerMentionEditTracker()
        val artin = ThreadSendMessageMention(type = ComposerStructuredMentionUserType, id = "u-artin", name = "artin")
        val units =
            buildComposerMentionUnits(
                selectedMentions = listOf(artin),
                candidates = listOf(candidate(artin, "artin")),
                namesakeCandidates = listOf(MentionNamesakeCandidate(ComposerStructuredMentionUserType, artin.id, artin.name, "artin")),
            )

        // 1. User types `@` -> activeTypedHandleStart is recorded at 0.
        tracker.onUserEdit("", "@", TextRange(1), null, emptyList(), setOf("artin"))
        assertEquals(0, tracker.activeTypedHandleStart)

        // 2. User picks `@artin` programmatically (inserting `@artin ` with caret at 7).
        tracker.clearActiveTypedHandle()
        tracker.onSelectionChanged("@artin ", TextRange(7))
        assertNull(tracker.activeTypedHandleStart)

        // 3. First Backspace removes trailing space (`@artin ` -> `@artin|`):
        // pill must stay drawable, `@` autocomplete must stay closed, and activeTypedHandleStart stays null.
        tracker.onUserEdit("@artin ", "@artin", TextRange(6), null, listOf(artin), setOf("artin"))
        assertNull(tracker.activeTypedHandleStart)
        assertTrue(
            composerCaretAfterMentionUnit(
                source = "@artin",
                selection = TextRange(6),
                mentionUnits = units,
                allHandles = setOf("artin"),
                composingRange = null,
                activeTypedHandleStart = tracker.activeTypedHandleStart,
            )
        )

        // 4. Second Backspace removes the entire `@artin` unit atomically.
        assertEquals(
            0 until 6,
            composerMentionAtomicBackspaceRange(
                source = "@artin",
                selection = TextRange(6),
                mentionUnits = units,
                allHandles = setOf("artin"),
                composingRange = null,
                activeTypedHandleStart = tracker.activeTypedHandleStart,
            ),
        )
    }

    @Test
    fun atomicBackspaceStateHandlesIosTwoStepTouchKeyboardAndGuardsCutAndReplace() {
        val artin = ThreadSendMessageMention(type = ComposerStructuredMentionUserType, id = "u-artin", name = "artin")
        val units =
            buildComposerMentionUnits(
                selectedMentions = listOf(artin),
                candidates = listOf(candidate(artin, "artin")),
                namesakeCandidates = listOf(MentionNamesakeCandidate(ComposerStructuredMentionUserType, artin.id, artin.name, "artin")),
            )
        val handles = setOf("artin")
        val state = ComposerMentionAtomicBackspaceState()

        // iOS BS1: trailing space removed in two steps (7-7 -> 6-7, then 6-7 -> 6-6); mention stays intact.
        assertNull(state.resolveExpansion("@artin ", "@artin ", TextRange(7), TextRange(6, 7), units, handles, null))
        assertNull(state.resolveExpansion("@artin ", "@artin", TextRange(6, 7), TextRange(6), units, handles, null))

        // iOS BS2: two-step select-then-delete (6-6 -> 5-6, then 5-6 -> 5-5) expands to remove `@artin` atomically.
        assertNull(state.resolveExpansion("@artin", "@artin", TextRange(6), TextRange(5, 6), units, handles, null))
        val expansion = state.resolveExpansion("@artin", "@arti", TextRange(5, 6), TextRange(5), units, handles, null)
        assertEquals(ComposerMentionAtomicBackspaceExpansion(deleteStart = 0, deleteEnd = 5), expansion)
        assertEquals("", "@arti".removeRange(expansion!!.deleteStart, expansion.deleteEnd))

        // Mid-sentence iOS two-step Backspace with reversed selection range (9-9 -> 9-8, then 9-8 -> 8-8).
        val midSource = "hi @artin world"
        val midAfterIme = "hi @arti world"
        assertNull(state.resolveExpansion(midSource, midSource, TextRange(9), TextRange(9, 8), units, handles, null))
        val midExpansion = state.resolveExpansion(midSource, midAfterIme, TextRange(9, 8), TextRange(8), units, handles, null)
        assertEquals(ComposerMentionAtomicBackspaceExpansion(deleteStart = 3, deleteEnd = 8), midExpansion)
        assertEquals("hi  world", midAfterIme.removeRange(midExpansion!!.deleteStart, midExpansion.deleteEnd))

        // Direct single-code-point tail delete (even if step 1 bypassed InputTransformation) still expands.
        val directState = ComposerMentionAtomicBackspaceState()
        assertEquals(
            ComposerMentionAtomicBackspaceExpansion(deleteStart = 0, deleteEnd = 5),
            directState.resolveExpansion("@artin", "@arti", TextRange(5, 6), TextRange(5), units, handles, null),
        )

        // Android single-step collapsed Backspace continues to expand.
        assertEquals(
            ComposerMentionAtomicBackspaceExpansion(deleteStart = 0, deleteEnd = 5),
            directState.resolveExpansion("@artin", "@arti", TextRange(6), TextRange(5), units, handles, null),
        )

        // Whole-mention Cut/Delete is already complete and must NOT expand further.
        assertNull(directState.resolveExpansion("@artin", "", TextRange(0, 6), TextRange(0), units, handles, null))

        // Manual multi-character partial selection Cut (`in` -> 4..6) without step 1 must NOT expand.
        assertNull(directState.resolveExpansion("@artin", "@art", TextRange(4, 6), TextRange(4), units, handles, null))

        // Replacing a selected tail char (`n` -> `x`) is not a deletion and must NOT expand.
        assertNull(directState.resolveExpansion("@artin", "@artix", TextRange(5, 6), TextRange(6), units, handles, null))

        // Active typed handle (user typed `@artin` without picking) deletes 1 char normally.
        assertNull(directState.resolveExpansion("@artin", "@arti", TextRange(5, 6), TextRange(5), units, handles, activeTypedHandleStart = 0))

        // Stale step-1 pending selection is cleared by an intervening cursor move.
        assertNull(state.resolveExpansion("@artin", "@artin", TextRange(6), TextRange(4, 6), units, handles, null))
        assertNull(state.resolveExpansion("@artin", "@artin", TextRange(4, 6), TextRange(4, 6), units, handles, null))
        assertNull(state.resolveExpansion("@artin", "@art", TextRange(4, 6), TextRange(4), units, handles, null))
    }

    @Test
    fun liveMarkdownRenderPlanDrawsMentionUnitsWithNamesakeHandleWhenEnabled() {
        val theme =
            LiveMarkdownEditorTheme(
                inkColor = Color.Black,
                linkColor = Color.Blue,
                inlineCodeBackground = Color.LightGray,
                codeBlockBackground = Color.LightGray,
                quoteTextColor = Color.Gray,
                listMarkerColor = Color.Gray,
                syntaxDimColor = Color.DarkGray,
                mentionColor = Color.Black,
                mentionUnitBackground = Color(0x22000000),
                monoFontFamily = FontFamily.Monospace,
                bodyFontSizeSp = 16f,
            )
        val units =
            mapOf(
                "rose" to ComposerMentionUnit(ComposerStructuredMentionAgentType, "a-rose", "rose", "@Kakyoin", null),
                "lin-design" to ComposerMentionUnit(ComposerStructuredMentionUserType, "u-lin", "lin-design", "@小林", "lin-design"),
            )
        val source = "hi @rose and @lin-design!"
        val planOn =
            buildLiveMarkdownRenderPlan(
                source = source,
                spans = threadComposerLiveMarkdownSpans(source),
                selection = TextRange(source.length),
                focused = true,
                mentionRanges = emptyList(),
                composingRange = null,
                theme = theme,
                mentionUnits = units,
                allMentionHandles = units.keys,
            )
        val renderedOn = planOn.applyToString(source)
        assertEquals("hi @Kakyoin and @小林 lin-design!", renderedOn)
        assertEquals(
            listOf(TextRange(3, 11), TextRange(16, 30)),
            planOn.mentionUnitRanges,
        )
        assertEquals("@Kakyoin", renderedOn.substring(planOn.mentionUnitRanges[0].start, planOn.mentionUnitRanges[0].end))
        assertEquals("@小林 lin-design", renderedOn.substring(planOn.mentionUnitRanges[1].start, planOn.mentionUnitRanges[1].end))
        val chipSpans =
            planOn.spanStyles.filter {
                it.style.fontWeight == FontWeight.Bold &&
                    it.style.color == theme.mentionColor &&
                    it.style.background == Color.Unspecified
            }
        assertEquals(2, chipSpans.size)
        assertTrue(
            planOn.spanStyles.none { it.style.background == theme.mentionUnitBackground },
            "Mention chip SpanStyle must not draw square background once rounded pill drawing is active",
        )
        val handleSpans =
            planOn.spanStyles.filter {
                it.style.fontFamily == FontFamily.Monospace &&
                    it.style.fontWeight == FontWeight.Normal &&
                    it.style.fontSize.value == 16f * MentionNamesakeHandleFontScale &&
                    it.style.color == Color.Black.copy(alpha = MentionNamesakeHandleAlpha)
            }
        assertEquals(1, handleSpans.size)

        // Hidden markdown syntax ahead of a mention shifts mentionUnitRanges into exact output coordinates.
        val mdSource = "**hi** @rose!"
        val mdPlan =
            buildLiveMarkdownRenderPlan(
                source = mdSource,
                spans = threadComposerLiveMarkdownSpans(mdSource),
                selection = TextRange(mdSource.length),
                focused = true,
                mentionRanges = emptyList(),
                composingRange = null,
                theme = theme,
                mentionUnits = units,
                allMentionHandles = units.keys,
            )
        val mdRendered = mdPlan.applyToString(mdSource)
        assertEquals("hi @Kakyoin!", mdRendered)
        assertEquals(listOf(TextRange(3, 11)), mdPlan.mentionUnitRanges)
        assertEquals("@Kakyoin", mdRendered.substring(mdPlan.mentionUnitRanges[0].start, mdPlan.mentionUnitRanges[0].end))

        // Composing range touching `@lin-design` leaves it unreplaced while keeping earlier `@rose` intact.
        val planComposing =
            buildLiveMarkdownRenderPlan(
                source = source,
                spans = threadComposerLiveMarkdownSpans(source),
                selection = TextRange(source.length),
                focused = true,
                mentionRanges = emptyList(),
                composingRange = TextRange(13, 24),
                theme = theme,
                mentionUnits = units,
                allMentionHandles = units.keys,
            )
        assertEquals("hi @Kakyoin and @lin-design!", planComposing.applyToString(source))
        assertEquals(listOf(TextRange(3, 11)), planComposing.mentionUnitRanges)
    }

    private class FakeMentionLayoutMetrics(
        private val lines: List<String>,
        private val charWidth: Float,
        private val lineHeight: Float,
        private val rtlLineWidth: Float? = null,
        private val reversedCharBounds: Boolean = false,
        private val degenerateCharBoxes: Boolean = false,
        override val layoutWidth: Float = rtlLineWidth ?: ((lines.maxOfOrNull { it.length } ?: 0) * charWidth),
    ) : ComposerMentionTextLayoutMetrics {
        private val fullText: String = lines.joinToString(separator = "")
        private val lineStarts: IntArray =
            IntArray(lines.size).also { starts ->
                var pos = 0
                for (i in lines.indices) {
                    starts[i] = pos
                    pos += lines[i].length
                }
            }

        override val text: CharSequence
            get() = fullText

        override val lineCount: Int
            get() = lines.size

        override fun lineForOffset(offset: Int): Int {
            for (i in lines.indices) {
                val start = lineStarts[i]
                val end = start + lines[i].length
                if (offset < end || i == lines.lastIndex) return i
            }
            return 0
        }

        override fun lineStart(lineIndex: Int): Int = lineStarts[lineIndex]

        override fun lineVisibleEnd(lineIndex: Int): Int {
            val line = lines[lineIndex]
            var visible = line.length
            while (visible > 0 && line[visible - 1].isWhitespace()) visible -= 1
            return lineStarts[lineIndex] + visible
        }

        override fun lineTop(lineIndex: Int): Float = lineIndex * lineHeight

        override fun lineBottom(lineIndex: Int): Float = (lineIndex + 1) * lineHeight

        private fun rawLeft(offset: Int): Float {
            if (degenerateCharBoxes) return 0f
            val line = lineForOffset(offset)
            val col = offset - lineStarts[line]
            val rtl = rtlLineWidth
            return if (rtl != null) rtl - (col + 1) * charWidth else col * charWidth
        }

        private fun rawRight(offset: Int): Float {
            if (degenerateCharBoxes) return 0f
            val line = lineForOffset(offset)
            val col = offset - lineStarts[line]
            val rtl = rtlLineWidth
            return if (rtl != null) rtl - col * charWidth else (col + 1) * charWidth
        }

        override fun charLeft(offset: Int): Float = if (reversedCharBounds) rawRight(offset) else rawLeft(offset)

        override fun charRight(offset: Int): Float = if (reversedCharBounds) rawLeft(offset) else rawRight(offset)

        override fun horizontalPosition(offset: Int, usePrimaryDirection: Boolean): Float {
            val line = lineForOffset(offset.coerceAtMost((fullText.length - 1).coerceAtLeast(0)))
            val col = offset - lineStarts[line]
            val rtl = rtlLineWidth
            return if (rtl != null) rtl - col * charWidth else col * charWidth
        }
    }

    @Test
    fun mentionPillRectsComputeSingleLineClampedEdgesAndMultiLineWrappedSegments() {
        // 1. Single-line mid-text mention: subtle horizontal outset + vertical inset inside [lineTop, lineBottom].
        val midText = "hi @Kakyoin ok"
        val midMetrics = FakeMentionLayoutMetrics(lines = listOf(midText), charWidth = 10f, lineHeight = 24f, layoutWidth = 200f)
        val midRects =
            computeComposerMentionPillRects(
                snapshot = ComposerRenderedMentionSnapshot(renderedText = midText, ranges = listOf(TextRange(3, 11))),
                metrics = midMetrics,
                horizontalOutsetPx = 1.5f,
                verticalInsetPx = 1f,
                viewportWidth = 200f,
                viewportHeight = 96f,
            )
        assertEquals(
            listOf(ComposerMentionPillRect(lineIndex = 0, left = 28.5f, top = 1f, right = 111.5f, bottom = 23f)),
            midRects,
        )

        // 2. Mention flush with line start (x = 0) and viewport right edge clamps cleanly to [0f, viewportWidth]
        // so rounded corners are never sliced off by clipRect.
        val edgeText = "@Kakyoin"
        val edgeMetrics = FakeMentionLayoutMetrics(lines = listOf(edgeText), charWidth = 10f, lineHeight = 24f, layoutWidth = 80f)
        val edgeRects =
            computeComposerMentionPillRects(
                snapshot = ComposerRenderedMentionSnapshot(renderedText = edgeText, ranges = listOf(TextRange(0, 8))),
                metrics = edgeMetrics,
                horizontalOutsetPx = 2f,
                verticalInsetPx = 1f,
                viewportWidth = 80f,
                viewportHeight = 48f,
            )
        assertEquals(
            listOf(ComposerMentionPillRect(lineIndex = 0, left = 0f, top = 1f, right = 80f, bottom = 23f)),
            edgeRects,
        )

        // 3. Multi-line wrapped mention (`box-decoration-clone`): each wrapped line gets its own rounded rect,
        // trailing space on line 0 is excluded, and vertical inset leaves a clean gap between line 0 and line 1.
        // Line 0: "hi @Long " (0..9, visibleEnd 8 -> "@Long" is 3..8 -> [30, 80])
        // Line 1: "Name ok"   (9..16 -> "Name" is 9..13 -> [0, 40])
        val wrappedLines = listOf("hi @Long ", "Name ok")
        val wrappedText = wrappedLines.joinToString("")
        val wrappedMetrics = FakeMentionLayoutMetrics(lines = wrappedLines, charWidth = 10f, lineHeight = 24f, layoutWidth = 120f)
        val wrappedRects =
            computeComposerMentionPillRects(
                snapshot = ComposerRenderedMentionSnapshot(renderedText = wrappedText, ranges = listOf(TextRange(3, 13))),
                metrics = wrappedMetrics,
                horizontalOutsetPx = 1.5f,
                verticalInsetPx = 1f,
                viewportWidth = 120f,
                viewportHeight = 96f,
            )
        assertEquals(
            listOf(
                ComposerMentionPillRect(lineIndex = 0, left = 28.5f, top = 1f, right = 81.5f, bottom = 23f),
                ComposerMentionPillRect(lineIndex = 1, left = 0f, top = 25f, right = 41.5f, bottom = 47f),
            ),
            wrappedRects,
        )
        assertTrue(wrappedRects[0].bottom < wrappedRects[1].top, "Adjacent wrapped pill rects must not collide vertically")
    }

    @Test
    fun mentionPillRectsHandleRtlReversedBoundsFallbackAndScrollViewportTranslation() {
        // 1. RTL + reversed left/right char bounds normalize cleanly to [minLeft, maxRight].
        val rtlText = "@مرحبا"
        val rtlMetrics =
            FakeMentionLayoutMetrics(
                lines = listOf(rtlText),
                charWidth = 10f,
                lineHeight = 24f,
                rtlLineWidth = 100f,
                reversedCharBounds = true,
            )
        val rtlRects =
            computeComposerMentionPillRects(
                snapshot = ComposerRenderedMentionSnapshot(renderedText = rtlText, ranges = listOf(TextRange(0, 6))),
                metrics = rtlMetrics,
                horizontalOutsetPx = 1.5f,
                verticalInsetPx = 1f,
                viewportWidth = 100f,
                viewportHeight = 48f,
            )
        assertEquals(
            listOf(ComposerMentionPillRect(lineIndex = 0, left = 38.5f, top = 1f, right = 100f, bottom = 23f)),
            rtlRects,
        )

        // 2. Degenerate zero-width glyph boxes fall back safely to horizontalPosition.
        val fallbackMetrics =
            FakeMentionLayoutMetrics(
                lines = listOf("@rose"),
                charWidth = 10f,
                lineHeight = 22f,
                degenerateCharBoxes = true,
                layoutWidth = 100f,
            )
        val fallbackRects =
            computeComposerMentionPillRects(
                snapshot = ComposerRenderedMentionSnapshot(renderedText = "@rose", ranges = listOf(TextRange(0, 5))),
                metrics = fallbackMetrics,
                horizontalOutsetPx = 1.5f,
                verticalInsetPx = 1f,
                viewportWidth = 100f,
                viewportHeight = 44f,
            )
        assertEquals(
            listOf(ComposerMentionPillRect(lineIndex = 0, left = 0f, top = 1f, right = 51.5f, bottom = 21f)),
            fallbackRects,
        )

        // 3. Multiline vertical scroll translation & viewport culling:
        // 4 lines of 24px each (total 96px) inside a 48px viewport scrolled down by 30px.
        // Line 0 (top 1..23 -> -29..-7) is culled above viewport.
        // Line 1 (top 25..47 -> -5..17) is partially visible (kept for clipRect).
        // Line 2 (top 49..71 -> 19..41) is fully visible.
        // Line 3 (top 73..95 -> 43..65) is partially visible at bottom (kept for clipRect).
        val scrollLines = listOf("@a0\n", "@a1\n", "@a2\n", "@a3")
        val scrollText = scrollLines.joinToString("")
        val scrollMetrics = FakeMentionLayoutMetrics(lines = scrollLines, charWidth = 10f, lineHeight = 24f, layoutWidth = 100f)
        val scrollOffset =
            computeComposerMentionScrollOffset(
                scrollValuePx = 30f,
                singleLine = false,
                isRtl = false,
                viewportWidth = 100f,
                layoutWidth = 100f,
            )
        assertEquals(Offset(0f, -30f), scrollOffset)
        val scrolledRects =
            computeComposerMentionPillRects(
                snapshot =
                    ComposerRenderedMentionSnapshot(
                        renderedText = scrollText,
                        ranges = listOf(TextRange(0, 3), TextRange(4, 7), TextRange(8, 11), TextRange(12, 15)),
                    ),
                metrics = scrollMetrics,
                horizontalOutsetPx = 1.5f,
                verticalInsetPx = 1f,
                viewportWidth = 100f,
                viewportHeight = 48f,
                scrollOffsetX = scrollOffset.x,
                scrollOffsetY = scrollOffset.y,
                singleLine = false,
            )
        assertEquals(
            listOf(
                ComposerMentionPillRect(lineIndex = 1, left = 0f, top = -5f, right = 31.5f, bottom = 17f),
                ComposerMentionPillRect(lineIndex = 2, left = 0f, top = 19f, right = 31.5f, bottom = 41f),
                ComposerMentionPillRect(lineIndex = 3, left = 0f, top = 43f, right = 31.5f, bottom = 65f),
            ),
            scrolledRects,
        )

        // 4. Single-line horizontal scroll offset (LTR and RTL).
        assertEquals(
            Offset(-25f, 0f),
            computeComposerMentionScrollOffset(
                scrollValuePx = 25f,
                singleLine = true,
                isRtl = false,
                viewportWidth = 100f,
                layoutWidth = 160f,
            ),
        )
        assertEquals(
            Offset(-35f, 0f),
            computeComposerMentionScrollOffset(
                scrollValuePx = 25f,
                singleLine = true,
                isRtl = true,
                viewportWidth = 100f,
                layoutWidth = 160f,
            ),
        )
    }

    @Test
    fun mentionPillRectsGuardStaleLayoutsOutOfBoundsRangesAndDegenerateLinesSafely() {
        val text = "hi @Kakyoin"
        val metrics = FakeMentionLayoutMetrics(lines = listOf(text), charWidth = 10f, lineHeight = 24f, layoutWidth = 150f)

        // Stale TextLayoutResult with shorter or longer text returns emptyList with zero exceptions.
        assertTrue(
            computeComposerMentionPillRects(
                snapshot = ComposerRenderedMentionSnapshot(renderedText = "hi @Kakyoin extra", ranges = listOf(TextRange(3, 17))),
                metrics = metrics,
                horizontalOutsetPx = 1.5f,
                verticalInsetPx = 1f,
                viewportWidth = 150f,
                viewportHeight = 48f,
            ).isEmpty(),
        )
        // Same length but diverged content (e.g. rapid replacement before layout catches up) returns emptyList.
        assertTrue(
            computeComposerMentionPillRects(
                snapshot = ComposerRenderedMentionSnapshot(renderedText = "hi @Different", ranges = listOf(TextRange(3, 13))),
                metrics = FakeMentionLayoutMetrics(lines = listOf("hi @Kakyoin!!"), charWidth = 10f, lineHeight = 24f),
                horizontalOutsetPx = 1.5f,
                verticalInsetPx = 1f,
                viewportWidth = 150f,
                viewportHeight = 48f,
            ).isEmpty(),
        )
        // Empty layout returns emptyList.
        assertTrue(
            computeComposerMentionPillRects(
                snapshot = ComposerRenderedMentionSnapshot(renderedText = text, ranges = listOf(TextRange(3, 11))),
                metrics = FakeMentionLayoutMetrics(lines = emptyList(), charWidth = 10f, lineHeight = 24f),
                horizontalOutsetPx = 1.5f,
                verticalInsetPx = 1f,
                viewportWidth = 150f,
                viewportHeight = 48f,
            ).isEmpty(),
        )
        // Out-of-bounds & empty ranges are skipped without throwing while valid & reversed ranges still compute.
        val guardedRects =
            computeComposerMentionPillRects(
                snapshot =
                    ComposerRenderedMentionSnapshot(
                        renderedText = text,
                        ranges = listOf(TextRange(50, 60), TextRange(3, 3), TextRange(5, 99), TextRange(11, 3)),
                    ),
                metrics = metrics,
                horizontalOutsetPx = 1.5f,
                verticalInsetPx = 1f,
                viewportWidth = 150f,
                viewportHeight = 48f,
            )
        assertEquals(
            listOf(ComposerMentionPillRect(lineIndex = 0, left = 28.5f, top = 1f, right = 111.5f, bottom = 23f)),
            guardedRects,
        )
        // Short line height clamps vertical inset so pill height stays positive.
        val tightMetrics = FakeMentionLayoutMetrics(lines = listOf("@a"), charWidth = 10f, lineHeight = 2f, layoutWidth = 40f)
        val tightRects =
            computeComposerMentionPillRects(
                snapshot = ComposerRenderedMentionSnapshot(renderedText = "@a", ranges = listOf(TextRange(0, 2))),
                metrics = tightMetrics,
                horizontalOutsetPx = 1.5f,
                verticalInsetPx = 4f,
                viewportWidth = 40f,
                viewportHeight = 20f,
            )
        assertEquals(
            listOf(ComposerMentionPillRect(lineIndex = 0, left = 0f, top = 0.5f, right = 21.5f, bottom = 1.5f)),
            tightRects,
        )
    }

    @Test
    fun rawCopyMappingRestoresRawHandleForFullMentionAndMultiMentionProseSelections() {
        val bystander = ThreadSendMessageMention(ComposerStructuredMentionUserType, "u-r173", "innout-r173")
        val linDesign = ThreadSendMessageMention(ComposerStructuredMentionUserType, "u-lin-d", "lin-design")
        val linOps = ThreadSendMessageMention(ComposerStructuredMentionAgentType, "a-lin-o", "lin-ops")
        val units =
            buildComposerMentionUnits(
                selectedMentions = listOf(bystander, linDesign),
                candidates = listOf(candidate(bystander, "QA Bystander r173"), candidate(linDesign, "小林")),
                namesakeCandidates =
                    listOf(
                        MentionNamesakeCandidate(ComposerStructuredMentionUserType, bystander.id, bystander.name, "QA Bystander r173"),
                        MentionNamesakeCandidate(ComposerStructuredMentionUserType, linDesign.id, linDesign.name, "小林"),
                        MentionNamesakeCandidate(ComposerStructuredMentionAgentType, linOps.id, linOps.name, "小林"),
                    ),
            )
        val raw = "hi @innout-r173 and @lin-design ok"
        val places = composerMentionPlaces(raw, units.keys, units.keys)
        val replacements = places.map { p -> ComposerCopyReplacement(p.from, p.to, units.getValue(p.name).renderedText) }

        // 1. Full single mention selection where nickname != handle (with spaces).
        val singleMention = computeComposerRawCopyMapping(raw, TextRange(3, 15), replacements)
        assertEquals(
            ComposerRawCopyMapping(expectedVisualText = "@QA Bystander r173", rawText = "@innout-r173"),
            singleMention,
        )

        // 2. Multi-mention + surrounding prose + namesake disambiguation (`@小林 lin-design`).
        val fullMessage = computeComposerRawCopyMapping(raw, TextRange(0, raw.length), replacements)
        assertEquals(
            ComposerRawCopyMapping(
                expectedVisualText = "hi @QA Bystander r173 and @小林 lin-design ok",
                rawText = raw,
            ),
            fullMessage,
        )
        val partialProse = computeComposerRawCopyMapping(raw, TextRange(1, 32), replacements)
        assertEquals(
            ComposerRawCopyMapping(
                expectedVisualText = "i @QA Bystander r173 and @小林 lin-design ",
                rawText = "i @innout-r173 and @lin-design ",
            ),
            partialProse,
        )

        // 3. Reversed selection (start > end) behaves identically.
        val reversed = computeComposerRawCopyMapping(raw, TextRange(31, 3), replacements)
        assertEquals(
            ComposerRawCopyMapping(
                expectedVisualText = "@QA Bystander r173 and @小林 lin-design",
                rawText = "@innout-r173 and @lin-design",
            ),
            reversed,
        )

        // 4. Emoji (surrogate-pair) nickname + adjacent mentions.
        val emojiRaw = "@alice-star@bob"
        val emojiReplacements =
            listOf(
                ComposerCopyReplacement(0, 11, "@🌟 Alice 🎉"),
                ComposerCopyReplacement(11, 15, "@Bob Builder"),
            )
        assertEquals(
            ComposerRawCopyMapping(expectedVisualText = "@🌟 Alice 🎉@Bob Builder", rawText = "@alice-star@bob"),
            computeComposerRawCopyMapping(emojiRaw, TextRange(0, emojiRaw.length), emojiReplacements),
        )
        assertEquals(
            ComposerRawCopyMapping(expectedVisualText = "@🌟 Alice 🎉", rawText = "@alice-star"),
            computeComposerRawCopyMapping(emojiRaw, TextRange(0, 11), emojiReplacements),
        )
        assertEquals(
            ComposerRawCopyMapping(expectedVisualText = "@Bob Builder", rawText = "@bob"),
            computeComposerRawCopyMapping(emojiRaw, TextRange(11, 15), emojiReplacements),
        )
    }

    @Test
    fun rawCopyMappingHandlesPartialMentionPlainTextEqualNicknameAndBoundsSafely() {
        val raw = "hi @innout-r173 ok"
        val replacements = listOf(ComposerCopyReplacement(3, 15, "@QA Bystander r173"))

        // Plain text strictly outside mentions -> null (unchanged).
        assertNull(computeComposerRawCopyMapping(raw, TextRange(0, 3), replacements))
        assertNull(computeComposerRawCopyMapping(raw, TextRange(15, 18), replacements))

        // Collapsed selection -> null.
        assertNull(computeComposerRawCopyMapping(raw, TextRange(3, 3), replacements))

        // Partial selection strictly inside a mention expands safely to enclosing mention unit
        // matching Compose's TransformedTextFieldState.mapToTransformed endpoint expansion.
        assertEquals(
            ComposerRawCopyMapping(expectedVisualText = "@QA Bystander r173", rawText = "@innout-r173"),
            computeComposerRawCopyMapping(raw, TextRange(5, 10), replacements),
        )
        // Selection straddling left or right mention boundary expands cleanly without tearing `@handle`.
        assertEquals(
            ComposerRawCopyMapping(expectedVisualText = "hi @QA Bystander r173", rawText = "hi @innout-r173"),
            computeComposerRawCopyMapping(raw, TextRange(0, 8), replacements),
        )
        assertEquals(
            ComposerRawCopyMapping(expectedVisualText = "@QA Bystander r173 ok", rawText = "@innout-r173 ok"),
            computeComposerRawCopyMapping(raw, TextRange(8, 18), replacements),
        )

        // Out-of-bounds selection end or replacement never throws.
        assertEquals(
            ComposerRawCopyMapping(expectedVisualText = "hi @QA Bystander r173 ok", rawText = raw),
            computeComposerRawCopyMapping(raw, TextRange(0, 999), replacements),
        )
        assertNull(computeComposerRawCopyMapping(raw, TextRange(0, 5), listOf(ComposerCopyReplacement(20, 30, "@x"))))

        // Straddling the second mention while enclosing the first emits candidates for both
        // WedgeAffinity.End (including the second mention) and WedgeAffinity.Start (excluding it).
        val multiRaw = "hi @innout-r173 and @lin-design ok"
        val multiReplacements =
            listOf(
                ComposerCopyReplacement(3, 15, "@QA Bystander r173"),
                ComposerCopyReplacement(20, 31, "@小林 lin-design"),
            )
        assertEquals(
            listOf(
                ComposerRawCopyMapping(
                    expectedVisualText = "hi @QA Bystander r173 and @小林 lin-design",
                    rawText = "hi @innout-r173 and @lin-design",
                ),
                ComposerRawCopyMapping(
                    expectedVisualText = "hi @QA Bystander r173 and ",
                    rawText = "hi @innout-r173 and ",
                ),
            ),
            computeComposerRawCopyMappings(multiRaw, TextRange(0, 25), multiReplacements),
        )

        // When nickname == handle (visual == raw), no rewrite is needed.
        val sameReplacements = listOf(ComposerCopyReplacement(0, 6, "@artin"))
        assertNull(computeComposerRawCopyMapping("@artin ok", TextRange(0, 6), sameReplacements))

        // No replacements (e.g. mention_nicknames_v0 OFF) -> null.
        assertNull(computeComposerRawCopyMapping(raw, TextRange(0, raw.length), emptyList()))
    }

    @Test
    fun rawCopySelectionTrackerPreservesMappingAcrossCutAndToolbarCopyAndClearsStaleState() {
        val tracker = ComposerRawCopySelectionTracker()
        val raw = "hi @innout-r173 ok @QA Bystander r173"
        val replacements = listOf(ComposerCopyReplacement(3, 15, "@QA Bystander r173"))

        // 1. Keyboard Copy (selection stays non-collapsed): repeated copies both resolve to raw `@handle`.
        tracker.onOutputTransform(raw, TextRange(3, 15), replacements)
        assertEquals("@innout-r173", tracker.resolveCopiedPlainText("@QA Bystander r173", selectionCollapsed = false))
        assertEquals("@innout-r173", tracker.resolveCopiedPlainText("@QA Bystander r173", selectionCollapsed = false))

        // 2. Non-matching clipboard text (e.g. partial substring) passes through untouched.
        assertEquals("Bystander", tracker.resolveCopiedPlainText("Bystander", selectionCollapsed = false))

        // 3. Cut / toolbar Copy: selection collapses and text may delete before setClipEntry runs.
        // An intervening collapsed OutputTransformation pass on the post-cut text must NOT erase the mapping.
        tracker.onOutputTransform("hi  ok @QA Bystander r173", TextRange(3, 3), emptyList())
        assertEquals("@innout-r173", tracker.resolveCopiedPlainText("@QA Bystander r173", selectionCollapsed = true))
        // Once consumed on a collapsed selection, mapping is cleared.
        assertEquals("@QA Bystander r173", tracker.resolveCopiedPlainText("@QA Bystander r173", selectionCollapsed = true))

        // 4. Selecting literal plain text `@QA Bystander r173` elsewhere in the draft after selecting the pill
        // clears the stale mention mapping so the plain text is copied verbatim.
        tracker.onOutputTransform(raw, TextRange(3, 15), replacements)
        tracker.onOutputTransform(raw, TextRange(19, 37), replacements)
        assertEquals("@QA Bystander r173", tracker.resolveCopiedPlainText("@QA Bystander r173", selectionCollapsed = true))

        // 5. Cut + paste round-trip with ComposerMentionEditTracker restores the exact picked mention.
        val editTracker = ComposerMentionEditTracker()
        val bystander = ThreadSendMessageMention(ComposerStructuredMentionUserType, "u-r173", "innout-r173")
        val allHandles = setOf("innout-r173")
        tracker.onOutputTransform("hi @innout-r173 ok", TextRange(3, 15), replacements)
        editTracker.onUserEdit("hi @innout-r173 ok", "hi  ok", TextRange(3), null, listOf(bystander), allHandles)
        val copied = tracker.resolveCopiedPlainText("@QA Bystander r173", selectionCollapsed = true)
        assertEquals("@innout-r173", copied)
        val restored = editTracker.onUserEdit("hi  ok", "hi $copied ok", TextRange(3 + copied.length), null, emptyList(), allHandles)
        assertNotNull(restored)
        assertEquals(listOf(bystander), restored.mentions)
    }

    @Test
    fun activeImeCompositionRightAfterMentionPreservesUnitAndAvoidsShadowing() {
        val bystander = ThreadSendMessageMention(ComposerStructuredMentionUserType, "u-r173", "innout-r173")
        val units = buildComposerMentionUnits(listOf(bystander), listOf(candidate(bystander, "QA Bystander r173")), emptyList())
        val allHandles = setOf("innout-r173", "innout-r173n", "innout-r173ni")

        // Inline Pinyin preedit immediately after deleting trailing space: `@innout-r173` + composing `n` / `ni hao`.
        val singleLetterPlaces =
            composerMentionPlaces(
                source = "@innout-r173n",
                names = setOf("innout-r173", "innout-r173n"),
                allHandles = allHandles,
                composingRange = TextRange(12, 13),
            )
        // Uncommitted preedit `n` preserves `@innout-r173` and does not emit or shadow with `@innout-r173n`.
        assertEquals(listOf("innout-r173" to (0 to 12)), singleLetterPlaces.map { it.name to (it.from to it.to) })

        val spacedPinyinPlaces =
            composerMentionPlaces(
                source = "@innout-r173ni hao",
                names = units.keys,
                allHandles = allHandles,
                composingRange = TextRange(12, 18),
            )
        assertEquals(listOf(0 to 12), spacedPinyinPlaces.map { it.from to it.to })

        val drawableDuringComposing =
            composerDrawableMentionOccurrences(
                source = "@innout-r173ni hao",
                mentionUnits = units,
                allHandles = allHandles,
                selection = TextRange(18),
                composingRange = TextRange(12, 18),
                activeTypedHandleStart = null,
            )
        assertEquals(1, drawableDuringComposing.size)
        assertEquals("@QA Bystander r173", drawableDuringComposing.single().second.renderedText)

        // Composing inside the mention span itself (e.g. Android Gboard word-recomposition) preserves
        // the underlying mention place in data model while suspending visual pill drawing safely.
        assertEquals(
            listOf(0 to 12),
            composerMentionPlaces(
                source = "@innout-r173",
                names = units.keys,
                allHandles = allHandles,
                composingRange = TextRange(1, 12),
            ).map { it.from to it.to },
        )
        val overlappingComposing =
            composerDrawableMentionOccurrences(
                source = "@innout-r173",
                mentionUnits = units,
                allHandles = allHandles,
                selection = TextRange(12),
                composingRange = TextRange(6, 12),
                activeTypedHandleStart = null,
            )
        assertEquals(emptyList(), overlappingComposing)

        // Committing CJK (`你好`) keeps the mention; committing raw Latin (`ni`) drops it.
        assertEquals(
            listOf(0 to 12),
            composerMentionPlaces("@innout-r173你好", units.keys, allHandles, composingRange = null).map { it.from to it.to },
        )
        assertEquals(
            emptyList(),
            composerMentionPlaces("@innout-r173ni", units.keys, allHandles, composingRange = null),
        )

        // Edit tracker preserves the mention across the entire Pinyin composing lifecycle, and if raw
        // Latin is committed without changing text, onCompositionEnded records the loss so Backspace restores it.
        val tracker = ComposerMentionEditTracker()
        assertNull(
            tracker.onUserEdit(
                previousText = "@innout-r173",
                nextText = "@innout-r173n",
                nextSelection = TextRange(13),
                nextComposition = TextRange(12, 13),
                previousMentions = listOf(bystander),
                allHandles = allHandles,
                previousComposition = null,
            )
        )
        assertNull(
            tracker.onUserEdit(
                previousText = "@innout-r173n",
                nextText = "@innout-r173ni hao",
                nextSelection = TextRange(18),
                nextComposition = TextRange(12, 18),
                previousMentions = listOf(bystander),
                allHandles = allHandles,
                previousComposition = TextRange(12, 13),
            )
        )
        assertNull(
            tracker.onUserEdit(
                previousText = "@innout-r173ni hao",
                nextText = "@innout-r173你好",
                nextSelection = TextRange(14),
                nextComposition = null,
                previousMentions = listOf(bystander),
                allHandles = allHandles,
                previousComposition = TextRange(12, 18),
            )
        )

        // Composition ending without text change on raw Latin `@innout-r173ni` records loss for Backspace restore.
        val latinTracker = ComposerMentionEditTracker()
        assertNull(
            latinTracker.onUserEdit(
                previousText = "@innout-r173",
                nextText = "@innout-r173ni",
                nextSelection = TextRange(14),
                nextComposition = TextRange(12, 14),
                previousMentions = listOf(bystander),
                allHandles = allHandles,
                previousComposition = null,
            )
        )
        latinTracker.onCompositionEnded(
            text = "@innout-r173ni",
            selection = TextRange(14),
            previousMentions = listOf(bystander),
            allHandles = allHandles,
            previousComposition = TextRange(12, 14),
        )
        val restoredAfterBackspace =
            latinTracker.onUserEdit(
                previousText = "@innout-r173ni",
                nextText = "@innout-r173",
                nextSelection = TextRange(12),
                nextComposition = null,
                previousMentions = emptyList(),
                allHandles = allHandles,
                previousComposition = null,
            )
        assertNotNull(restoredAfterBackspace)
        assertEquals(listOf(bystander), restoredAfterBackspace.mentions)
    }

    @Test
    fun suggestionTriggerOwnedByMentionUnitSuppressesCjkAndComposingAutocomplete() {
        val bystander = ThreadSendMessageMention(ComposerStructuredMentionUserType, "u-r173", "innout-r173")
        val units = buildComposerMentionUnits(listOf(bystander), listOf(candidate(bystander, "QA Bystander r173")), emptyList())
        val allHandles = setOf("innout-r173", "alice")

        fun isSuppressed(text: String, caret: Int, composing: TextRange? = null): Boolean {
            val trigger =
                threadComposerSuggestionTrigger(
                    text = text,
                    cursor = caret,
                    suggestionsEnabled = true,
                    selectionEnd = caret,
                    composition = composing,
                )
            return composerSuggestionTriggerOwnedByMentionUnit(
                source = text,
                selection = TextRange(caret),
                trigger = trigger,
                mentionUnits = units,
                allHandles = allHandles,
                composingRange = composing,
                activeTypedHandleStart = null,
            )
        }

        // Right after mention, after CJK suffix, and during Pinyin preedit: `@` belongs to the pill.
        assertTrue(isSuppressed("@innout-r173", caret = 12))
        assertTrue(isSuppressed("@innout-r173你好", caret = 14))
        assertTrue(isSuppressed("@innout-r173n", caret = 13, composing = TextRange(12, 13)))
        assertTrue(isSuppressed("@innout-r173ni hao", caret = 18, composing = TextRange(12, 18)))

        // A new `@ali` trigger after `@innout-r173你好 ` is NOT owned by the earlier pill.
        val nextMentionText = "@innout-r173你好 @ali"
        val nextTrigger =
            threadComposerSuggestionTrigger(
                text = nextMentionText,
                cursor = nextMentionText.length,
                suggestionsEnabled = true,
                selectionEnd = nextMentionText.length,
                composition = null,
            )
        assertTrue(nextTrigger is RaftComposerSuggestionTrigger.MemberTrigger)
        assertFalse(isSuppressed(nextMentionText, caret = nextMentionText.length))

        // Finalized raw Latin glued onto the handle breaks the mention, so autocomplete is no longer suppressed.
        assertFalse(isSuppressed("@innout-r173abc", caret = 15, composing = null))
    }

    @Test
    fun optimisticMentionUnitsLiveComposingAndImmVisualSelectionSyncPreventCursorDrift() {
        val bystander = ThreadSendMessageMention(ComposerStructuredMentionUserType, "u-r173", "innout-r173")
        val unit =
            buildComposerMentionUnits(listOf(bystander), listOf(candidate(bystander, "QA Bystander r173")), emptyList())
                .getValue("innout-r173")
        val humanAliceUnit =
            buildComposerMentionUnits(listOf(alice), listOf(candidate(alice, "Alice Human")), emptyList())
                .getValue("alice")
        val agentAliceUnit =
            buildComposerMentionUnits(listOf(aliceAgent), listOf(candidate(aliceAgent, "Alice Bot")), emptyList())
                .getValue("alice")
        val style =
            ComposerMentionUnitStyle(
                textColor = Color.Black,
                chipBackground = Color.LightGray,
                monoFontFamily = FontFamily.Monospace,
                bodyFontSizeSp = 15f,
            )
        var liveComp: TextRange? = TextRange(12, 14)
        val controller = ThreadComposerMentionNicknamesController(style, composingRangeProvider = { liveComp })
        controller.enabled = true
        controller.allHandles = setOf("innout-r173", "alice")

        // Live composingRangeProvider overrides stale SideEffect composingRange (including when provider becomes null).
        controller.composingRange = TextRange(12, 14)
        assertEquals(TextRange(12, 14), controller.activeComposingRange())
        liveComp = null
        assertNull(controller.activeComposingRange(), "null provider must not fall back to stale SideEffect composingRange")
        liveComp = TextRange(12, 12)
        assertNull(controller.activeComposingRange(), "collapsed composing range must normalize to null")

        // Optimistic unit takes precedence over an older authoritative unit for the same handle,
        // and clears cleanly on confirmation, store-settled rejection, quote/partial-edit, or removal.
        controller.syncMentionUnits(mapOf("alice" to humanAliceUnit), sourceText = "@alice ")
        controller.addOptimisticMentionUnit(agentAliceUnit, expectedText = "@alice ")
        assertEquals(agentAliceUnit, controller.effectiveMentionUnits()["alice"])
        controller.syncMentionUnits(mapOf("alice" to agentAliceUnit), sourceText = "@alice ")
        assertEquals(agentAliceUnit, controller.mentionUnits["alice"])

        // Rejected/unconfirmed pick in a quote or partial edit `@innout-r173x` is pruned immediately (no ghost unit).
        controller.addOptimisticMentionUnit(unit, expectedText = "> @innout-r173 ")
        controller.syncMentionUnits(emptyMap(), sourceText = "> @innout-r173 ")
        assertEquals(emptyMap(), controller.effectiveMentionUnits())

        controller.addOptimisticMentionUnit(unit, expectedText = "@innout-r173 ")
        controller.syncMentionUnits(emptyMap(), sourceText = "@innout-r173x")
        assertEquals(emptyMap(), controller.effectiveMentionUnits())

        // Once the store settles `expectedText` without confirming the mention (e.g. loading shell), ghost unit drops.
        controller.addOptimisticMentionUnit(unit, expectedText = "@innout-r173 ")
        controller.syncMentionUnits(emptyMap(), sourceText = "@innout-r173 ", authoritativeSeedText = "@innout-r173 ")
        assertEquals(emptyMap(), controller.effectiveMentionUnits())

        // Visual selection mapping matches transformed coordinates for collapsed, multi-char, reversed, and straddling ranges.
        val raw = "hi @innout-r173 "
        val places = composerMentionPlaces(raw, listOf("innout-r173"))
        val occ = places.map { it to unit }
        assertEquals(TextRange(2), computeComposerVisualSelection(raw, TextRange(2), occ))
        assertEquals(TextRange(22), computeComposerVisualSelection(raw, TextRange(16), occ))
        assertEquals(TextRange(21, 3), computeComposerVisualSelection(raw, TextRange(15, 3), occ))
        // Non-collapsed selection straddling inside replacement expands min -> replacement start, max -> replacement end.
        assertEquals(
            TextRange(3, 21),
            computeComposerVisualSelectionFromReplacements(
                rawSource = raw,
                rawSelection = TextRange(5, 10),
                replacements = listOf(ComposerCopyReplacement(3, 15, unit.renderedText)),
            ),
        )
        assertEquals(
            TextRange(21, 3),
            computeComposerVisualSelectionFromReplacements(
                rawSource = raw,
                rawSelection = TextRange(10, 5),
                replacements = listOf(ComposerCopyReplacement(3, 15, unit.renderedText)),
            ),
        )

        // IMM visual selection sync tracker handles BOTH same-frame hydration (manual `@handle `, paste, Undo)
        // and later-frame hydration (roster load, flag toggle), while staying quiet on optimistic picks and composing.
        val syncTracker = ComposerImmVisualSelectionSyncTracker()
        // 1. Optimistic pick: applyToBuffer already sent visual 19 on the raw mutation -> no redundant sync.
        assertNull(
            syncTracker.resolveSyncSelection(
                focused = true,
                rawText = "@innout-r173 ",
                rawSelection = TextRange(13),
                rawComposition = null,
                visualSelection = TextRange(19),
                appliedTransform = ComposerAppliedTransformState("@innout-r173 ", TextRange(13), TextRange(19)),
            )
        )
        // 2. Same-frame hydration (manual `@handle ` / paste / Undo): applyToBuffer sent stale visual 13 at commitText,
        // then snapshotFlow hydrated units before the first vsync -> syncs visual 19 immediately!
        syncTracker.reset()
        assertEquals(
            TextRange(19),
            syncTracker.resolveSyncSelection(
                focused = true,
                rawText = "@innout-r173 ",
                rawSelection = TextRange(13),
                rawComposition = null,
                visualSelection = TextRange(19),
                appliedTransform = ComposerAppliedTransformState("@innout-r173 ", TextRange(13), TextRange(13)),
            ),
        )
        // Repeated identical frame does not re-emit.
        assertNull(
            syncTracker.resolveSyncSelection(
                focused = true,
                rawText = "@innout-r173 ",
                rawSelection = TextRange(13),
                rawComposition = null,
                visualSelection = TextRange(19),
                appliedTransform = ComposerAppliedTransformState("@innout-r173 ", TextRange(13), TextRange(19)),
            )
        )
        // 3. Later-frame hydration (e.g. flag toggle OFF -> raw visual 13 while focused): syncs 13 cleanly!
        assertEquals(
            TextRange(13),
            syncTracker.resolveSyncSelection(
                focused = true,
                rawText = "@innout-r173 ",
                rawSelection = TextRange(13),
                rawComposition = null,
                visualSelection = TextRange(13),
                appliedTransform = null,
            ),
        )
        // 4. Never fires while composing or unfocused.
        assertNull(
            syncTracker.resolveSyncSelection(
                focused = true,
                rawText = "@innout-r173n",
                rawSelection = TextRange(13),
                rawComposition = TextRange(12, 13),
                visualSelection = TextRange(19),
                appliedTransform = ComposerAppliedTransformState("@innout-r173n", TextRange(13), TextRange(13)),
            )
        )
        assertNull(
            syncTracker.resolveSyncSelection(
                focused = false,
                rawText = "@innout-r173 ",
                rawSelection = TextRange(13),
                rawComposition = null,
                visualSelection = TextRange(19),
                appliedTransform = ComposerAppliedTransformState("@innout-r173 ", TextRange(13), TextRange(13)),
            )
        )
    }
}
