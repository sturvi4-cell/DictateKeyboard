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

/**
 * Personal fork: which microphone a recording listens to. One setting, shared by the prompt row's chip
 * and the recording settings. It replaces the "Bluetooth microphone" switch, which was the [HEADSET]
 * half of this choice and nothing else.
 */
enum class DictateMicInput {
    /** Whatever Android routes a recording to by itself. No Bluetooth link is opened for it. */
    AUTO,

    /** The phone's built-in microphone, even with a headset plugged in or connected. */
    PHONE,

    /**
     * A headset: Bluetooth first, then a wired or USB one. With none connected the recording falls back
     * to the phone and says so.
     */
    HEADSET;

    /** The next choice in the chip's cycle: auto, phone, headset, and round again. */
    fun next(): DictateMicInput = when (this) {
        AUTO -> PHONE
        PHONE -> HEADSET
        HEADSET -> AUTO
    }

    /** Whether a Bluetooth headset's microphone should be opened for the recording. */
    val wantsBluetooth: Boolean
        get() = this == HEADSET

    /**
     * The kind of input device the recorder should be pinned to, out of the [available] device types,
     * or null to leave the routing to Android. Asked once the Bluetooth route is out of the question:
     * either it was not wanted, or no Bluetooth headset is there.
     */
    fun preferredDeviceType(available: Collection<Int>): Int? = when (this) {
        AUTO -> null
        PHONE -> AudioDeviceInfo.TYPE_BUILTIN_MIC.takeIf { it in available }
        HEADSET -> WIRED_HEADSET_TYPES.firstOrNull { it in available }
    }

    companion object {
        private val WIRED_HEADSET_TYPES = listOf(
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_USB_HEADSET,
        )

        /**
         * The value the old `dictate__use_bluetooth_mic` switch stood for, from its raw stored form. On
         * was "record through the headset"; off, or anything unreadable, the default.
         */
        fun fromUseBluetoothMic(rawValue: String): DictateMicInput = if (rawValue == "true") HEADSET else AUTO
    }
}
