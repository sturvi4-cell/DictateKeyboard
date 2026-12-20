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

import dev.patrickgold.florisboard.ime.text.keyboard.TextKey
import java.util.IdentityHashMap

/**
 * The keys a swipe was made over, as they lay at that moment: a copy, so that it still says where the
 * keys were after the keyboard has been turned or resized.
 */
class GlideBoard internal constructor(keys: List<TextKey>, private val keyMap: GlideKeyMap) {
    val codes = IntArray(keys.size) { keys[it].glideCode() }
    val centerX = FloatArray(keys.size) { keys[it].visibleBounds.center.x }
    val centerY = FloatArray(keys.size) { keys[it].visibleBounds.center.y }
    val width = FloatArray(keys.size) { keys[it].visibleBounds.width }
    val height = FloatArray(keys.size) { keys[it].visibleBounds.height }
    private val indexOf = IdentityHashMap<TextKey, Int>().also { map -> keys.forEachIndexed { i, key -> map[key] = i } }

    /**
     * Names the arrangement of the letters, whatever size they are drawn at: the same in portrait and
     * landscape and at any keyboard height, different for another layout. What is learned about where
     * the finger passes a key is kept under this.
     */
    val id: String = codes.indices
        .filter { codes[it] > ' '.code }
        .sortedWith(compareBy({ centerY[it] }, { centerX[it] }))
        .joinToString(",") { codes[it].toString() }
        .hashCode().toUInt().toString(16)

    /**
     * The keys a swipe of [word] passes, as indices into this board — a letter the layout cannot type
     * left out, a key passed twice in a row counted once.
     */
    fun keysOf(word: String): IntArray {
        val out = ArrayList<Int>(word.length)
        for (char in word) {
            val index = keyMap.keysFor(char).firstOrNull()?.let { indexOf[it] } ?: continue
            if (out.lastOrNull() != index) out.add(index)
        }
        return out.toIntArray()
    }
}

/** One swipe as it happened: where the finger went, over which keys, and what the classifier made of it. */
class GlideSwipe internal constructor(
    val board: GlideBoard,
    /** The finger's path in pixels, thinned as the classifier keeps it. */
    val xs: FloatArray,
    val ys: FloatArray,
    /** Milliseconds from the first point to each point. */
    val times: IntArray,
    /** What the swipe could be, likeliest first. */
    val candidates: List<Candidate>,
) {
    /** A word the swipe could be, with every part of its score. */
    class Candidate(
        val word: String,
        /** The whole of it, in nats; higher is likelier. */
        val score: Float,
        /** Distance from the word's path by shape and by place, in standard deviations. */
        val shape: Float,
        val location: Float,
        /** Distance of the swipe's two ends from the word's, in key widths, squared and summed. */
        val ends: Float,
        /** The word's stored frequency, 0..255. */
        val frequency: Float,
        /** Sightings after the word in front, and after the two in front, in the context tables. */
        val afterOne: Long,
        val afterTwo: Long,
        /** This user's own: uses of the word, sightings after the word in front, and corrections into it. */
        val usage: Float,
        val followed: Int,
        val corrected: Float,
    )

    /** Where the finger passed the keys of a word, relative to their centres. */
    class Passes(
        val codes: IntArray,
        /** Right of the centre, in key widths. */
        val dx: FloatArray,
        /** Below the centre, in key heights. */
        val dy: FloatArray,
    )

    /**
     * Where this swipe passed each key of [word], taking it that [word] is what was swiped; null when
     * the swipe does not look like that word at all — some key of it is more than [MAX_MISS] keys away
     * from anywhere the finger went in its turn.
     *
     * The first key is where the finger came down and the last where it left. The keys between are
     * given, in order, the points of the path nearest to them — the assignment with the least total
     * distance. For a key the finger slid straight across that says how far to the side it passed and
     * nothing about along the way, which makes the average a cautious estimate rather than a wrong one.
     */
    fun passesOf(word: String): Passes? {
        val keys = board.keysOf(word)
        val n = xs.size
        val m = keys.size
        if (m < 2 || n < 2) return null
        val infinity = Float.POSITIVE_INFINITY
        // cost[j * n + i]: the least total distance with key j at point i and the keys before it placed.
        val cost = FloatArray(m * n) { infinity }
        val from = IntArray(m * n)
        fun distance(j: Int, i: Int): Float {
            val dx = (xs[i] - board.centerX[keys[j]]) / board.width[keys[j]]
            val dy = (ys[i] - board.centerY[keys[j]]) / board.height[keys[j]]
            return dx * dx + dy * dy
        }
        cost[0] = distance(0, 0)
        for (j in 1 until m) {
            var best = infinity
            var bestAt = 0
            for (i in 0 until n) {
                val before = cost[(j - 1) * n + i]
                if (before < best) {
                    best = before
                    bestAt = i
                }
                if (best == infinity) continue
                cost[j * n + i] = best + distance(j, i)
                from[j * n + i] = bestAt
            }
        }
        if (cost[m * n - 1] == infinity) return null
        val dx = FloatArray(m)
        val dy = FloatArray(m)
        var at = n - 1
        for (j in m - 1 downTo 0) {
            val key = keys[j]
            dx[j] = (xs[at] - board.centerX[key]) / board.width[key]
            dy[j] = (ys[at] - board.centerY[key]) / board.height[key]
            if (kotlin.math.abs(dx[j]) > MAX_MISS || kotlin.math.abs(dy[j]) > MAX_MISS) return null
            at = from[j * n + at]
        }
        return Passes(IntArray(m) { board.codes[keys[it]] }, dx, dy)
    }

    companion object {
        /** A key missed by more than this, in key sizes, was not the key that was meant. */
        const val MAX_MISS = 1.0f
    }
}
