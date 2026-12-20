/*
 * Copyright (C) 2026 DevEmperor (Dictate)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package dev.patrickgold.florisboard.ime.nlp

import dev.patrickgold.florisboard.ime.nlp.latin.WordLearningGate
import dev.patrickgold.florisboard.ime.nlp.latin.WordRun

/**
 * The one place that decides whether something about what the user writes may be remembered.
 *
 * Everything the keyboard keeps about a person's writing — the words it learns, the pairs of them, the
 * swipes that came out wrong, how often a word is used, where the finger passes a key, the swipes
 * themselves — is written by a store that asks for a [Permit], and this is the only thing that hands
 * one out. So there is one list of the places where nothing is remembered, and one definition of what a
 * storable word is, instead of a copy of each at every write.
 *
 * A permit is refused
 *  - with word learning switched off;
 *  - in a private session — the user's incognito switch, or a field that asks for no personalised
 *    learning;
 *  - in a password field;
 *  - where the field wants no suggestions at all;
 *  - and when any of the words that would be stored is not a word ([Form]).
 *
 * Whether a word is *worth* learning — known already, a slip of the finger — is not decided here; that
 * is [WordLearningGate], which asks this first.
 */
object LearningGate {

    /** Proof that this gate was asked and said yes. Only [permit] makes one. */
    sealed interface Permit

    private object Granted : Permit

    /** Where the user is writing, as far as remembering goes. */
    class Place(
        val learningOn: Boolean,
        val isPrivateSession: Boolean,
        val isPasswordField: Boolean = false,
        val suggestionsWanted: Boolean = true,
    ) {
        val allowsLearning: Boolean
            get() = learningOn && !isPrivateSession && !isPasswordField && suggestionsWanted
    }

    /** What may be stored as a word. */
    enum class Form {
        /**
         * The user's own vocabulary, by [WordLearningGate.isLearnableForm]: three characters at least,
         * and an e-mail or web address taken whole — that is what a personal vocabulary is for.
         */
        VOCABULARY,

        /**
         * A word of running text, as the tables about pairs and swipes hold it. The same shape, with
         * two differences that come from what those tables are for: no addresses, which are vocabulary
         * and nothing else; and the one- and two-letter words admitted when every character is a
         * letter, because `на` and `не`, `to` and `it` are what a swipe confuses most and what stands
         * in front of half the words of a sentence.
         */
        WORD,
    }

    /**
     * Reads where the user is writing right now. Closed until the keyboard sets it: with nobody to say
     * where we are, nothing is remembered.
     */
    @Volatile
    var place: () -> Place = { Place(learningOn = false, isPrivateSession = true) }

    /**
     * [word] in the form it is judged and stored in — trimmed, and without the mark that ended the
     * sentence it stood in — or null when [form] does not admit it.
     */
    fun normalize(form: Form, word: String): String? {
        val trimmed = WordRun.trimTrailingPunctuation(word.trim())
        val admitted = when (form) {
            Form.VOCABULARY -> WordLearningGate.isLearnableForm(trimmed)
            Form.WORD -> if (trimmed.length < WordLearningGate.MIN_LENGTH) {
                trimmed.isNotEmpty() && trimmed.all { it.isLetter() }
            } else {
                WordLearningGate.isLearnableForm(trimmed) && !WordRun.isAddressLike(trimmed)
            }
        }
        return trimmed.takeIf { admitted }
    }

    /** A permit to remember [words] at [place], or null. With no words, the place alone is asked about. */
    fun permit(place: Place, form: Form, vararg words: String): Permit? {
        if (!place.allowsLearning) return null
        if (!admits(form, *words)) return null
        return Granted
    }

    /**
     * Whether [words] are what [form] admits. For a write that happens after the moment it is about —
     * a swipe judged kept when the next word begins: the permit was taken where the word was written,
     * and the words, known only now, are asked about here.
     */
    fun admits(form: Form, vararg words: String): Boolean = words.all { normalize(form, it) != null }

    /** [permit] for where the user is writing now. */
    fun permit(form: Form, vararg words: String): Permit? = permit(place(), form, *words)

    /** A permit to remember something that is not a word — where the finger went — or null. */
    fun permitHere(): Permit? = permit(place(), Form.WORD)
}
