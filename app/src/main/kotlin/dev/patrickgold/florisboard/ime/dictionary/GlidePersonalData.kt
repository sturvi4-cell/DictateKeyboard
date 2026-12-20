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
) {
    internal class Correction(val intended: String, val total: Float, val afterPrev: Map<String, Float>)

    val isEmpty: Boolean get() = corrections.isEmpty()

    /**
     * The view of this for one swipe: [fold] is the language's folding, [prev] the folded word in front
     * of the cursor ("" for none).
     */
    fun forSwipe(prev: String, fold: (String) -> String): GlidePersonal = Swipe(this, prev, fold)

    private class Swipe(
        private val data: GlidePersonalData,
        private val prev: String,
        private val fold: (String) -> String,
    ) : GlidePersonal {
        override val hasCorrections: Boolean get() = data.corrections.isNotEmpty()

        override fun correctionsOf(word: String): List<GlidePersonal.Correction> {
            val rows = data.corrections[fold(word)] ?: return emptyList()
            return rows.map { row ->
                GlidePersonal.Correction(
                    intended = row.intended,
                    strength = GlidePersonal.correctionStrength(row.total, row.afterPrev[prev] ?: 0f),
                )
            }
        }

        override fun keyOf(word: String): String = fold(word)

        override fun equals(other: Any?) = other is Swipe && other.data === data && other.prev == prev
        override fun hashCode() = 31 * System.identityHashCode(data) + prev.hashCode()
    }

    companion object {
        val EMPTY = GlidePersonalData(emptyMap())

        internal fun of(confusions: List<GlideConfusionEntry>, now: Long): GlidePersonalData {
            if (confusions.isEmpty()) return EMPTY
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
            return GlidePersonalData(corrections)
        }
    }
}
