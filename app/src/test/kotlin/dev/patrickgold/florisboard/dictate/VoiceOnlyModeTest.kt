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

import android.text.InputType
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The one rule that decides whether the keyboard is held back. What matters most is the other direction:
 * every case in which the floating button cannot take over has to bring the keyboard, or the user is left
 * with a text field and nothing to type into it with.
 */
class VoiceOnlyModeTest {

    private fun hides(
        modeOn: Boolean = true,
        buttonEnabled: Boolean = true,
        serviceRunning: Boolean = true,
        deviceLocked: Boolean = false,
        allowedInApp: Boolean = true,
        secureField: Boolean = false,
    ) = VoiceOnlyMode.hidesKeyboard(modeOn, buttonEnabled, serviceRunning, deviceLocked, allowedInApp, secureField)

    @Test
    fun `the keyboard is held back when the mode is on and the button can take over`() {
        assertTrue(hides())
    }

    @Test
    fun `the keyboard shows while the mode is off`() {
        assertFalse(hides(modeOn = false))
    }

    @Test
    fun `the keyboard shows whenever there is no button to take over`() {
        assertFalse(hides(buttonEnabled = false))
        assertFalse(hides(serviceRunning = false))
        assertFalse(hides(allowedInApp = false))
    }

    @Test
    fun `the keyboard shows on the lock screen and in a password field`() {
        assertFalse(hides(deviceLocked = true))
        assertFalse(hides(secureField = true))
    }

    @Test
    fun `the mode can only be entered with a button to hand over to`() {
        val text = InputType.TYPE_CLASS_TEXT
        assertTrue(VoiceOnlyMode.canTakeOver(buttonEnabled = true, serviceRunning = true, inputType = text))
        assertFalse(VoiceOnlyMode.canTakeOver(buttonEnabled = false, serviceRunning = true, inputType = text))
        assertFalse(VoiceOnlyMode.canTakeOver(buttonEnabled = true, serviceRunning = false, inputType = text))
    }

    @Test
    fun `the mode is not offered in a password field, where the keyboard would stay`() {
        assertFalse(
            VoiceOnlyMode.canTakeOver(
                buttonEnabled = true,
                serviceRunning = true,
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
            ),
        )
    }

    @Test
    fun `every kind of password field counts as secure`() {
        val text = InputType.TYPE_CLASS_TEXT
        assertTrue(VoiceOnlyMode.isSecureInputType(text or InputType.TYPE_TEXT_VARIATION_PASSWORD))
        assertTrue(VoiceOnlyMode.isSecureInputType(text or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD))
        assertTrue(VoiceOnlyMode.isSecureInputType(text or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD))
        assertTrue(
            VoiceOnlyMode.isSecureInputType(
                InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD,
            ),
        )
    }

    @Test
    fun `ordinary fields are not secure`() {
        assertFalse(VoiceOnlyMode.isSecureInputType(InputType.TYPE_NULL))
        assertFalse(VoiceOnlyMode.isSecureInputType(InputType.TYPE_CLASS_TEXT))
        assertFalse(
            VoiceOnlyMode.isSecureInputType(
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            ),
        )
        assertFalse(VoiceOnlyMode.isSecureInputType(InputType.TYPE_CLASS_NUMBER))
        // The same bits as a numeric password, in a class where they mean a date.
        assertFalse(
            VoiceOnlyMode.isSecureInputType(
                InputType.TYPE_CLASS_DATETIME or InputType.TYPE_DATETIME_VARIATION_DATE,
            ),
        )
    }
}
