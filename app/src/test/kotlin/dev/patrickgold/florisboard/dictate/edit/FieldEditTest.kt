/*
 * Copyright (C) 2026 DevEmperor (Dictate)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package dev.patrickgold.florisboard.dictate.edit

import dev.patrickgold.florisboard.dictate.edit.FieldEdit.Step
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * What the backspace beside the floating button takes away, and where an undo finds the dictation it
 * takes back. No phone needed: both are questions about text.
 */
class FieldEditTest {

    private fun chars(before: String) = FieldEdit.backspaceLength(before, Step.CHARACTER)
    private fun word(before: String) = FieldEdit.backspaceLength(before, Step.WORD)

    private val grin = "\uD83D\uDE00" // 😀
    private val zwj = "\u200D"

    @Test
    fun `nothing in front of the cursor loses nothing`() {
        assertEquals(0, chars(""))
        assertEquals(0, word(""))
    }

    @Test
    fun `a plain letter goes alone`() {
        assertEquals(1, chars("привет"))
        assertEquals(1, chars("abc "))
    }

    /** Half a surrogate pair left behind is a broken character in the field. */
    @Test
    fun `a character outside the basic plane goes whole`() {
        assertEquals(2, chars("ok$grin"))
        assertEquals(2, chars("\uD835\uDD38")) // 𝔸, a letter in two units
    }

    @Test
    fun `an emoji made of several code points goes as one picture`() {
        assertEquals(2, chars("a\u2764\uFE0F")) // ❤️ heart + variation selector
        assertEquals(4, chars("a\uD83D\uDC4D\uD83C\uDFFD")) // 👍🏽 thumbs up + skin tone
        assertEquals(3, chars("a1\uFE0F\u20E3")) // 1️⃣ keycap
        // 👨‍👩‍👧 family: three people tied by joiners
        assertEquals(8, chars("a\uD83D\uDC68$zwj\uD83D\uDC69$zwj\uD83D\uDC67"))
        // 🧑🏽‍🚀 a skin tone in front of the joiner
        assertEquals(7, chars("\uD83E\uDDD1\uD83C\uDFFD$zwj\uD83D\uDE80"))
    }

    @Test
    fun `a flag goes as its two letters and leaves the flag in front of it whole`() {
        val az = "\uD83C\uDDE6\uD83C\uDDFF"
        val ru = "\uD83C\uDDF7\uD83C\uDDFA"
        assertEquals(4, chars(az))
        assertEquals(4, chars(az + ru))
        // A lone indicator after a whole flag is not half of that flag.
        assertEquals(2, chars(az + "\uD83C\uDDF7"))
    }

    /** As the platform's backspace does: the accent comes off, the letter stays. */
    @Test
    fun `an accent typed onto a letter goes alone`() {
        assertEquals(1, chars("e\u0301"))
    }

    /** A joiner between letters is spelling (Persian, Indic scripts), not an emoji sequence. */
    @Test
    fun `a joiner between letters does not tie them together`() {
        assertEquals(1, chars("\u0645\u06CC$zwj\u062E"))
    }

    @Test
    fun `a windows line break goes as one`() {
        assertEquals(2, chars("line\r\n"))
        assertEquals(1, chars("line\n"))
    }

    @Test
    fun `a word goes with the space behind it`() {
        assertEquals(4, word("привет мир "))
        assertEquals(3, word("привет мир"))
        assertEquals(6, word("привет"))
        assertEquals(3, word("   "))
    }

    @Test
    fun `punctuation is a word of its own`() {
        assertEquals(3, word("ну да..."))
        assertEquals(1, word("да,"))
        assertEquals(5, word("don't"))
        assertEquals(2, word("ok$grin"))
    }

    @Test
    fun `a selection goes whole whatever the step`() {
        assertEquals(FieldEdit.Result("one three", 4), FieldEdit.backspace("one two three", 4, 8, Step.CHARACTER))
        assertEquals(FieldEdit.Result("one three", 4), FieldEdit.backspace("one two three", 8, 4, Step.WORD))
        assertEquals(FieldEdit.Result("", 0), FieldEdit.backspace("all of it", 0, 9, Step.CHARACTER))
    }

    @Test
    fun `with nothing selected one step in front of the cursor goes`() {
        assertEquals(FieldEdit.Result("one tw three", 6), FieldEdit.backspace("one two three", 7, 7, Step.CHARACTER))
        assertEquals(FieldEdit.Result("one  three", 4), FieldEdit.backspace("one two three", 7, 7, Step.WORD))
        assertEquals(FieldEdit.Result("a", 1), FieldEdit.backspace("a$grin", 3, 3, Step.CHARACTER))
    }

    @Test
    fun `a cursor at the start of the field changes nothing`() {
        assertNull(FieldEdit.backspace("text", 0, 0, Step.CHARACTER))
        assertNull(FieldEdit.backspace("", 0, 0, Step.WORD))
    }

    /** An editor that reports no selection (-1) must not crash the edit or delete from nowhere. */
    @Test
    fun `a selection outside the text is brought into it`() {
        assertNull(FieldEdit.backspace("text", -1, -1, Step.CHARACTER))
        assertEquals(FieldEdit.Result("tex", 3), FieldEdit.backspace("text", 9, 9, Step.CHARACTER))
    }

    @Test
    fun `undo finds the dictation right in front of the cursor`() {
        assertEquals(6, FieldEdit.locateInserted("Hello world", 11, "world"))
        // The same words earlier in the field are not the ones just dictated.
        assertEquals(12, FieldEdit.locateInserted("world hello world and", 17, "world"))
    }

    @Test
    fun `undo falls back to the last place the dictation stands`() {
        assertEquals(12, FieldEdit.locateInserted("world hello world and", 21, "world"))
        assertEquals(0, FieldEdit.locateInserted("world", -1, "world"))
    }

    @Test
    fun `undo leaves a field alone that no longer holds the dictation`() {
        assertNull(FieldEdit.locateInserted("Hello worl", 10, "world"))
        assertNull(FieldEdit.locateInserted("", 0, "world"))
        assertNull(FieldEdit.locateInserted("Hello world", 11, ""))
    }
}
