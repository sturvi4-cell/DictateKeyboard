/*
 * Copyright (C) 2026 DevEmperor (Dictate)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package dev.patrickgold.florisboard.ime.text.gestures

/**
 * Follows what becomes of a swiped word, from the moment it is written until the next thing the user
 * does says whether it was the word they meant.
 *
 * A swipe is a guess, and the user grades it without being asked. They go on writing: it was right.
 * They tap another word in the strip: it was wrong, and that is the right one. They delete it — one
 * backspace takes the whole word — and swipe or type again in the same place: wrong as well, and the
 * second attempt is the answer. Nothing else in the keyboard sees all three, because each of them
 * arrives as an ordinary key or an ordinary commit.
 *
 * Holds one swipe at a time and no text beyond it. What is done with a verdict is the [Sink]'s
 * business; this only decides which verdict it is, so that it can be tested without a keyboard.
 */
internal class GlideCorrectionTracker<T>(
    private val sink: Sink<T>,
    private val fold: (lang: String, word: String) -> String,
    private val now: () -> Long = System::currentTimeMillis,
) {
    /**
     * A swiped word under watch.
     *
     * @property anchor the end of the text in front of the word, without trailing blanks — what "the
     *  same place" is compared by, since a deleted word leaves no position behind that could be trusted
     *  across the editor's own bookkeeping.
     * @property payload whatever the sink wants back with the verdict.
     */
    class Glide<T>(val word: String, val anchor: String, val lang: String, val payload: T) {
        /**
         * The swipes this one was made in place of, oldest first. They get their verdict together with
         * this one: a second attempt that comes out wrong as well names no right word, and only the
         * word the user finally leaves standing — or picks — does.
         */
        internal var earlier: List<Glide<T>> = emptyList()
    }

    /** How the user took a swiped word back. */
    enum class Correction { PICKED, RESWIPED, RETYPED }

    interface Sink<T> {
        /** The user went on writing: the word stands. */
        fun onKept(glide: Glide<T>)

        /** The word was wrong and [intended] is what was meant; [second] is the swipe that wrote it, if one did. */
        fun onCorrected(glide: Glide<T>, intended: String, how: Correction, second: Glide<T>?)

        /** The word was deleted and nothing that could be read as its replacement followed. */
        fun onDeleted(glide: Glide<T>)

        /** The word was changed by hand, a character at a time: neither kept nor replaced by a known word. */
        fun onEdited(glide: Glide<T>) = Unit
    }

    private var written: Glide<T>? = null
    private var deleted: Glide<T>? = null
    private var deletedAt = 0L

    /** A swipe wrote [glide]. */
    fun onGlideCommit(glide: Glide<T>) {
        written?.let(::keep)
        deleted?.let { old ->
            if (replaces(old, glide.word, glide.anchor, glide.lang, RESWIPE_WINDOW_MS)) {
                glide.earlier = old.earlier + old
            } else {
                settleDeleted(old)
            }
        }
        deleted = null
        written = glide
    }

    /**
     * The user tapped [picked] in the strip. [replaced] is the word that tap overwrote, [anchor] the
     * text in front of it.
     */
    fun onPick(picked: String, replaced: String, anchor: String, lang: String) {
        val glide = written
        written = null
        if (glide != null) {
            val overSwipe = lang == glide.lang && same(lang, replaced, glide.word) && anchor == glide.anchor
            if (overSwipe && !same(lang, picked, glide.word)) {
                correct(glide, picked, Correction.PICKED)
            } else {
                keep(glide)
            }
            return
        }
        finishedAfterDelete(picked, anchor, lang)
    }

    /** A word was finished on the keys — a space or a mark ended it. */
    fun onTypedWord(word: String, anchor: String, lang: String) {
        written?.let(::keep)
        written = null
        finishedAfterDelete(word, anchor, lang)
    }

    private fun finishedAfterDelete(word: String, anchor: String, lang: String) {
        val old = deleted ?: return
        deleted = null
        if (replaces(old, word, anchor, lang, RETYPE_WINDOW_MS)) {
            correct(old, word, Correction.RETYPED)
        } else {
            settleDeleted(old)
        }
    }

    /** A backspace took the whole of [word] away. */
    fun onWordDeleted(word: String) {
        val glide = written
        written = null
        if (glide != null && same(glide.lang, word, glide.word)) {
            deleted?.let(::settleDeleted)
            deleted = glide
            deletedAt = now()
        } else {
            glide?.let(::keep)
        }
    }

    /**
     * A backspace took one character. A word still standing is being edited by hand, which is neither
     * keeping it nor naming another: it is let go without a verdict. A deleted one goes on waiting.
     */
    fun onCharDeleted() {
        written?.let { glide ->
            glide.earlier.forEach(sink::onDeleted)
            sink.onEdited(glide)
        }
        written = null
    }

    /**
     * A key that writes something was pressed: a letter, a space, a mark. A word still standing is kept
     * by it; a deleted one goes on waiting, because this may be the first letter of what replaces it.
     */
    fun onInput() {
        written?.let(::keep)
        written = null
    }

    /** The field was left. Whatever is still open is settled as it stands. */
    fun onFieldClosed() {
        written?.let(::keep)
        deleted?.let(::settleDeleted)
        written = null
        deleted = null
    }

    /** [glide] stands, and with that the attempts before it are answered. */
    private fun keep(glide: Glide<T>) {
        answerEarlier(glide, glide.word, glide)
        sink.onKept(glide)
    }

    /** [glide] was wrong and [intended] was meant — by it, and by the attempts before it. */
    private fun correct(glide: Glide<T>, intended: String, how: Correction) {
        answerEarlier(glide, intended, null)
        sink.onCorrected(glide, intended, how, null)
    }

    private fun answerEarlier(glide: Glide<T>, intended: String, second: Glide<T>?) {
        for (old in glide.earlier) {
            if (same(old.lang, old.word, intended)) sink.onDeleted(old)
            else sink.onCorrected(old, intended, Correction.RESWIPED, second)
        }
    }

    private fun settleDeleted(glide: Glide<T>) {
        glide.earlier.forEach(sink::onDeleted)
        sink.onDeleted(glide)
    }

    /** Forgets what is being watched without a verdict — learning was switched off, or the field is private. */
    fun reset() {
        written = null
        deleted = null
    }

    private fun replaces(old: Glide<T>, word: String, anchor: String, lang: String, window: Long): Boolean =
        lang == old.lang && anchor == old.anchor && now() - deletedAt <= window && !same(lang, word, old.word)

    private fun same(lang: String, a: String, b: String) = fold(lang, a) == fold(lang, b)

    companion object {
        /** A second swipe this long after the delete still answers the first. */
        const val RESWIPE_WINDOW_MS = 5_000L

        /** Typing the word out takes longer than swiping it. */
        const val RETYPE_WINDOW_MS = 15_000L

        /** How much of the text in front of a word is kept to recognise the place by. */
        const val ANCHOR_LENGTH = 24

        /** The [Glide.anchor] of a word that follows [textBefore]. */
        fun anchorOf(textBefore: CharSequence): String = textBefore.trimEnd().takeLast(ANCHOR_LENGTH).toString()
    }
}
