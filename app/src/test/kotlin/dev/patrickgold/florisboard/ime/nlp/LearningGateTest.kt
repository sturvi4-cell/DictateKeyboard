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

import dev.patrickgold.florisboard.ime.dictionary.GlideLearningStore
import dev.patrickgold.florisboard.ime.dictionary.GlideTraceStore
import dev.patrickgold.florisboard.ime.dictionary.LearnedWordsStore
import dev.patrickgold.florisboard.ime.nlp.LearningGate.Form
import dev.patrickgold.florisboard.ime.nlp.LearningGate.Place
import dev.patrickgold.florisboard.ime.nlp.latin.WordLearningGate
import java.lang.reflect.Modifier
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The gate everything the keyboard remembers has to pass: where it refuses, what it takes for a word,
 * and that the stores cannot be written without it.
 */
class LearningGateTest {

    private fun place(
        learningOn: Boolean = true,
        isPrivateSession: Boolean = false,
        isPasswordField: Boolean = false,
        suggestionsWanted: Boolean = true,
    ) = Place(learningOn, isPrivateSession, isPasswordField, suggestionsWanted)

    // ── Where ────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `an ordinary field with learning on is remembered from`() {
        assertNotNull(LearningGate.permit(place(), Form.WORD, "привет"))
        assertNotNull(LearningGate.permit(place(), Form.WORD))
    }

    @Test
    fun `nothing is remembered with word learning off`() {
        assertNull(LearningGate.permit(place(learningOn = false), Form.WORD, "привет"))
    }

    @Test
    fun `nothing is remembered in a private session`() {
        assertNull(LearningGate.permit(place(isPrivateSession = true), Form.WORD, "привет"))
    }

    @Test
    fun `nothing is remembered in a password field`() {
        assertNull(LearningGate.permit(place(isPasswordField = true), Form.WORD, "привет"))
        assertNull(LearningGate.permit(place(isPasswordField = true), Form.WORD))
    }

    @Test
    fun `nothing is remembered where the field wants no suggestions`() {
        assertNull(LearningGate.permit(place(suggestionsWanted = false), Form.VOCABULARY, "привет"))
    }

    @Test
    fun `until the keyboard says where the user is writing the gate is shut`() {
        val before = LearningGate.place
        try {
            LearningGate.place = { place() }
            assertNotNull(LearningGate.permitHere())
            LearningGate.place = { place(isPrivateSession = true) }
            assertNull(LearningGate.permitHere())
            assertNull(LearningGate.permit(Form.WORD, "привет"))
        } finally {
            LearningGate.place = before
        }
        // …and the value it starts with refuses, whatever the word.
        assertFalse(Place(learningOn = false, isPrivateSession = true).allowsLearning)
    }

    // ── What ─────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `one word that is not a word refuses the lot`() {
        assertNull(LearningGate.permit(place(), Form.WORD, "their", "1234"))
        assertNull(LearningGate.permit(place(), Form.WORD, "p@ss:w0rd", "there"))
        assertNull(LearningGate.permit(place(), Form.WORD, "their", ""))
        assertNull(LearningGate.permit(place(), Form.VOCABULARY, "x9#k"))
    }

    @Test
    fun `an address is vocabulary and nothing else`() {
        assertNotNull(LearningGate.permit(place(), Form.VOCABULARY, "jane@example.com"))
        assertNull(LearningGate.permit(place(), Form.WORD, "jane@example.com"))
        assertNull(LearningGate.permit(place(), Form.WORD, "there", "example.com"))
    }

    @Test
    fun `short words are words of text but not vocabulary`() {
        assertNotNull(LearningGate.permit(place(), Form.WORD, "на", "не", "я"))
        assertNull(LearningGate.permit(place(), Form.VOCABULARY, "на"))
        // Two characters that are not both letters are no word in either sense.
        assertNull(LearningGate.normalize(Form.WORD, "a1"))
        assertNull(LearningGate.normalize(Form.WORD, "7"))
        assertNull(LearningGate.normalize(Form.WORD, "#!"))
    }

    @Test
    fun `words judged after the fact are judged alike`() {
        assertTrue(LearningGate.admits(Form.WORD, "на", "привет"))
        assertFalse(LearningGate.admits(Form.WORD, "привет", "1234"))
        assertFalse(LearningGate.admits(Form.VOCABULARY, "на"))
    }

    @Test
    fun `a word is stored trimmed and without the mark that ended its sentence`() {
        assertEquals("Привет", LearningGate.normalize(Form.WORD, " Привет "))
        assertEquals("jane@example.com", LearningGate.normalize(Form.VOCABULARY, "jane@example.com."))
        assertNull(LearningGate.normalize(Form.WORD, "2026"))
    }

    @Test
    fun `the vocabulary's own rule asks this gate`() {
        fun learn(enabled: Boolean, private: Boolean, word: String) = WordLearningGate.shouldLearn(
            enabled = enabled, isPrivateField = private, origin = WordOrigin.TYPED, word = word,
            isKnownWord = false, cheapCorrectionExists = false,
        )
        assertTrue(learn(enabled = true, private = false, word = "prateek"))
        assertFalse(learn(enabled = false, private = false, word = "prateek"))
        assertFalse(learn(enabled = true, private = true, word = "prateek"))
        assertFalse(learn(enabled = true, private = false, word = "2020"))
    }

    // ── Who has to ask ───────────────────────────────────────────────────────────────────────────

    /**
     * Every store that keeps something about the user's writing, with the functions that add to it.
     * A function that writes takes a [LearningGate.Permit], which only the gate can make — so a write
     * that does not ask the gate does not compile, and a new write that forgets the parameter fails here.
     */
    private val recorders: Map<Class<*>, Set<String>> = mapOf(
        LearnedWordsStore::class.java to setOf("note", "noteBigram"),
        GlideLearningStore::class.java to setOf("noteConfusion", "noteUsage", "noteKeyPasses"),
        GlideTraceStore::class.java to setOf("record"),
    )

    @Test
    fun `every recorder asks for the gate's permit`() {
        for ((store, writers) in recorders) {
            val found = store.declaredMethods.filter { it.name in writers && Modifier.isPublic(it.modifiers) }
            assertEquals(writers, found.map { it.name }.toSet(), store.simpleName)
            for (method in found) {
                assertTrue(
                    LearningGate.Permit::class.java in method.parameterTypes,
                    "${store.simpleName}.${method.name} writes without a permit",
                )
            }
            // Nothing else in a store may add rows behind the gate's back: whatever is public and is not
            // on the list reads, deletes, prunes or restores a backup the user asked for.
            val others = store.declaredMethods.filter { Modifier.isPublic(it.modifiers) && !it.isSynthetic }
                .map { it.name }.filter { '$' !in it }
                .filter { it.startsWith("note") || it.startsWith("record") || it.startsWith("add") }
            assertEquals(writers, others.toSet(), "${store.simpleName} has a writer this test does not know")
        }
    }

    @Test
    fun `only the gate can make a permit`() {
        val makers = LearningGate.Permit::class.java.let { permit ->
            LearningGate::class.java.declaredClasses.filter { permit.isAssignableFrom(it) && it != permit }
        }
        assertEquals(1, makers.size)
        assertTrue(Modifier.isPrivate(makers.single().modifiers) || !Modifier.isPublic(makers.single().modifiers))
    }
}
