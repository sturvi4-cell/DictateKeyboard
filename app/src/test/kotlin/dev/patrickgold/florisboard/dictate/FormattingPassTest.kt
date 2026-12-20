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

import dev.patrickgold.florisboard.dictate.data.prompts.DictatePromptDefaults
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Which formatting pass follows a recording, and what the "gender only" one is allowed to ask for. */
class FormattingPassTest {

    @Test
    fun `the full pass runs as before while the switch is off`() {
        assertEquals(FormattingPass.FULL, FormattingPass.of(genderOnly = false, autoFormatting = true, genderSet = false))
        assertEquals(FormattingPass.FULL, FormattingPass.of(genderOnly = false, autoFormatting = false, genderSet = true))
        assertEquals(FormattingPass.NONE, FormattingPass.of(genderOnly = false, autoFormatting = false, genderSet = false))
    }

    @Test
    fun `gender only overrules auto-formatting`() {
        assertEquals(
            FormattingPass.GENDER_ONLY,
            FormattingPass.of(genderOnly = true, autoFormatting = true, genderSet = true),
        )
    }

    @Test
    fun `gender only without a gender asks for nothing`() {
        assertEquals(FormattingPass.NONE, FormattingPass.of(genderOnly = true, autoFormatting = true, genderSet = false))
    }

    @Test
    fun `only the full pass carries the formatting rules`() {
        assertTrue(FormattingPass.FULL.appliesFormattingRules(autoFormatting = true))
        assertFalse(FormattingPass.FULL.appliesFormattingRules(autoFormatting = false))
        assertFalse(FormattingPass.GENDER_ONLY.appliesFormattingRules(autoFormatting = true))
        assertFalse(FormattingPass.NONE.appliesFormattingRules(autoFormatting = true))
    }

    @Test
    fun `the gender only request holds the gender, the rules and the transcript, and none of the formatting prompt`() {
        val request = DictatePromptDefaults.buildGenderOnlyPrompt("The speaker is female.", "Russian", "я пришел")
        assertTrue(request.startsWith("The speaker is female."))
        assertTrue(request.contains(DictatePromptDefaults.GENDER_ONLY_RULES))
        assertTrue(request.contains("Language hint: Russian"))
        assertTrue(request.endsWith("Transcript:\nя пришел"))
        assertFalse(request.contains(DictatePromptDefaults.AUTO_FORMATTING_PROMPT))
    }

    @Test
    fun `an echoed gender only request is recognised, a transcript is not`() {
        assertTrue(DictatePromptDefaults.looksLikeGenderOnlyPrompt(DictatePromptDefaults.GENDER_ONLY_RULES))
        assertFalse(DictatePromptDefaults.looksLikeGenderOnlyPrompt("я пришла домой"))
    }
}
