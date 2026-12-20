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

import android.content.Context
import dev.patrickgold.florisboard.app.FlorisPreferenceStore
import dev.patrickgold.florisboard.ime.core.Subtype
import dev.patrickgold.florisboard.ime.dictionary.GlideLearningStore
import dev.patrickgold.florisboard.ime.dictionary.GlideTraceStore
import dev.patrickgold.florisboard.ime.editor.EditorContent
import dev.patrickgold.florisboard.ime.nlp.LearningGate
import dev.patrickgold.florisboard.ime.nlp.latin.DictFold
import dev.patrickgold.florisboard.ime.nlp.latin.LatinLanguageProvider
import dev.patrickgold.florisboard.nlpManager
import dev.patrickgold.florisboard.subtypeManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Learns from what the user does with a swiped word.
 *
 * The keyboard tells this what happens — a swipe wrote a word, a word was picked, a word was deleted, a
 * key was pressed — in the order it happens, on the thread it happens on. [GlideCorrectionTracker] turns
 * that into verdicts, and the verdicts are written down here, off that thread.
 *
 * Nothing is watched where [LearningGate] says nothing may be remembered, and nothing is written
 * without its permit.
 */
class GlideLearning(context: Context) {
    private val appContext = context.applicationContext
    private val prefs by FlorisPreferenceStore
    private val nlpManager by context.nlpManager()
    private val subtypeManager by context.subtypeManager()

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    /**
     * What is remembered about a swipe while its verdict is open: [permit] is [LearningGate]'s, taken
     * where the word was written — by the time the verdict falls the user may be somewhere else.
     */
    internal class Swipe(val permit: LearningGate.Permit, val swipe: GlideSwipe?)

    /**
     * The swipe that is about to write a word, handed over by [GlideTypingManager] just before it has
     * the keyboard write it — [onGlideCommit] is told the word by the keyboard and takes the swipe from
     * here. Main thread only.
     */
    var swipeAboutToCommit: GlideSwipe? = null

    private val sink = object : GlideCorrectionTracker.Sink<Swipe> {
        override fun onKept(glide: GlideCorrectionTracker.Glide<Swipe>) {
            noteUsed(glide.payload.permit, glide.lang, glide.word)
            notePasses(glide.payload.permit, glide.lang, glide.payload.swipe, glide.word)
            noteTrace(glide, GlideTraceFormat.Outcome.KEPT)
            // …and the pair it makes with the word in front, as a word typed or picked there would. That
            // pair is learned nowhere else: a swipe is neither.
            val previous = previousWordOf(glide.anchor)
            if (previous.isNotEmpty()) nlpManager.learnWordPair(previous, glide.word, glide.payload.permit)
        }

        override fun onCorrected(
            glide: GlideCorrectionTracker.Glide<Swipe>,
            intended: String,
            how: GlideCorrectionTracker.Correction,
            second: GlideCorrectionTracker.Glide<Swipe>?,
        ) {
            val permit = glide.payload.permit
            noteConfusion(permit, glide.lang, wrong = glide.word, intended = intended, anchor = glide.anchor)
            // A word picked over a swipe is a word used. One swiped in its place is counted when that
            // swipe is kept, and one typed out is the learned words' to count.
            if (how == GlideCorrectionTracker.Correction.PICKED) noteUsed(permit, glide.lang, intended)
            // The finger went where it goes for the word that was meant — the swipe says so about that
            // word's keys, whatever the classifier read into it.
            notePasses(permit, glide.lang, glide.payload.swipe, intended)
            noteTrace(
                glide,
                when (how) {
                    GlideCorrectionTracker.Correction.PICKED -> GlideTraceFormat.Outcome.PICKED
                    GlideCorrectionTracker.Correction.RESWIPED -> GlideTraceFormat.Outcome.RESWIPED
                    GlideCorrectionTracker.Correction.RETYPED -> GlideTraceFormat.Outcome.RETYPED
                },
                intended,
            )
        }

        override fun onDeleted(glide: GlideCorrectionTracker.Glide<Swipe>) = noteTrace(glide, GlideTraceFormat.Outcome.DELETED)

        override fun onEdited(glide: GlideCorrectionTracker.Glide<Swipe>) = noteTrace(glide, GlideTraceFormat.Outcome.EDITED)
    }

    private val tracker = GlideCorrectionTracker(sink, DictFold::foldKey)

    private fun langOf(subtype: Subtype): String = LatinLanguageProvider.normalizeLang(subtype.primaryLocale.language)

    private val lang: String get() = langOf(subtypeManager.activeSubtype)

    /** Whether what is being written now may be remembered at all — [LearningGate]'s answer. */
    private fun mayLearn(): Boolean = LearningGate.permitHere() != null

    /** A swipe is about to write [word] behind [textBefore]. */
    fun onGlideCommit(word: String, textBefore: CharSequence) {
        val permit = LearningGate.permitHere() ?: return tracker.reset()
        tracker.onGlideCommit(
            GlideCorrectionTracker.Glide(
                word, GlideCorrectionTracker.anchorOf(textBefore), lang, Swipe(permit, swipeAboutToCommit),
            ),
        )
    }

    /** The user tapped [picked] in the strip, over [replaced], which stands behind [textBefore]. */
    fun onPick(picked: String, replaced: String, textBefore: CharSequence) {
        if (!mayLearn()) return tracker.reset()
        tracker.onPick(picked, replaced, GlideCorrectionTracker.anchorOf(textBefore), lang)
    }

    /** A word ended on the keys: [word], behind [textBefore]. */
    fun onTypedWord(word: String, textBefore: CharSequence) {
        if (!mayLearn()) return tracker.reset()
        tracker.onTypedWord(word, GlideCorrectionTracker.anchorOf(textBefore), lang)
    }

    /** A backspace is about to take the whole of [word] away. */
    fun onWordDeleted(word: String) = tracker.onWordDeleted(word)

    fun onCharDeleted() = tracker.onCharDeleted()

    /** A key that writes was pressed. */
    fun onInput() = tracker.onInput()

    fun onFieldClosed() = tracker.onFieldClosed()

    /**
     * The user took an auto-correction back: [corrected] was written over [typed], and they wanted
     * [typed]. The same statement as a swipe corrected, made about the keys instead.
     */
    fun onAutoCorrectionReverted(corrected: String, typed: String, textBefore: CharSequence) {
        val permit = LearningGate.permitHere() ?: return
        noteConfusion(permit, lang, wrong = corrected, intended = typed, anchor = GlideCorrectionTracker.anchorOf(textBefore))
    }

    /**
     * What has been learned, as it applies to a swipe behind [content]; null when there is nothing, or
     * learning is off. The word still marked as composing is the one in front of the swipe — the swipe's
     * own word is not in the text yet.
     */
    suspend fun personalFor(subtype: Subtype, content: EditorContent): GlidePersonal? {
        if (!prefs.wordLearningIsOn) return null
        val lang = langOf(subtype)
        val data = GlideLearningStore.data(appContext, lang)
        if (data.isEmpty) return null
        val prev = previousWordOf(GlideCorrectionTracker.anchorOf(content.textBeforeSelection))
        return data.forSwipe(DictFold.foldKey(lang, prev), !DictFold.hasNonTrivialFold(lang)) { DictFold.foldKey(lang, it) }
    }

    /** Where this user passes the keys of [board], to swipe by; null when nothing is known or learning is off. */
    suspend fun keyOffsetsFor(subtype: Subtype, board: GlideBoard?): GlideKeyOffsets.Applied? {
        if (board == null || !prefs.wordLearningIsOn) return null
        return GlideLearningStore.keyOffsets(appContext, langOf(subtype), board.id)
    }

    /** [swipe] was a swipe of [word], it turned out: notes where it passed that word's keys. */
    private fun notePasses(permit: LearningGate.Permit, lang: String, swipe: GlideSwipe?, word: String) {
        swipe ?: return
        if (!LearningGate.admits(LearningGate.Form.WORD, word)) return
        scope.launch {
            runCatching {
                val passes = swipe.passesOf(word) ?: return@launch
                GlideLearningStore.noteKeyPasses(permit, appContext, lang, swipe.board.id, passes.codes, passes.dx, passes.dy)
            }
        }
    }

    /** Keeps the swipe itself, now that it is known what became of its word — if swipes are being kept. */
    private fun noteTrace(
        glide: GlideCorrectionTracker.Glide<Swipe>,
        outcome: GlideTraceFormat.Outcome,
        meant: String? = null,
    ) {
        val swipe = glide.payload.swipe ?: return
        if (!prefs.glide.collectTraces.get()) return
        if (!LearningGate.admits(LearningGate.Form.WORD, glide.word)) return
        scope.launch {
            runCatching {
                GlideTraceStore.record(glide.payload.permit, appContext, swipe, glide.lang, glide.word, glide.anchor, outcome, meant)
            }
        }
    }

    /**
     * Writes a correction down, if [LearningGate] allows it: here, and these words. A word in front
     * that may not be kept is left out rather than taking the correction with it.
     */
    private fun noteConfusion(
        permit: LearningGate.Permit,
        lang: String,
        wrong: String,
        intended: String,
        anchor: String,
    ) {
        val wrongKey = storedKey(lang, wrong) ?: return
        val intendedKey = storedKey(lang, intended) ?: return
        val prev = storedKey(lang, previousWordOf(anchor)).orEmpty()
        scope.launch {
            runCatching { GlideLearningStore.noteConfusion(permit, appContext, lang, wrongKey, intendedKey, prev) }
        }
    }

    /** Counts one use of [word]: it was swiped, or picked over a swipe, and left standing. */
    private fun noteUsed(permit: LearningGate.Permit, lang: String, word: String) {
        val key = storedKey(lang, word) ?: return
        scope.launch { runCatching { GlideLearningStore.noteUsage(permit, appContext, lang, key) } }
    }

    companion object {
        /**
         * The word [anchor] ends in, or "" when it ends in a mark, is empty, or ends in something that
         * is not a word from end to end. The tail of `p@ssw0rd` is not the word `rd`: only what stands
         * between two spaces counts, and what the edge of the anchor may have cut off does not.
         */
        internal fun previousWordOf(anchor: String): String {
            val word = anchor.takeLastWhile { DictFold.isWordChar(it) || it == '\'' }
            val before = anchor.length - word.length
            return when {
                word.isEmpty() -> ""
                before > 0 -> if (anchor[before - 1].isWhitespace()) word else ""
                else -> if (anchor.length >= GlideCorrectionTracker.ANCHOR_LENGTH) "" else word
            }
        }

        /** [word] as the swipe tables key it — folded — or null when [LearningGate] does not admit it as a word. */
        internal fun storedKey(lang: String, word: String): String? =
            LearningGate.normalize(LearningGate.Form.WORD, word)?.let { DictFold.foldKey(lang, it) }?.takeIf { it.isNotEmpty() }
    }
}
