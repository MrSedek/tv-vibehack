package com.gathin.tvcompanion.remote

import org.junit.Assert.assertEquals
import org.junit.Test

class TextSyncTest {
    private fun r(old: String, new: String) = TextSync.edits(old, new, TextSync.Mode.REPLACE)
    private fun a(old: String, new: String) = TextSync.edits(old, new, TextSync.Mode.APPEND)

    @Test fun replaceSendsTheWholeField() = assertEquals(listOf(TextEdit.Type("абв")), r("аб", "абв"))
    @Test fun replaceClearsWithDeletes() = assertEquals(listOf(TextEdit.Delete(3)), r("абв", ""))
    @Test fun nothingChangedSendsNothing() = assertEquals(emptyList<TextEdit>(), r("аб", "аб"))
    @Test fun appendSendsOnlyTheNewTail() = assertEquals(listOf(TextEdit.Type("в")), a("аб", "абв"))
    @Test fun appendDeletesFromTheEnd() = assertEquals(listOf(TextEdit.Delete(1)), a("абв", "аб"))
    @Test fun appendRetypesAfterAnEditInTheMiddle() = assertEquals(listOf(TextEdit.Delete(3), TextEdit.Type("агв")), a("абв", "агв"))
    @Test fun deletesCountCodePoints() = assertEquals(listOf(TextEdit.Delete(2)), r("a😀", ""))
}
