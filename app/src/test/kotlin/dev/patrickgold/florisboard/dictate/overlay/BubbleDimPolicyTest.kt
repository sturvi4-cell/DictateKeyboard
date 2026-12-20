/*
 * Copyright (C) 2026 DevEmperor (Dictate)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package dev.patrickgold.florisboard.dictate.overlay

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** When the floating button shrinks to its dot (personal fork: dimming by situation, not by a short timer). */
class BubbleDimPolicyTest {

    private fun inputs(
        autoDim: Boolean = true,
        idleShown: Boolean = true,
        overlayOpen: Boolean = false,
        field: Boolean = false,
        scrolling: Boolean = false,
        scrolled: Boolean = false,
        idleMs: Long = 0L,
    ) = BubbleDimPolicy.Inputs(autoDim, idleShown, overlayOpen, field, scrolling, scrolled, idleMs)

    @Test
    fun focusedFieldNeverDimsOnItsOwn() {
        assertFalse(BubbleDimPolicy.shouldDim(inputs(field = true, idleMs = 10 * 60_000L)))
        assertNull(BubbleDimPolicy.nextCheckInMs(inputs(field = true)))
    }

    @Test
    fun scrollingDimsAtOnce_evenWithFocusedField() {
        assertTrue(BubbleDimPolicy.shouldDim(inputs(scrolling = true, scrolled = true)))
        assertTrue(BubbleDimPolicy.shouldDim(inputs(field = true, scrolling = true, scrolled = true)))
    }

    @Test
    fun scrollEndWithFocusedFieldWakes() {
        assertFalse(BubbleDimPolicy.shouldDim(inputs(field = true, scrolling = false, scrolled = true)))
    }

    @Test
    fun scrollEndWithoutFieldStaysDimmed() {
        assertTrue(BubbleDimPolicy.shouldDim(inputs(field = false, scrolling = false, scrolled = true, idleMs = 0L)))
        assertNull(BubbleDimPolicy.nextCheckInMs(inputs(scrolled = true)))
    }

    @Test
    fun idleWithoutFieldDimsAfterTwentySeconds() {
        assertFalse(BubbleDimPolicy.shouldDim(inputs(idleMs = BubbleDimPolicy.IDLE_NO_FIELD_MS - 1)))
        assertTrue(BubbleDimPolicy.shouldDim(inputs(idleMs = BubbleDimPolicy.IDLE_NO_FIELD_MS)))
        assertEquals(15_000L, BubbleDimPolicy.nextCheckInMs(inputs(idleMs = 5_000L)))
        // Already dimmed: nothing left to wait for (no zero-delay timer loop).
        assertNull(BubbleDimPolicy.nextCheckInMs(inputs(idleMs = 30_000L)))
    }

    @Test
    fun neverDimsWhileBusyOrWithMenuOpen() {
        val worst = inputs(scrolling = true, scrolled = true, idleMs = 60_000L)
        assertFalse(BubbleDimPolicy.shouldDim(worst.copy(idleShown = false)))
        assertFalse(BubbleDimPolicy.shouldDim(worst.copy(overlayOpen = true)))
        assertNull(BubbleDimPolicy.nextCheckInMs(inputs(idleShown = false)))
    }

    @Test
    fun switchOffMeansNeverDims() {
        assertFalse(BubbleDimPolicy.shouldDim(inputs(autoDim = false, scrolling = true, scrolled = true, idleMs = 60_000L)))
    }

    @Test
    fun touchResetsTheIdleClock() {
        // A wake clears scrolledSinceWake and restarts the idle clock: awake again, dims 20 s later.
        assertFalse(BubbleDimPolicy.shouldDim(inputs(scrolled = false, idleMs = 0L)))
    }
}
