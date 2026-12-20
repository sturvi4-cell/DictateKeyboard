/*
 * Copyright (C) 2026 DevEmperor (Dictate)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package dev.patrickgold.florisboard.dictate

/**
 * Personal fork: what the formatting pass that follows a recording is asked to do. Decided in [of] and
 * nowhere else, so the two-call path, the single-call path and the "will a rewording follow" question
 * cannot drift apart.
 */
enum class FormattingPass {
    /** No request at all: the transcript goes in as it was heard. */
    NONE,

    /** The auto-formatting rules, when they are switched on, plus the speaker's gender when one is set. */
    FULL,

    /** Only the speaker's first-person gendered forms; everything else is left exactly as transcribed. */
    GENDER_ONLY;

    /** Whether the auto-formatting rules themselves are part of this pass. */
    fun appliesFormattingRules(autoFormatting: Boolean): Boolean = this == FULL && autoFormatting

    companion object {
        /**
         * [genderOnly] is the experiment's switch, [autoFormatting] the auto-formatting setting and
         * [genderSet] whether a speaker gender is chosen. With the switch on and no gender there is
         * nothing left to ask a model for, so nothing is asked.
         */
        fun of(genderOnly: Boolean, autoFormatting: Boolean, genderSet: Boolean): FormattingPass = when {
            genderOnly -> if (genderSet) GENDER_ONLY else NONE
            autoFormatting || genderSet -> FULL
            else -> NONE
        }
    }
}
