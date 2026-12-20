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

/**
 * Whether the floating button is shrunk to its small dot right now — the whole rule, in one place.
 *
 * Personal fork. The old rule was a timer: 3.5 s after the last touch the button dimmed, whatever the
 * user was doing. With voice-only mode the button is the keyboard, so it dims by *situation*:
 *
 * - While an editable field is focused the button is wanted and never dims on its own.
 * - Scrolling the content underneath dims it at once — the user is reading, not dictating — and it comes
 *   back when the scrolling stops, but only if a field is focused. With no field there is nothing to
 *   dictate into, and it stays a dot until the user touches it or a field gets focus.
 * - With no field and nothing going on it dims after a long idle ([IDLE_NO_FIELD_MS]).
 * - It never dims while it is busy (recording, transcribing, rewording) or while one of its own menus
 *   or the answer card is open, and not at all when the user switched auto-dim off.
 *
 * The controller feeds this the live signals and applies the answer; it holds no dim condition of its own.
 */
object BubbleDimPolicy {

    /** How long the button stays fully visible with no field focused and nothing happening. */
    const val IDLE_NO_FIELD_MS = 20_000L

    /** How long without a scroll event counts as "scrolling has stopped". */
    const val SCROLL_QUIET_MS = 1_000L

    data class Inputs(
        /** The `floatingButtonAutoDim` switch. */
        val autoDimEnabled: Boolean,
        /** The state machine is idle and the button is on screen (not recording, transcribing, …). */
        val idleShown: Boolean,
        /** The hold menu or the answer card is open. */
        val overlayOpen: Boolean,
        /** An editable field holds focus. */
        val fieldFocused: Boolean,
        /** The foreground app scrolled less than [SCROLL_QUIET_MS] ago. */
        val scrolling: Boolean,
        /** The content scrolled since the user last woke the button or a field took over. */
        val scrolledSinceWake: Boolean,
        /** Time since the last touch, field interaction or wake. */
        val idleMs: Long,
    )

    fun shouldDim(i: Inputs): Boolean {
        if (!i.autoDimEnabled || !i.idleShown || i.overlayOpen) return false
        if (i.scrolling) return true
        if (i.fieldFocused) return false
        if (i.scrolledSinceWake) return true
        return i.idleMs >= IDLE_NO_FIELD_MS
    }

    /**
     * How long until [shouldDim] can change *by itself* (the clock alone), or null if only an event can
     * change it. Used to arm exactly one timer instead of polling.
     */
    fun nextCheckInMs(i: Inputs): Long? {
        if (shouldDim(i)) return null
        if (!i.autoDimEnabled || !i.idleShown || i.overlayOpen || i.fieldFocused || i.scrolling) return null
        if (i.scrolledSinceWake) return null
        return (IDLE_NO_FIELD_MS - i.idleMs).coerceAtLeast(0L)
    }
}
