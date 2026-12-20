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

/**
 * Personal fork: what a backspace takes away, worked out from the text alone.
 *
 * Voice-only mode has no keyboard on screen, so the button beside the floating button is the only
 * backspace there is. Whichever way it reaches the field — the keyboard's input connection, or the
 * accessibility service when there is none — the question "how much goes" is answered here, once.
 */
object FieldEdit {

    /** How much one press takes: a character, or a word (the swipe to the left). */
    enum class Step { CHARACTER, WORD }

    /** A field after an edit: its whole [text] and where the [cursor] is left. */
    data class Result(val text: String, val cursor: Int)

    /**
     * How many UTF-16 units in front of the cursor one backspace removes, given the text [before] it.
     * Zero when there is nothing in front of the cursor.
     */
    fun backspaceLength(before: CharSequence, step: Step): Int = when (step) {
        Step.CHARACTER -> lastCharacterLength(before)
        Step.WORD -> lastWordLength(before)
    }

    /**
     * A backspace on a whole field: [text] with the selection [start]..[end] removed, or, with nothing
     * selected, with one [step] in front of the cursor removed. Null when that changes nothing — the
     * cursor is at the start of the field. A selection goes whole whatever the step is.
     */
    fun backspace(text: String, start: Int, end: Int, step: Step): Result? {
        val from = minOf(start, end).coerceIn(0, text.length)
        val to = maxOf(start, end).coerceIn(0, text.length)
        if (from != to) return Result(text.removeRange(from, to), from)
        val length = backspaceLength(text.subSequence(0, to), step)
        if (length == 0) return null
        return Result(text.removeRange(to - length, to), to - length)
    }

    /**
     * Where the text a dictation [inserted] starts in [text], for taking exactly that back (undo): right
     * in front of the [cursor] when it still stands there, else its last occurrence. Null when the field
     * no longer holds it, which is the user having edited it since — their words are not guessed at.
     */
    fun locateInserted(text: String, cursor: Int, inserted: String): Int? = when {
        inserted.isEmpty() -> null
        cursor in inserted.length..text.length &&
            text.regionMatches(cursor - inserted.length, inserted, 0, inserted.length) -> cursor - inserted.length
        else -> text.lastIndexOf(inserted).takeIf { it >= 0 }
    }

    /**
     * The length of the last character as the user sees it. One code point, never half a surrogate pair,
     * and an emoji that is several code points goes as the one picture it is: with its variation
     * selector, skin tone or keycap, joined to its neighbours by zero-width joiners, a flag as its two
     * letters. That is the platform's own backspace; like it, an accent typed onto a letter goes alone.
     */
    private fun lastCharacterLength(before: CharSequence): Int {
        val end = before.length
        if (end == 0) return 0
        if (end >= 2 && before[end - 1] == '\n' && before[end - 2] == '\r') return 2
        var index = end
        var base = 0
        // One picture: a base with what hangs on it, and every further one a joiner ties in front of it.
        while (true) {
            base = Character.codePointBefore(before, index)
            index -= Character.charCount(base)
            while (index > 0 && isEmojiExtender(base)) {
                base = Character.codePointBefore(before, index)
                index -= Character.charCount(base)
            }
            val joined = index > 1 && before[index - 1] == ZERO_WIDTH_JOINER && !Character.isLetter(base) &&
                !Character.isLetter(Character.codePointBefore(before, index - 1))
            if (!joined) break
            index -= 1
        }
        if (isRegionalIndicator(base)) {
            // Flags are pairs. Count the indicators in front: an odd number means this one closes a pair.
            var count = 0
            var scan = index
            while (scan > 0) {
                val codePoint = Character.codePointBefore(before, scan)
                if (!isRegionalIndicator(codePoint)) break
                count++
                scan -= Character.charCount(codePoint)
            }
            if (count % 2 == 1) index -= Character.charCount(Character.codePointBefore(before, index))
        }
        return end - index
    }

    /**
     * The length of the last word with the blank space behind it: what a word-wise backspace removes.
     * A run of punctuation counts as a word of its own, so "word..." loses the dots first.
     */
    private fun lastWordLength(before: CharSequence): Int {
        var index = before.length
        while (index > 0) {
            val codePoint = Character.codePointBefore(before, index)
            if (!Character.isWhitespace(codePoint)) break
            index -= Character.charCount(codePoint)
        }
        if (index == 0) return before.length
        val wordLike = isWordPart(Character.codePointBefore(before, index))
        while (index > 0) {
            val codePoint = Character.codePointBefore(before, index)
            if (Character.isWhitespace(codePoint) || isWordPart(codePoint) != wordLike) break
            index -= Character.charCount(codePoint)
        }
        return before.length - index
    }

    private fun isWordPart(codePoint: Int): Boolean = Character.isLetterOrDigit(codePoint) ||
        codePoint == '\''.code || codePoint == '’'.code || codePoint == '_'.code ||
        when (Character.getType(codePoint).toByte()) {
            Character.NON_SPACING_MARK, Character.COMBINING_SPACING_MARK, Character.ENCLOSING_MARK -> true
            else -> false
        }

    private fun isEmojiExtender(codePoint: Int): Boolean =
        codePoint in 0xFE00..0xFE0F || // variation selectors
            codePoint in 0xE0100..0xE01EF || // variation selectors supplement
            codePoint in 0x1F3FB..0x1F3FF || // skin tones
            codePoint == 0x20E3 || // keycap
            codePoint in 0xE0020..0xE007F // tags (subdivision flags)

    private fun isRegionalIndicator(codePoint: Int): Boolean = codePoint in 0x1F1E6..0x1F1FF

    private const val ZERO_WIDTH_JOINER = '\u200D'
}
