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
import dev.patrickgold.florisboard.ime.keyboard.KeyboardState
import dev.patrickgold.florisboard.ime.nlp.latin.DictFold
import dev.patrickgold.florisboard.ime.nlp.latin.LatinLanguageProvider
import dev.patrickgold.florisboard.ime.text.key.KeyVariation
import dev.patrickgold.florisboard.keyboardManager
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
 * Nothing is watched, and so nothing is learned, where the learned words are not learned either: with
 * word learning switched off, in a private session, in a password field, and where the field has asked
 * for no suggestions.
 */
class GlideLearning(context: Context) {
    private val appContext = context.applicationContext
    private val prefs by FlorisPreferenceStore
    private val keyboardManager by context.keyboardManager()
    private val nlpManager by context.nlpManager()
    private val subtypeManager by context.subtypeManager()

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    /** What is remembered about a swipe while its verdict is open. */
    internal class Swipe

    private val sink = object : GlideCorrectionTracker.Sink<Swipe> {
        override fun onKept(glide: GlideCorrectionTracker.Glide<Swipe>) = Unit

        override fun onCorrected(
            glide: GlideCorrectionTracker.Glide<Swipe>,
            intended: String,
            how: GlideCorrectionTracker.Correction,
            second: GlideCorrectionTracker.Glide<Swipe>?,
        ) {
            noteConfusion(glide.lang, wrong = glide.word, intended = intended, anchor = glide.anchor)
        }

        override fun onDeleted(glide: GlideCorrectionTracker.Glide<Swipe>) = Unit
    }

    private val tracker = GlideCorrectionTracker(sink, DictFold::foldKey)

    private fun langOf(subtype: Subtype): String = LatinLanguageProvider.normalizeLang(subtype.primaryLocale.language)

    private val lang: String get() = langOf(subtypeManager.activeSubtype)

    /** The rule the learned words go by, asked at the moment something would be remembered. */
    private fun mayLearn(): Boolean {
        val state: KeyboardState = keyboardManager.activeState
        return prefs.wordLearningIsOn && !state.isIncognitoMode && state.keyVariation != KeyVariation.PASSWORD &&
            nlpManager.wordSuggestionsWanted()
    }

    /** A swipe is about to write [word] behind [textBefore]. */
    fun onGlideCommit(word: String, textBefore: CharSequence) {
        if (!mayLearn()) return tracker.reset()
        tracker.onGlideCommit(
            GlideCorrectionTracker.Glide(word, GlideCorrectionTracker.anchorOf(textBefore), lang, Swipe()),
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
        if (!mayLearn()) return
        noteConfusion(lang, wrong = corrected, intended = typed, anchor = GlideCorrectionTracker.anchorOf(textBefore))
    }

    private fun noteConfusion(lang: String, wrong: String, intended: String, anchor: String) {
        val wrongKey = DictFold.foldKey(lang, wrong.trim())
        val intendedKey = DictFold.foldKey(lang, intended.trim())
        val prev = DictFold.foldKey(lang, previousWordOf(anchor))
        scope.launch {
            runCatching { GlideLearningStore.noteConfusion(appContext, lang, wrongKey, intendedKey, prev) }
        }
    }

    companion object {
        /** The word [anchor] ends in, or "" when it ends in a mark or is empty. */
        internal fun previousWordOf(anchor: String): String =
            anchor.takeLastWhile { DictFold.isWordChar(it) || it == '\'' }
    }
}
