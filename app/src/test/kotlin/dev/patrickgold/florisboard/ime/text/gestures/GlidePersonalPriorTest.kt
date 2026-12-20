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

import dev.patrickgold.florisboard.ime.text.gestures.StatisticalGlideTypingClassifier.Match
import dev.patrickgold.florisboard.ime.text.gestures.StatisticalGlideTypingClassifier.Model
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * What one user's history may add to a word's score, and where that stops. The bounds are the point:
 * whatever was learned, a word whose path fits clearly worse must stay behind.
 */
class GlidePersonalPriorTest {

    private val model = Model.DEFAULT

    private fun match(frequency: Float, usage: Float = 0f, followed: Int = 0, corrected: Float = 0f) =
        Match("w", shape = 0f, location = 0f, ends = 0f, frequency = frequency, usage = usage, followed = followed)
            .also { it.corrected = corrected }

    private fun gain(frequency: Float, usage: Float = 0f, followed: Int = 0, corrected: Float = 0f) =
        model.score(match(frequency, usage, followed, corrected)) - model.score(match(frequency))

    @Test
    fun `with nothing learned the score is what it was`() {
        for (frequency in listOf(1f, 128f, 255f)) assertEquals(0f, gain(frequency))
    }

    @Test
    fun `use lifts a rare word and leaves a common one alone`() {
        val rare = gain(frequency = 100f, usage = 10f)
        val common = gain(frequency = 250f, usage = 10f)
        assertTrue(rare > 0.3f, "rare $rare")
        assertTrue(common < 0.01f, "common $common")
    }

    @Test
    fun `use counts for no more past the cap`() {
        assertEquals(gain(60f, usage = Model.USAGE_CAP), gain(60f, usage = 100_000f))
        // The rarest word of all, used without end, comes to stand where a common word does — no higher.
        assertTrue(gain(1f, usage = 100_000f) < 1.3f)
        assertTrue(model.logPrior(match(1f, usage = 100_000f)) < model.logPrior(match(230f)))
    }

    @Test
    fun `a learned pair counts for more than use and stops as well`() {
        assertTrue(gain(100f, followed = 3) > gain(100f, usage = 3f))
        assertEquals(gain(100f, followed = Model.LEARNED_PAIR_CAP), gain(100f, followed = 5_000))
        assertTrue(gain(1f, followed = 5_000) < 1.5f)
        assertTrue(model.logPrior(match(1f, followed = 5_000)) < model.logPrior(match(255f)))
    }

    @Test
    fun `everything learned together cannot outvote a clearly better path`() {
        val most = gain(frequency = 1f, usage = 1e6f, followed = 1_000_000, corrected = 50f)
        assertTrue(most < 2.3f, "at most $most nats")
        // That much is a path off by a little over two deviations in one of its two measures.
        val worse = Match("w", shape = 2.2f, location = 0f, ends = 0f, frequency = 1f)
        assertTrue(model.logMatch(match(1f)) - model.logMatch(worse) > most)
    }
}
