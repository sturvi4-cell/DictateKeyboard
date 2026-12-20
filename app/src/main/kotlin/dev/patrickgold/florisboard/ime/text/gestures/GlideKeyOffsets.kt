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

/**
 * Where one user's finger passes the keys of one layout, relative to their centres — in key widths and
 * heights, so that it holds for the keyboard at any size and either way up.
 *
 * Nobody swipes through the middle of the keys. A thumb comes down a little below what it aims at, the
 * hand that holds the phone pulls the far side of the keyboard towards itself, and each person does it
 * their own way and the same way every time. The classifier compares a swipe with a path through the
 * centres; this is the correction to those centres.
 *
 * Per key, the mean of where confirmed swipes passed it: a plain average for the first [WINDOW] passes
 * and a moving one after, so that a change of grip is followed. What is [applied] is that mean pulled
 * towards the mean over the whole keyboard — strongly for a key seen a few times, hardly for one seen
 * hundreds of times — and never more than [MAX_OFFSET] of a key, and nothing at all before
 * [MIN_SAMPLES] passes have been seen.
 */
class GlideKeyOffsets {
    /** What is known about one key: passes seen, and their mean offset. */
    class Key(var n: Int, var dx: Float, var dy: Float)

    private val keys = HashMap<Int, Key>()

    @Volatile
    private var current: Applied? = null

    /** The keys with what is known about each, for storing. */
    fun snapshot(): Map<Int, Key> = synchronized(keys) { keys.mapValues { Key(it.value.n, it.value.dx, it.value.dy) } }

    /** Puts back what was stored. */
    fun restore(code: Int, n: Int, dx: Float, dy: Float) = synchronized(keys) {
        keys[code] = Key(n, dx, dy)
        current = null
    }

    /** The finger passed the key [code] this far right of and below its centre. */
    fun add(code: Int, dx: Float, dy: Float) = synchronized(keys) {
        val key = keys.getOrPut(code) { Key(0, 0f, 0f) }
        key.n++
        val share = 1f / minOf(key.n, WINDOW)
        key.dx += (dx - key.dx) * share
        key.dy += (dy - key.dy) * share
        current = null
    }

    /** The offsets to swipe by now; null while too little has been seen. The same object until something is added. */
    fun applied(): Applied? = current ?: synchronized(keys) {
        val total = keys.values.sumOf { it.n }
        if (total < MIN_SAMPLES) return null
        var allX = 0f
        var allY = 0f
        for (key in keys.values) {
            allX += key.dx * key.n
            allY += key.dy * key.n
        }
        allX /= total
        allY /= total
        val codes = keys.keys.sorted().toIntArray()
        fun bound(value: Float) = value.coerceIn(-MAX_OFFSET, MAX_OFFSET)
        Applied(
            codes = codes,
            dx = FloatArray(codes.size) { keys.getValue(codes[it]).let { key -> bound((key.dx * key.n + allX * PRIOR) / (key.n + PRIOR)) } },
            dy = FloatArray(codes.size) { keys.getValue(codes[it]).let { key -> bound((key.dy * key.n + allY * PRIOR) / (key.n + PRIOR)) } },
            elsewhereX = bound(allX),
            elsewhereY = bound(allY),
        ).also { current = it }
    }

    /** Offsets as the classifier reads them. Never changes; a new one is made when more is learned. */
    class Applied internal constructor(
        private val codes: IntArray,
        private val dx: FloatArray,
        private val dy: FloatArray,
        /** The offset of a key nothing is known about: that of the keyboard as a whole. */
        private val elsewhereX: Float,
        private val elsewhereY: Float,
    ) {
        /** How far right of its centre the key [code] is passed, in key widths. */
        fun dx(code: Int): Float = java.util.Arrays.binarySearch(codes, code).let { if (it >= 0) dx[it] else elsewhereX }

        /** How far below its centre, in key heights. */
        fun dy(code: Int): Float = java.util.Arrays.binarySearch(codes, code).let { if (it >= 0) dy[it] else elsewhereY }
    }

    companion object {
        /** No correction is made before this many key passes — some thirty words — have been seen. */
        const val MIN_SAMPLES = 150

        /** Passes after which a key's mean follows the newer ones rather than all of them. */
        const val WINDOW = 200

        /** How many passes the keyboard's own mean counts for against a key's. */
        const val PRIOR = 30f

        /** The most a key's centre is moved, as a share of the key. */
        const val MAX_OFFSET = 0.3f
    }
}
