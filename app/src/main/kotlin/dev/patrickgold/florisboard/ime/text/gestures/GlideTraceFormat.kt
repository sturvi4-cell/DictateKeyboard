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

import dev.patrickgold.florisboard.ime.nlp.LearningGate
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.ByteArrayOutputStream
import java.util.zip.Deflater
import java.util.zip.Inflater
import kotlin.math.roundToInt

/**
 * How a swipe is written down for training on later — the one definition of it. A swipe is stored as
 * the line of JSON it is exported as (`tools/glide-traces/README.md` describes it for whoever reads
 * the files), squeezed; nothing else knows the format.
 *
 * Everything is in key sizes, not pixels, so that swipes made on different screens and at different
 * keyboard heights can be laid over each other: a point is `x / keyWidth, y / keyHeight` in
 * [UNITS_PER_KEY]ths, the first one as it is and every next one as the step from the one before —
 * small numbers, which is most of why a swipe takes a few hundred bytes.
 */
object GlideTraceFormat {
    const val VERSION = 1

    /** A point is stored to this fraction of a key. */
    const val UNITS_PER_KEY = 64

    /** Candidates kept with a swipe. */
    const val MAX_CANDIDATES = 8

    /** What became of the word a swipe wrote. */
    enum class Outcome(val label: String) {
        /** It was left standing. */
        KEPT("kept"),

        /** Another word was tapped in the strip over it: `meant`. */
        PICKED("picked"),

        /** It was deleted whole and swiped again, and that one stood or was itself put right: `meant`. */
        RESWIPED("reswiped"),

        /** It was deleted whole and typed out instead: `meant`. */
        RETYPED("retyped"),

        /** It was deleted whole and nothing took its place — or the same word again. */
        DELETED("deleted"),

        /** It was changed by hand, a character at a time; into what is not known. */
        EDITED("edited"),
    }

    @Serializable
    class Candidate(
        val w: String,
        /** Score, shape, location, ends — see [GlideSwipe.Candidate]. */
        val s: Float,
        val sh: Float,
        val lo: Float,
        val en: Float,
        /** Frequency; sightings after one and two words; this user's uses, pairs and corrections. */
        val f: Float,
        val a1: Long,
        val a2: Long,
        val u: Float,
        val fo: Int,
        val co: Float,
    )

    @Serializable
    class Swipe(
        val type: String = "swipe",
        val v: Int = VERSION,
        /** Epoch seconds. */
        val t: Long,
        val lang: String,
        /** The row of the board line this was swiped on. */
        val board: Long,
        /** The size of a letter key in pixels, should the pixels ever be wanted back. */
        val kw: Float,
        val kh: Float,
        val x: List<Int>,
        val y: List<Int>,
        /** Milliseconds from each point to the next; the first is 0. */
        val ms: List<Int>,
        /** The words in front, nearest last; at most two, and only words. */
        val prev: List<String>,
        val cands: List<Candidate>,
        /** The word the swipe wrote. */
        val word: String,
        val out: String,
        /** The word that was meant, when the user said so. */
        val meant: String? = null,
    )

    @Serializable
    class Board(
        val type: String = "board",
        val board: Long,
        /** [GlideBoard.id]: the arrangement of the letters. */
        val layout: String,
        /** `[code, centre x, centre y, width, height]` per key, in key sizes. */
        val keys: List<List<Float>>,
    )

    private val json = Json { encodeDefaults = true; explicitNulls = false }

    /** The size of a letter key of [board]: what its coordinates are measured in. */
    fun keySizeOf(board: GlideBoard): Pair<Float, Float> {
        val letter = board.codes.indices.firstOrNull { Character.isLetter(board.codes[it]) } ?: 0
        return if (board.codes.isEmpty()) 1f to 1f else board.width[letter].coerceAtLeast(1f) to board.height[letter].coerceAtLeast(1f)
    }

    /** The keys of [board] in key sizes — the same text for the same keyboard at the same proportions. */
    fun geometryOf(board: GlideBoard): String {
        val (kw, kh) = keySizeOf(board)
        fun r(value: Float) = (value * 100f).roundToInt() / 100f
        return json.encodeToString(
            board.codes.indices.map { i ->
                listOf(board.codes[i].toFloat(), r(board.centerX[i] / kw), r(board.centerY[i] / kh), r(board.width[i] / kw), r(board.height[i] / kh))
            },
        )
    }

    fun boardLine(row: Long, layout: String, geometry: String): String =
        json.encodeToString(Board(board = row, layout = layout, keys = json.decodeFromString(geometry)))

    /**
     * The line for [swipe], which wrote [word] after [anchor] and came to [outcome]. [boardRow] is where
     * its board is stored. Words that [LearningGate] does not take for words are left out: the ones in
     * front are dropped, a candidate that is not a word is not listed, and a [meant] that is not a word
     * is not said. Null when [word] itself is not one — then there is nothing to write down.
     */
    fun swipeLine(
        swipe: GlideSwipe,
        boardRow: Long,
        time: Long,
        lang: String,
        word: String,
        anchor: String,
        outcome: Outcome,
        meant: String?,
    ): String? {
        if (!LearningGate.admits(LearningGate.Form.WORD, word)) return null
        val (kw, kh) = keySizeOf(swipe.board)
        fun steps(values: IntArray): List<Int> = List(values.size) { if (it == 0) values[0] else values[it] - values[it - 1] }
        val xs = IntArray(swipe.xs.size) { (swipe.xs[it] / kw * UNITS_PER_KEY).roundToInt() }
        val ys = IntArray(swipe.ys.size) { (swipe.ys[it] / kh * UNITS_PER_KEY).roundToInt() }
        return json.encodeToString(
            Swipe(
                t = time, lang = lang, board = boardRow, kw = kw, kh = kh,
                x = steps(xs), y = steps(ys), ms = steps(swipe.times),
                prev = wordsBefore(anchor),
                // A candidate comes from the dictionaries, the user's own included, and what is in those
                    // is not all words: the same test as for every other word that is written down.
                cands = swipe.candidates.filter { LearningGate.admits(LearningGate.Form.WORD, it.word) }.take(MAX_CANDIDATES).map {
                    Candidate(it.word, it.score, it.shape, it.location, it.ends, it.frequency, it.afterOne, it.afterTwo, it.usage, it.followed, it.corrected)
                },
                word = word,
                out = outcome.label,
                meant = meant?.let { LearningGate.normalize(LearningGate.Form.WORD, it) },
            ),
        )
    }

    /** The last two words of [anchor] that stand in one sentence with what follows — nearest last. */
    internal fun wordsBefore(anchor: String): List<String> {
        val out = ArrayList<String>(2)
        var rest = anchor
        while (out.size < 2) {
            val word = GlideLearning.previousWordOf(rest)
            // A word that begins where the anchor does may be the tail of a longer one.
            if (word.length == rest.length && anchor.length >= GlideCorrectionTracker.ANCHOR_LENGTH) break
            val admitted = LearningGate.normalize(LearningGate.Form.WORD, word) ?: break
            out.add(0, admitted)
            rest = rest.dropLast(word.length)
            if (!rest.endsWith(' ')) break
            rest = rest.dropLast(1)
        }
        return out
    }

    /** [line] with its row number in front, as it is exported. */
    fun withId(id: Long, line: String): String = "{\"id\":$id," + line.substring(1)

    fun pack(line: String): ByteArray {
        val bytes = line.toByteArray(Charsets.UTF_8)
        val deflater = Deflater(Deflater.BEST_COMPRESSION, true)
        deflater.setInput(bytes)
        deflater.finish()
        val out = ByteArrayOutputStream(bytes.size / 2 + 16)
        val buffer = ByteArray(1024)
        while (!deflater.finished()) out.write(buffer, 0, deflater.deflate(buffer))
        deflater.end()
        return out.toByteArray()
    }

    fun unpack(data: ByteArray): String {
        val inflater = Inflater(true)
        inflater.setInput(data)
        val out = ByteArrayOutputStream(data.size * 3)
        val buffer = ByteArray(2048)
        while (!inflater.finished()) {
            val read = inflater.inflate(buffer)
            if (read == 0 && (inflater.needsInput() || inflater.needsDictionary())) break
            out.write(buffer, 0, read)
        }
        inflater.end()
        return out.toString(Charsets.UTF_8.name())
    }
}
