package pl.jardol.e2stream.desktop

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class QuickPickLayoutTest {
    private fun pick(options: List<String>, body: String? = null, wrap: Boolean = false) =
        QuickPick("Title", options, 0, body = body, wrapOptions = wrap) {}

    @Test
    fun programmeActionsReserveSpaceForOneRow() {
        val dialog = pick(List(6) { "Action" }, "Programme description", wrap = true)
        val widths = listOf(140f, 165f, 105f, 110f, 90f, 100f)
        val required = widths.sum() + 6 * 48f + 5 * 8f + 48f
        assertTrue(quickPickWidth(dialog, 300f, widths) >= required)
    }

    @Test
    fun longListsAndTitlesExpandWithoutUnboundedWidth() {
        val list = pick(listOf("Programme")).copy(details = listOf("Description"))
        assertTrue(quickPickWidth(list, 100f, listOf(200f)) > 720f)
        val recording = pick(listOf("Play", "Download"), "Destination").copy(wideContent = true)
        assertTrue(quickPickWidth(recording, 100f, listOf(50f, 100f)) > 720f)
        assertTrue(quickPickWidth(pick(listOf("Action")), 800f, listOf(80f)) >= 960f)
        assertEquals(1280f, quickPickWidth(list, 3000f, listOf(4000f)))
    }

    @Test
    fun shortConfirmationsRemainCompact() {
        assertEquals(460f, quickPickWidth(pick(listOf("Yes", "No")), 100f, listOf(30f, 30f)))
        val confirmation = pick(listOf("Yes", "No"), "Recording name")
        assertEquals(640f, quickPickWidth(confirmation, 100f, listOf(30f, 30f)))
    }

    @Test
    fun eventDialogHintsAppearOnlyForScrollableDescriptions() {
        assertEquals(null, eventDialogHint(scrollable = false, wrapOptions = true, optionCount = 5))
        assertEquals("↑ ↓ przewijanie opisu", eventDialogHint(scrollable = true, wrapOptions = false, optionCount = 5))
        assertEquals("↑ ↓ przewijanie opisu", eventDialogHint(scrollable = true, wrapOptions = true, optionCount = 1))
        assertEquals(
            "← → wybór akcji  •  ↑ ↓ przewijanie opisu",
            eventDialogHint(scrollable = true, wrapOptions = true, optionCount = 2),
        )
    }
}
