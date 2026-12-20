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

import kotlin.math.ln

/**
 * What this user's own swipes have taught the keyboard, as [StatisticalGlideTypingClassifier] asks for
 * it while ranking one swipe. Two of these that are equal answer alike, so the classifier can tell
 * whether what it ranked a moment ago still holds.
 *
 * Everything here is a nudge. The path of the swipe stays the main witness; what was learned decides
 * between words the path cannot tell apart, which is where a swipe goes wrong.
 */
interface GlidePersonal {
    /** A word the user meant when the keyboard wrote another, with how sure that is, 0..1. */
    class Correction(val intended: String, val strength: Float)

    /** Whether any correction is known at all — asked once per swipe, to skip the rest. */
    val hasCorrections: Boolean get() = false

    /** The words [word] has been corrected into, in the form [keyOf] gives. */
    fun correctionsOf(word: String): List<Correction> = emptyList()

    /**
     * How often the user has written [word] and left it standing — a decayed count, so last year's
     * favourite does not outweigh this month's.
     */
    fun usage(word: String): Float = 0f

    /** The form the learning is keyed by — the language's folding of [word]. */
    fun keyOf(word: String): String = word

    companion object {
        /**
         * How sure a correction is, from how often it was made: [total] times in all, [afterPrev] of them
         * after the very word that stands in front of the cursor now. Both are decayed counts, so an old
         * correction fades instead of standing for ever.
         *
         * A logarithm, because the second correction of the same pair says much more than the tenth; and
         * capped at 1, because past [SURE_COUNT] there is nothing left to be surer of. One correction
         * comes to about a quarter. The same word in front counts [CONTEXT_FACTOR] times: `был` for `было`
         * after `это` is a statement about that phrase first and about the two words second.
         */
        fun correctionStrength(total: Float, afterPrev: Float): Float {
            val evidence = total + (CONTEXT_FACTOR - 1f) * afterPrev
            if (evidence <= 0f) return 0f
            return (ln(1f + evidence) / ln(1f + SURE_COUNT)).coerceAtMost(1f)
        }

        const val SURE_COUNT = 12f
        const val CONTEXT_FACTOR = 3f
    }
}
