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
    // One KEYCODE_DEL on the stick removes one grapheme, however many code points it takes.
    @Test fun deletesCountGraphemes() = assertEquals(listOf(TextEdit.Delete(2)), r("a😀", ""))
    @Test fun aSkinToneEmojiIsOneDelete() = assertEquals(listOf(TextEdit.Delete(1)), a("x👍🏽", "x"))
    // Man, woman and girl joined by two ZWJs: five code points, one grapheme.
    @Test fun aZwjFamilyIsOneDelete() = assertEquals(listOf(TextEdit.Delete(1)), a("x\uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67", "x"))
}
