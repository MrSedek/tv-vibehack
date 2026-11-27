package com.gathin.tvcompanion.remote

import java.text.BreakIterator

/** One step of bringing the TV's text field in line with the phone's: type text, or press delete [count] times. */
sealed interface TextEdit {
    data class Type(val text: String) : TextEdit
    data class Delete(val count: Int) : TextEdit
}

/** Turns a change of the phone's text field into the edits that make the TV's field match it. */
object TextSync {

    /**
     * What the TV does with a typed text: [REPLACE] puts it in place of the whole field, [APPEND] adds it
     * at the cursor.
     */
    enum class Mode { REPLACE, APPEND }

    /** Checked on the stick 2026-10-19: with "аб" in its field, sending "абв" left "абабв". */
    val TV_MODE = Mode.APPEND

    /** The edits that turn the TV's field from [old] into [new]; none when nothing changed. */
    fun edits(old: String, new: String, mode: Mode): List<TextEdit> = when {
        new == old -> emptyList()
        mode == Mode.REPLACE -> if (new.isEmpty()) listOf(TextEdit.Delete(graphemes(old))) else listOf(TextEdit.Type(new))
        new.startsWith(old) -> listOf(TextEdit.Type(new.substring(old.length)))
        old.startsWith(new) -> listOf(TextEdit.Delete(graphemes(old.substring(new.length))))
        else -> listOf(TextEdit.Delete(graphemes(old)), TextEdit.Type(new))
    }

    /**
     * One delete press on the stick removes one character as the user sees it: an emoji with a skin
     * tone, or several joined by ZWJs, goes with one press.
     */
    private fun graphemes(s: String): Int {
        val breaks = BreakIterator.getCharacterInstance()
        breaks.setText(s)
        var count = 0
        while (breaks.next() != BreakIterator.DONE) count++
        return count
    }
}
