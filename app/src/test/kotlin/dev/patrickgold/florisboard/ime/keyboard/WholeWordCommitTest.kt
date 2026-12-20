/*
 * Copyright (C) 2026 DevEmperor (Dictate)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package dev.patrickgold.florisboard.ime.keyboard

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * A word written whole — by a swipe, or by a tap on the strip — is not a typed word, and the correction
 * a space applies is for typed words only.
 */
class WholeWordCommitTest {

    @Test
    fun `a swiped word is not corrected by the space after it`() {
        assertFalse(mayAutoCorrectAtWordEnd(composing = "все", wholeWordCommit = "все"))
    }

    @Test
    fun `a word picked off the strip after a swipe is not corrected either`() {
        // The swipe wrote `был`, the tap replaced it with `было`; the space that follows ends `было`.
        assertFalse(mayAutoCorrectAtWordEnd(composing = "было", wholeWordCommit = "было"))
    }

    @Test
    fun `a letter typed onto it makes it a typed word again`() {
        assertTrue(mayAutoCorrectAtWordEnd(composing = "былоо", wholeWordCommit = "было"))
        assertTrue(mayAutoCorrectAtWordEnd(composing = "был", wholeWordCommit = "было"))
    }

    @Test
    fun `typed words are corrected as before`() {
        assertTrue(mayAutoCorrectAtWordEnd(composing = "превет", wholeWordCommit = null))
        // Nothing composed: the candidate, if any, belongs to no word that was written whole.
        assertTrue(mayAutoCorrectAtWordEnd(composing = "", wholeWordCommit = "было"))
    }
}
