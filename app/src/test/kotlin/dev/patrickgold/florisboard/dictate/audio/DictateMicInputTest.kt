/*
 * Copyright (C) 2026 DevEmperor (Dictate)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package dev.patrickgold.florisboard.dictate.audio

import android.media.AudioDeviceInfo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The microphone choice: its cycle, what it pins the recorder to, and what the old switch becomes. */
class DictateMicInputTest {

    private val phone = AudioDeviceInfo.TYPE_BUILTIN_MIC
    private val wired = AudioDeviceInfo.TYPE_WIRED_HEADSET
    private val usb = AudioDeviceInfo.TYPE_USB_HEADSET

    @Test
    fun `the chip cycles auto, phone, headset and back`() {
        assertEquals(DictateMicInput.PHONE, DictateMicInput.AUTO.next())
        assertEquals(DictateMicInput.HEADSET, DictateMicInput.PHONE.next())
        assertEquals(DictateMicInput.AUTO, DictateMicInput.HEADSET.next())
    }

    @Test
    fun `only the headset choice opens a Bluetooth link`() {
        assertTrue(DictateMicInput.HEADSET.wantsBluetooth)
        assertFalse(DictateMicInput.AUTO.wantsBluetooth)
        assertFalse(DictateMicInput.PHONE.wantsBluetooth)
    }

    @Test
    fun `auto leaves the routing to Android`() {
        assertNull(DictateMicInput.AUTO.preferredDeviceType(listOf(phone, wired)))
    }

    @Test
    fun `phone pins the built-in microphone even beside a headset`() {
        assertEquals(phone, DictateMicInput.PHONE.preferredDeviceType(listOf(wired, phone)))
        assertNull(DictateMicInput.PHONE.preferredDeviceType(listOf(wired)))
    }

    @Test
    fun `headset pins a wired one before a USB one, and nothing when there is none`() {
        assertEquals(wired, DictateMicInput.HEADSET.preferredDeviceType(listOf(phone, usb, wired)))
        assertEquals(usb, DictateMicInput.HEADSET.preferredDeviceType(listOf(phone, usb)))
        assertNull(DictateMicInput.HEADSET.preferredDeviceType(listOf(phone)))
    }

    @Test
    fun `the old Bluetooth switch keeps its meaning`() {
        assertEquals(DictateMicInput.HEADSET, DictateMicInput.fromUseBluetoothMic("true"))
        assertEquals(DictateMicInput.AUTO, DictateMicInput.fromUseBluetoothMic("false"))
        assertEquals(DictateMicInput.AUTO, DictateMicInput.fromUseBluetoothMic(""))
    }
}
