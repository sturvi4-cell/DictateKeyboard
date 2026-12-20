/*
 * Copyright (C) 2026 DevEmperor (Dictate)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package dev.patrickgold.florisboard.ime.dictionary

import dev.patrickgold.florisboard.ime.text.gestures.GlidePersonal
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** What stored rows amount to when a swipe asks about them. */
class GlidePersonalDataTest {

    private val now = 1_800_000_000L
    private val day = 86_400L

    private fun row(wrong: String, intended: String, prev: String, count: Int, daysAgo: Long = 0) =
        GlideConfusionEntry(lang = "ru", wrong = wrong, intended = intended, prev = prev, count = count, lastUsed = now - daysAgo * day)

    private fun strength(rows: List<GlideConfusionEntry>, prev: String, word: String = "был"): Float =
        GlidePersonalData.of(rows, emptyList(), now).forSwipe(prev, caseOnly = true) { it.lowercase() }
            .correctionsOf(word).singleOrNull()?.strength ?: 0f

    @Test
    fun `one correction is a small nudge and a dozen are as sure as it gets`() {
        val once = strength(listOf(row("был", "было", "", 1)), prev = "")
        val thrice = strength(listOf(row("был", "было", "", 3)), prev = "")
        val often = strength(listOf(row("был", "было", "", 12)), prev = "")
        val always = strength(listOf(row("был", "было", "", 500)), prev = "")
        assertTrue(once in 0.2f..0.35f, "once $once")
        assertTrue(thrice > once && thrice < often, "$once $thrice $often")
        assertEquals(1f, often, 1e-4f)
        assertEquals(1f, always)
    }

    @Test
    fun `the same word in front counts for more`() {
        val rows = listOf(row("был", "было", "это", 2))
        assertTrue(strength(rows, prev = "это") > strength(rows, prev = "он"))
        // …and without it the correction still holds, as a statement about the two words.
        assertTrue(strength(rows, prev = "он") > 0f)
    }

    @Test
    fun `an old correction fades`() {
        val fresh = strength(listOf(row("был", "было", "", 3)), prev = "")
        val old = strength(listOf(row("был", "было", "", 3, daysAgo = 240)), prev = "")
        assertTrue(old < fresh / 2, "$old against $fresh")
    }

    @Test
    fun `rows are found whatever the case of the candidate, and only for the word corrected away from`() {
        val data = GlidePersonalData.of(listOf(row("был", "было", "", 2)), emptyList(), now)
        val swipe = data.forSwipe("", caseOnly = true) { it.lowercase() }
        assertEquals("было", swipe.correctionsOf("Был").single().intended)
        assertTrue(swipe.correctionsOf("было").isEmpty())
        assertTrue(swipe.hasCorrections)
        assertTrue(GlidePersonalData.of(emptyList(), emptyList(), now).isEmpty)
    }

    @Test
    fun `two views of the same rows after the same word answer alike`() {
        val data = GlidePersonalData.of(listOf(row("был", "было", "", 2)), emptyList(), now)
        val fold: (String) -> String = { it.lowercase() }
        assertEquals(data.forSwipe("это", true, fold), data.forSwipe("это", true, fold))
        assertTrue(data.forSwipe("это", true, fold) != data.forSwipe("он", true, fold))
        assertEquals(0f, GlidePersonal.correctionStrength(0f, 0f))
    }

    @Test
    fun `a word in use is counted, fades, and counts on as it is used`() {
        fun used(count: Int, daysAgo: Long = 0) =
            WordUsageEntry(lang = "ru", key = "жест", count = count, lastUsed = now - daysAgo * day)
        val data = GlidePersonalData.of(emptyList(), listOf(used(8)), now)
        val swipe = data.forSwipe("", caseOnly = true) { it.lowercase() }
        assertEquals(8f, swipe.usage("жест"), 1e-3f)
        assertEquals(8f, swipe.usage("Жест"), 1e-3f)
        assertEquals(0f, swipe.usage("жесть"))
        assertTrue(!swipe.hasCorrections && !data.isEmpty)
        data.used("жест")
        data.used("слово")
        assertEquals(9f, swipe.usage("жест"), 1e-3f)
        assertEquals(1f, swipe.usage("слово"), 1e-3f)

        val old = GlidePersonalData.of(emptyList(), listOf(used(8, daysAgo = 120)), now)
        assertEquals(2f, old.forSwipe("", true) { it.lowercase() }.usage("жест"), 0.05f)
    }
}
