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

import dev.patrickgold.florisboard.ime.text.gestures.GlideTraceFormat.Outcome
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.util.zip.GZIPOutputStream
import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** A swipe as it is written down: that it says what happened, can be read back, and names no non-word. */
class GlideTraceFormatTest {

    private val board = GlideStand.board("qwerty", "en", "en")
    private val words = mapOf("hello" to 200, "world" to 200, "would" to 210, "quick" to 180, "help" to 190)

    private fun recorded(word: String, random: Random = Random(7), vocabulary: Map<String, Int> = words): GlideSwipe {
        val glide = StatisticalGlideTypingClassifier(GlideStand.FixedVocabulary(vocabulary))
            .also { it.setLayout(board.keys, board.subtype) }
        for (point in GlideStand.humanTrace(board, word, random, 0.15f)) glide.addGesturePoint(point)
        return assertNotNull(glide.recognize(8))
    }

    private fun line(
        swipe: GlideSwipe,
        word: String = "world",
        anchor: String = "hello",
        outcome: Outcome = Outcome.KEPT,
        meant: String? = null,
    ) = assertNotNull(GlideTraceFormat.swipeLine(swipe, boardRow = 3, time = 1_800_000_000, lang = "en", word, anchor, outcome, meant))

    @Test
    fun `a line says what was swiped, over what, and what became of it`() {
        val swipe = recorded("world")
        val json = Json.parseToJsonElement(line(swipe, outcome = Outcome.PICKED, meant = "would")).jsonObject
        assertEquals("swipe", json.getValue("type").jsonPrimitive.content)
        assertEquals(GlideTraceFormat.VERSION, json.getValue("v").jsonPrimitive.int)
        assertEquals("world", json.getValue("word").jsonPrimitive.content)
        assertEquals("picked", json.getValue("out").jsonPrimitive.content)
        assertEquals("would", json.getValue("meant").jsonPrimitive.content)
        assertEquals(listOf("hello"), json.getValue("prev").jsonArray.map { it.jsonPrimitive.content })
        val candidates = json.getValue("cands").jsonArray
        assertEquals(swipe.candidates.first().word, candidates.first().jsonObject.getValue("w").jsonPrimitive.content)
        for (part in listOf("s", "sh", "lo", "en", "f", "a1", "a2", "u", "fo", "co")) {
            assertTrue(part in candidates.first().jsonObject, part)
        }
    }

    @Test
    fun `the path comes back to within a sixty-fourth of a key`() {
        val swipe = recorded("hello")
        val json = Json.parseToJsonElement(line(swipe, word = "hello")).jsonObject
        fun path(name: String) = json.getValue(name).jsonArray.map { it.jsonPrimitive.int }.runningReduce(Int::plus)
        val (kw, kh) = GlideTraceFormat.keySizeOf(swipe.board)
        val xs = path("x")
        val ys = path("y")
        assertEquals(swipe.xs.size, xs.size)
        for (i in xs.indices) {
            assertTrue(abs(xs[i] * kw / GlideTraceFormat.UNITS_PER_KEY - swipe.xs[i]) <= kw / GlideTraceFormat.UNITS_PER_KEY)
            assertTrue(abs(ys[i] * kh / GlideTraceFormat.UNITS_PER_KEY - swipe.ys[i]) <= kh / GlideTraceFormat.UNITS_PER_KEY)
        }
        assertEquals(swipe.times.toList(), path("ms"))
    }

    @Test
    fun `a stored swipe is the exported line, and small`() {
        val text = line(recorded("world"))
        val packed = GlideTraceFormat.pack(text)
        assertEquals(text, GlideTraceFormat.unpack(packed))
        assertTrue(packed.size < text.length / 2, "${text.length} -> ${packed.size} bytes")
        assertTrue(packed.size < 700, "${packed.size} bytes a swipe")
        val exported = Json.parseToJsonElement(GlideTraceFormat.withId(41, text)).jsonObject
        assertEquals(41, exported.getValue("id").jsonPrimitive.int)
        assertEquals("world", exported.getValue("word").jsonPrimitive.content)
    }

    @Test
    fun `only words are named`() {
        val swipe = recorded("world")
        fun prev(anchor: String) = GlideTraceFormat.wordsBefore(anchor)
        assertEquals(listOf("to", "the"), prev("went to the"))
        assertEquals(listOf("the"), prev("4821 the"))
        assertEquals(emptyList(), prev("my pin is 4821"))
        assertEquals(emptyList(), prev("said."))
        assertEquals(emptyList(), prev(""))
        // The tail of something that is not a word is not a word either.
        assertEquals(listOf("world"), prev("p@ssw0rd world"))
        assertEquals(emptyList(), prev("p@ssw0rd"))
        assertEquals("", GlideLearning.previousWordOf("p@ssw0rd"))
        assertEquals("", GlideLearning.previousWordOf("user@example"))
        assertEquals("world", GlideLearning.previousWordOf("hello world"))
        assertEquals("world", GlideLearning.previousWordOf("world"))
        // Cut off by the edge of what is remembered of the text in front: not the word that stood there.
        assertEquals(listOf("is"), prev("x".repeat(21) + " is"))
        assertEquals(emptyList(), prev("x".repeat(GlideCorrectionTracker.ANCHOR_LENGTH)))

        val retyped = Json.parseToJsonElement(line(swipe, outcome = Outcome.RETYPED, meant = "hunter2!x9")).jsonObject
        assertEquals("retyped", retyped.getValue("out").jsonPrimitive.content)
        assertFalse("meant" in retyped)
    }

    @Test
    fun `a candidate that is not a word is not listed, and a swipe of one is not kept`() {
        // What a personal dictionary can hold: things that are swiped like `world` and are not words.
        val vocabulary = words + mapOf("wor_ld" to 250, "wo#rld" to 250, "world" to 200)
        val swipe = recorded("world", vocabulary = vocabulary)
        assertTrue(swipe.candidates.any { it.word == "wor_ld" || it.word == "wo#rld" }, "the stand offers ${swipe.candidates.map { it.word }}")
        val listed = Json.parseToJsonElement(line(swipe)).jsonObject.getValue("cands").jsonArray
            .map { it.jsonObject.getValue("w").jsonPrimitive.content }
        assertTrue(listed.isNotEmpty() && listed.all { it in words }, "$listed")
        assertTrue("world" in listed)
        // …and the line is the only place a swipe's words are written from.
        assertEquals(null, GlideTraceFormat.swipeLine(swipe, 3, 1_800_000_000, "en", "wor_ld", "hello", Outcome.KEPT, null))
    }

    @Test
    fun `a board is the same text at any size and reads back`() {
        val swipe = recorded("help")
        val geometry = GlideTraceFormat.geometryOf(swipe.board)
        assertEquals(geometry, GlideTraceFormat.geometryOf(recorded("quick").board))
        val json = Json.parseToJsonElement(GlideTraceFormat.boardLine(3, swipe.board.id, geometry)).jsonObject
        assertEquals("board", json.getValue("type").jsonPrimitive.content)
        assertEquals(swipe.board.id, json.getValue("layout").jsonPrimitive.content)
        assertEquals(swipe.board.codes.size, json.getValue("keys").jsonArray.size)
    }

    /** Writes a small export the way the store does, for trying `tools/glide-traces/stats.py` on. */
    @Test
    fun `an export file for the tools to read`() {
        val random = Random(11)
        val dir = File("build/glide-traces-sample").also { it.mkdirs() }
        val outcomes = listOf(Outcome.KEPT, Outcome.KEPT, Outcome.KEPT, Outcome.PICKED, Outcome.RESWIPED, Outcome.DELETED, Outcome.EDITED)
        GZIPOutputStream(File(dir, "traces-0000001-0000040.jsonl.gz").outputStream()).bufferedWriter().use { out ->
            val first = recorded("world")
            out.write(GlideTraceFormat.boardLine(1, first.board.id, GlideTraceFormat.geometryOf(first.board)) + "\n")
            for (id in 1..40L) {
                val word = words.keys.elementAt(random.nextInt(words.size))
                val swipe = recorded(word, random)
                val outcome = outcomes[random.nextInt(outcomes.size)]
                val written = if (outcome == Outcome.PICKED || outcome == Outcome.RESWIPED) swipe.candidates.getOrNull(1)?.word ?: word else word
                val meant = word.takeIf { outcome == Outcome.PICKED || outcome == Outcome.RESWIPED }
                out.write(GlideTraceFormat.withId(id, GlideTraceFormat.swipeLine(swipe, 1, 1_800_000_000 + id, "en", written, "hello", outcome, meant)!!) + "\n")
            }
        }
        assertTrue(File(dir, "traces-0000001-0000040.jsonl.gz").length() > 0)
    }
}
