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

import dev.patrickgold.florisboard.ime.nlp.latin.WordLearningGate
import dev.patrickgold.florisboard.ime.text.gestures.GlidePersonal
import java.util.concurrent.ConcurrentHashMap

/**
 * One language's swipe learning as the classifier reads it: built once from the stored rows, with the
 * decay already applied, and asked a few thousand questions per swipe.
 *
 * Pure — the rows go in and nothing else — so the tests can hand it rows that were never in a database
 * and measure exactly what the keyboard will do with them.
 */
class GlidePersonalData internal constructor(
    /** `wrong` → the words it was corrected into, each with its decayed count per word in front. */
    private val corrections: Map<String, List<Correction>>,
    /** Word → its decayed count of uses. Counted up in place as the user writes ([used]). */
    private val usage: ConcurrentHashMap<String, Float>,
) {
    internal class Correction(val intended: String, val total: Float, val afterPrev: Map<String, Float>)

    val isEmpty: Boolean get() = corrections.isEmpty() && usage.isEmpty()

    /** One more use of [key], counted here without reading the rows again. */
    internal fun used(key: String) {
        usage.merge(key, 1f) { old, one -> old + one }
    }

    /** The hashes of the words corrected away from, sorted. */
    private val correctedHashes: IntArray = corrections.keys.map { it.hashCode() }.sorted().toIntArray()

    /**
     * The view of this for one swipe: [fold] is the language's folding — [caseOnly] when it does no more
     * than write a word small — and [prev] the folded word in front of the cursor ("" for none).
     */
    fun forSwipe(prev: String, caseOnly: Boolean, fold: (String) -> String): GlidePersonal =
        Swipe(this, prev, caseOnly, fold)

    private class Swipe(
        private val data: GlidePersonalData,
        private val prev: String,
        private val caseOnly: Boolean,
        private val fold: (String) -> String,
    ) : GlidePersonal {
        override val hasCorrections: Boolean get() = data.corrections.isNotEmpty()

        override fun correctionsOf(word: String): List<GlidePersonal.Correction> {
            // Asked for every candidate of every swipe, and the answer is nearly always "none": a look
            // at the word's hash — which a string keeps — settles that without touching the table.
            if (caseOnly && word.isNotEmpty() && !word[0].isUpperCase() &&
                java.util.Arrays.binarySearch(data.correctedHashes, word.hashCode()) < 0
            ) {
                return emptyList()
            }
            val rows = data.corrections[keyOf(word)] ?: return emptyList()
            return rows.map { row ->
                GlidePersonal.Correction(
                    intended = row.intended,
                    strength = GlidePersonal.correctionStrength(row.total, row.afterPrev[prev] ?: 0f),
                )
            }
        }

        /**
         * Asked for every candidate of every swipe, and nearly every one of them is written small
         * already: where folding is no more than that, such a word is its own key and is not copied.
         */
        override fun keyOf(word: String): String {
            if (caseOnly && word.none { it.isUpperCase() }) return word
            return fold(word).let { if (it == word) word else it }
        }

        override fun usage(word: String): Float {
            if (data.usage.isEmpty()) return 0f
            // The word as it stands first: it nearly always is its own key, and then nothing is scanned.
            if (caseOnly) data.usage[word]?.let { return it }
            val key = keyOf(word)
            return if (key === word) 0f else data.usage[key] ?: 0f
        }

        override fun equals(other: Any?) = other is Swipe && other.data === data && other.prev == prev
        override fun hashCode() = 31 * System.identityHashCode(data) + prev.hashCode()
    }

    companion object {
        internal fun of(
            confusions: List<GlideConfusionEntry>,
            usage: List<WordUsageEntry>,
            now: Long,
        ): GlidePersonalData {
            val used = ConcurrentHashMap<String, Float>(usage.size * 2 + 16)
            for (row in usage) used[row.key] = WordLearningGate.decayedScore(row.count, row.lastUsed, now).toFloat()
            val corrections = HashMap<String, List<Correction>>()
            for ((wrong, rows) in confusions.groupBy { it.wrong }) {
                corrections[wrong] = rows.groupBy { it.intended }.map { (intended, same) ->
                    val afterPrev = HashMap<String, Float>()
                    var total = 0f
                    for (row in same) {
                        val score = WordLearningGate.decayedScore(row.count, row.lastUsed, now).toFloat()
                        total += score
                        if (row.prev.isNotEmpty()) afterPrev[row.prev] = (afterPrev[row.prev] ?: 0f) + score
                    }
                    Correction(intended, total, afterPrev)
                }
            }
            return GlidePersonalData(corrections, used)
        }
    }
}
