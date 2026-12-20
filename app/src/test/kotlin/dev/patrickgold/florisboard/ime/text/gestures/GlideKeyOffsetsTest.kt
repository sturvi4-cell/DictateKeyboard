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

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** Where the finger passes the keys: what is measured from a swipe, what is made of it, and where that stops. */
class GlideKeyOffsetsTest {

    private val board = GlideStand.board("qwerty", "en", "en")
    private val words = mapOf("hello" to 200, "world" to 200, "quick" to 180, "jumps" to 150, "pat" to 150, "pot" to 150)
    private fun classifier() = StatisticalGlideTypingClassifier(GlideStand.FixedVocabulary(words))
        .also { it.setLayout(board.keys, board.subtype) }

    private companion object {
        /** What the classifier's thinning of a path leaves open about where a key was passed, in key sizes. */
        const val THINNED = 0.27f
    }

    private fun recorded(word: String, right: Float = 0f, down: Float = 0f): GlideSwipe {
        val key = board.keys.first().visibleBounds
        val glide = classifier()
        for (point in GlideStand.trace(board, word)) {
            glide.addGesturePoint(GlideTypingGesture.Detector.Position(point.x + right * key.width, point.y + down * key.height))
        }
        return assertNotNull(glide.recognize(8))
    }

    // ── What a swipe says ────────────────────────────────────────────────────────────────────────

    @Test
    fun `a swipe through the centres passes every key at its centre`() {
        val passes = assertNotNull(recorded("world").passesOf("world"))
        assertEquals("world".map { it.code }, passes.codes.toList())
        assertEquals(0f, passes.dx.first())
        assertEquals(0f, passes.dy.first())
        // The classifier keeps a point of the path only once the finger has moved a quarter of a key on,
        // so a key the finger turns at, or stops on, is passed by up to that much — as the classifier
        // itself sees it.
        for (i in passes.codes.indices) {
            assertTrue(abs(passes.dx[i]) <= THINNED && abs(passes.dy[i]) <= THINNED, "key $i: ${passes.dx[i]}, ${passes.dy[i]}")
        }
    }

    @Test
    fun `a hand that lands low and right is measured as that`() {
        val passes = assertNotNull(recorded("world", right = 0.2f, down = 0.25f).passesOf("world"))
        // Where the finger came down is measured whole.
        assertEquals(0.2f, passes.dx.first(), 0.01f)
        assertEquals(0.25f, passes.dy.first(), 0.01f)
        // The other keys to within what the thinning of the path leaves open; over many swipes, from
        // every side, that evens out.
        for (i in passes.codes.indices) {
            assertTrue(abs(passes.dx[i] - 0.2f) <= 1.5f * THINNED && abs(passes.dy[i] - 0.25f) <= THINNED, "key $i: ${passes.dx[i]}, ${passes.dy[i]}")
        }
        val centred = assertNotNull(recorded("world").passesOf("world"))
        assertTrue(passes.dx.average() > centred.dx.average() + 0.1 && passes.dy.average() > centred.dy.average() + 0.1)
    }

    @Test
    fun `a doubled letter is one key, and a swipe of something else says nothing`() {
        assertEquals("helo".map { it.code }, assertNotNull(recorded("hello").passesOf("hello")).codes.toList())
        assertNull(recorded("hello").passesOf("quick"))
        assertNull(recorded("hello").passesOf("a"))
    }

    @Test
    fun `the same letters name the same board at any size`() {
        assertEquals(recorded("pat").board.id, recorded("pot").board.id)
        val russian = GlideStand.board("jcuken_russian", "ru", "ru")
        val other = StatisticalGlideTypingClassifier(GlideStand.FixedVocabulary(mapOf("да" to 200)))
            .also { it.setLayout(russian.keys, russian.subtype) }
        assertTrue(recorded("pat").board.id != assertNotNull(other.board).id)
    }

    // ── What is made of it ───────────────────────────────────────────────────────────────────────

    private fun offsets(passes: Int, dx: Float, dy: Float, code: Int = 'a'.code) =
        GlideKeyOffsets().also { offsets -> repeat(passes) { offsets.add(code, dx, dy) } }

    @Test
    fun `nothing is corrected on little evidence`() {
        assertNull(offsets(GlideKeyOffsets.MIN_SAMPLES - 1, 0.2f, 0.2f).applied())
        assertNotNull(offsets(GlideKeyOffsets.MIN_SAMPLES, 0.2f, 0.2f).applied())
    }

    @Test
    fun `a key is moved by what was seen, and never more than a third of itself`() {
        val seen = assertNotNull(offsets(400, 0.2f, -0.1f).applied())
        assertEquals(0.2f, seen.dx('a'.code), 0.01f)
        assertEquals(-0.1f, seen.dy('a'.code), 0.01f)
        val wild = assertNotNull(offsets(400, 0.9f, -0.9f).applied())
        assertEquals(GlideKeyOffsets.MAX_OFFSET, wild.dx('a'.code))
        assertEquals(-GlideKeyOffsets.MAX_OFFSET, wild.dy('a'.code))
        assertEquals(GlideKeyOffsets.MAX_OFFSET, wild.dx('z'.code))
    }

    @Test
    fun `a key seen little goes with the keyboard, a key seen much goes its own way`() {
        val offsets = offsets(600, 0.2f, 0f, code = 'a'.code)
        repeat(3) { offsets.add('p'.code, -0.2f, 0f) }
        repeat(600) { offsets.add('q'.code, -0.2f, 0f) }
        val applied = assertNotNull(offsets.applied())
        assertTrue(applied.dx('p'.code) > -0.05f, "p ${applied.dx('p'.code)}")
        assertTrue(applied.dx('q'.code) < -0.17f, "q ${applied.dx('q'.code)}")
        // A key never seen is where the keyboard as a whole is.
        assertEquals(0f, applied.dx('m'.code), 0.01f)
    }

    @Test
    fun `a change of grip is followed`() {
        val offsets = offsets(1_000, 0.2f, 0f)
        repeat(1_000) { offsets.add('a'.code, -0.2f, 0f) }
        assertEquals(-0.2f, assertNotNull(offsets.applied()).dx('a'.code), 0.02f)
    }

    @Test
    fun `what is applied stays the same object until more is learned, and survives storing`() {
        val offsets = offsets(300, 0.1f, 0.2f)
        val first = offsets.applied()
        assertSame(first, offsets.applied())
        offsets.add('a'.code, 0.1f, 0.2f)
        assertNotSame(first, offsets.applied())

        val restored = GlideKeyOffsets()
        for ((code, key) in offsets.snapshot()) restored.restore(code, key.n, key.dx, key.dy)
        assertEquals(offsets.applied()!!.dx('a'.code), restored.applied()!!.dx('a'.code))
    }

    // ── What it does to a swipe ──────────────────────────────────────────────────────────────────

    @Test
    fun `a shifted hand fits its word better once the keys are known to be passed there`() {
        val key = board.keys.first().visibleBounds
        val shifted = GlideStand.trace(board, "world").map {
            GlideTypingGesture.Detector.Position(it.x + 0.25f * key.width, it.y + 0.25f * key.height)
        }
        fun fit(glide: StatisticalGlideTypingClassifier): GlideSwipe.Candidate {
            glide.clear()
            shifted.forEach { glide.addGesturePoint(it) }
            return assertNotNull(glide.recognize(8)).candidates.first { it.word == "world" }
        }
        val glide = classifier()
        val before = fit(glide)
        val offsets = GlideKeyOffsets()
        repeat(100) { for (letter in "world") offsets.add(letter.code, 0.25f, 0.25f) }
        glide.setKeyOffsets(offsets.applied())
        val after = fit(glide)
        assertTrue(after.location < before.location / 2, "location ${before.location} -> ${after.location}")
        assertTrue(after.ends < before.ends / 2, "ends ${before.ends} -> ${after.ends}")
        assertTrue(after.score > before.score)
        // …and it is the offsets that did it: without them the swipe is read as before.
        glide.setKeyOffsets(null)
        assertEquals(before.score, fit(glide).score)
    }
}
