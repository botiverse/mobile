package build.raft.app.data.runtimeform.v2

import build.raft.app.runtimeFormV2ComboboxValue
import build.raft.app.runtimeFormV2SelectComboboxOptions
import build.raft.designsystem.components.RaftComboboxOption
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A select stored as "" shows its "" option (e.g. reasoning "Default") as the selection, as v1.19.0 did;
 * a select without a "" option still shows its placeholder while nothing is chosen.
 */
class RuntimeFormV2ComboboxValueTest {
    private val reasoning = listOf(
        RaftComboboxOption("", "Default"),
        RaftComboboxOption("low", "Low"),
        RaftComboboxOption("high", "High")
    )
    private val models = listOf(RaftComboboxOption("sonnet", "Claude Sonnet"), RaftComboboxOption("opus", "Claude Opus"))

    @Test
    fun emptyValueSelectsTheServersEmptyOption() {
        assertEquals("", runtimeFormV2ComboboxValue("", reasoning))
    }

    @Test
    fun emptyValueWithoutAnEmptyOptionShowsThePlaceholder() {
        assertNull(runtimeFormV2ComboboxValue("", models))
    }

    @Test
    fun savedUnlistedCustomAndUnavailableOptionsSetWrapLabelWhileNormalOptionsDoNot() {
        val longId = "accounts/fireworks/routers/deepseek-v4p1-flash-1214-us-spot-long"
        val withDefault = listOf(RaftComboboxOption("", "Default")) + models
        val grouped =
            listOf(
                RaftComboboxOption("sonnet", "Claude Sonnet", group = "Direct"),
                RaftComboboxOption("old", "Old Model", group = "Unavailable", enabled = false),
            )

        // 0. Listed value (unlisted = false) returns options untouched even if unavailableSelected is non-null.
        val listedResult =
            runtimeFormV2SelectComboboxOptions(
                options = withDefault,
                current = "sonnet",
                allowCustom = true,
                allowEmpty = true,
                unlisted = false,
                unavailableSelected = RuntimeFormV2UnavailableChoice("sonnet", "Claude Sonnet"),
                unavailableReason = "Ignored",
                customValueLabel = "Custom",
            )
        assertEquals(withDefault, listedResult)

        // 1a. allowCustom + allowEmpty = false + typedCustom prepends at index 0 with wrapLabel = true.
        val customNoDefault =
            runtimeFormV2SelectComboboxOptions(
                options = models,
                current = longId,
                allowCustom = true,
                allowEmpty = false,
                unlisted = true,
                unavailableSelected = null,
                unavailableReason = null,
                customValueLabel = "Custom",
            )
        assertEquals(longId, customNoDefault[0].value)
        assertEquals("Custom", customNoDefault[0].description)
        assertTrue(customNoDefault[0].wrapLabel)
        assertTrue(customNoDefault[0].enabled)
        assertTrue(customNoDefault.drop(1).all { !it.wrapLabel })

        // 1b. allowCustom + allowEmpty = true + typedCustom inserts after Default with wrapLabel = true.
        val customResult =
            runtimeFormV2SelectComboboxOptions(
                options = withDefault,
                current = longId,
                allowCustom = true,
                allowEmpty = true,
                unlisted = true,
                unavailableSelected = null,
                unavailableReason = null,
                customValueLabel = "Custom",
            )
        assertEquals("", customResult[0].value)
        assertFalse(customResult[0].wrapLabel)
        assertEquals(longId, customResult[1].value)
        assertEquals("Custom", customResult[1].description)
        assertTrue(customResult[1].wrapLabel)
        assertTrue(customResult[1].enabled)
        assertTrue(customResult.drop(2).all { !it.wrapLabel })

        // 2. allowCustom + unavailableSelected (label != value, padded current) inserts after Default with keywords & wrapLabel.
        val unavailableWithDifferentLabel =
            RuntimeFormV2UnavailableChoice(value = longId, label = "Fireworks DeepSeek Flash (Unavailable)", reason = "Unavailable")
        val customUnavailable =
            runtimeFormV2SelectComboboxOptions(
                options = withDefault,
                current = " $longId ",
                allowCustom = true,
                allowEmpty = true,
                unlisted = true,
                unavailableSelected = unavailableWithDifferentLabel,
                unavailableReason = "Requires upgrade",
                customValueLabel = "Custom",
                showsIdentifiers = true,
            )
        assertEquals("", customUnavailable[0].value)
        assertEquals(" $longId ", customUnavailable[1].value)
        assertEquals("Fireworks DeepSeek Flash (Unavailable)", customUnavailable[1].label)
        assertEquals("Requires upgrade", customUnavailable[1].description)
        assertEquals(listOf(longId), customUnavailable[1].keywords)
        assertNull(customUnavailable[1].identifier)
        assertFalse(customUnavailable[1].enabled)
        assertTrue(customUnavailable[1].wrapLabel)

        // 3. non-custom + allowEmpty = true + unavailableSelected without reason inserts after Default with identifier & keywords.
        val nonCustomUnavailableWithDefault =
            runtimeFormV2SelectComboboxOptions(
                options = withDefault,
                current = longId,
                allowCustom = false,
                allowEmpty = true,
                unlisted = true,
                unavailableSelected = unavailableWithDifferentLabel,
                unavailableReason = null,
                customValueLabel = "Custom",
                showsIdentifiers = true,
            )
        assertEquals("", nonCustomUnavailableWithDefault[0].value)
        assertEquals(longId, nonCustomUnavailableWithDefault[1].value)
        assertEquals(listOf(longId), nonCustomUnavailableWithDefault[1].keywords)
        assertEquals(longId, nonCustomUnavailableWithDefault[1].identifier)
        assertFalse(nonCustomUnavailableWithDefault[1].enabled)
        assertTrue(nonCustomUnavailableWithDefault[1].wrapLabel)
        assertTrue(nonCustomUnavailableWithDefault.drop(2).all { !it.wrapLabel })

        // 4. non-custom + unlisted inserts at top (index 0, outside any trailing group) disabled with wrapLabel = true.
        val nonCustomUnlisted =
            runtimeFormV2SelectComboboxOptions(
                options = grouped,
                current = longId,
                allowCustom = false,
                allowEmpty = false,
                unlisted = true,
                unavailableSelected = null,
                unavailableReason = null,
                customValueLabel = "Custom",
            )
        assertEquals(longId, nonCustomUnlisted.first().value)
        assertNull(nonCustomUnlisted.first().group)
        assertFalse(nonCustomUnlisted.first().enabled)
        assertTrue(nonCustomUnlisted.first().wrapLabel)
        assertTrue(nonCustomUnlisted.drop(1).all { !it.wrapLabel })
    }
}
