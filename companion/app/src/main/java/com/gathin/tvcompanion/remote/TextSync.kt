package com.gathin.tvcompanion.remote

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

    /** What the stick's keyboard does; [Mode.REPLACE] until that is checked on the stick. */
    var TV_MODE = Mode.REPLACE

    /** The edits that turn the TV's field from [old] into [new]; none when nothing changed. */
    fun edits(old: String, new: String, mode: Mode): List<TextEdit> = when {
        new == old -> emptyList()
        mode == Mode.REPLACE -> if (new.isEmpty()) listOf(TextEdit.Delete(codePoints(old))) else listOf(TextEdit.Type(new))
        new.startsWith(old) -> listOf(TextEdit.Type(new.substring(old.length)))
        old.startsWith(new) -> listOf(TextEdit.Delete(codePoints(old.substring(new.length))))
        else -> listOf(TextEdit.Delete(codePoints(old)), TextEdit.Type(new))
    }

    /** One delete press removes one character, and an emoji outside the BMP is one character in two UTF-16 units. */
    private fun codePoints(s: String) = s.codePointCount(0, s.length)
}
