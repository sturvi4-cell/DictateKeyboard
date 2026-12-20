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

import android.app.KeyguardManager
import android.content.Context
import android.text.InputType
import dev.patrickgold.florisboard.app.FlorisPreferenceModel
import dev.patrickgold.florisboard.dictate.overlay.BubbleApps
import dev.patrickgold.florisboard.dictate.overlay.DictateAccessibilityService
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * Personal fork: "voice only" — the keyboard stays the selected input method but is not drawn, and the
 * floating button is the only thing a text field brings up.
 *
 * **Whether the keyboard is held back right now is decided here and nowhere else.** The keyboard service
 * asks before it shows itself, and the floating button asks the same object whether a field has to wait
 * for a keyboard that will not come. Neither repeats a condition of its own.
 *
 * The rule has one purpose beyond the switch itself: nobody may be left without a way to type. So the
 * mode only counts while the floating button can actually take over. Whenever it cannot, the keyboard
 * comes up as if the mode were off, and the stored switch is left alone, so the mode is back by itself
 * once the button is.
 */
object VoiceOnlyMode {

    /**
     * Whether the keyboard is held back.
     *
     * [modeOn] is the stored switch. [buttonEnabled] and [serviceRunning] are the floating button being
     * switched on and its accessibility service actually running: without either there is no button.
     * [deviceLocked] is the keyguard being up, where the next thing typed is a PIN. [allowedInApp] is the
     * floating button's own per-app filter: an app the button stays out of gets the keyboard.
     * [secureField] is a password field, which is typed and never dictated.
     */
    fun hidesKeyboard(
        modeOn: Boolean,
        buttonEnabled: Boolean,
        serviceRunning: Boolean,
        deviceLocked: Boolean,
        allowedInApp: Boolean,
        secureField: Boolean,
    ): Boolean = modeOn && buttonEnabled && serviceRunning && !deviceLocked && allowedInApp && !secureField

    /**
     * [hidesKeyboard] for the field that has [inputType], in the app [appPackage], read from the live
     * state of the phone.
     *
     * The floating button passes no input type: it asks about the app, not the field. That loses nothing,
     * because a password field brings the keyboard, and a keyboard on screen is all its own rule waits for.
     */
    fun hidesKeyboardNow(
        context: Context,
        prefs: FlorisPreferenceModel,
        appPackage: String?,
        inputType: Int = InputType.TYPE_NULL,
    ): Boolean = hidesKeyboard(
        modeOn = prefs.dictate.voiceOnlyMode.get(),
        buttonEnabled = prefs.dictate.floatingButtonEnabled.get(),
        serviceRunning = DictateAccessibilityService.running.value,
        deviceLocked = isDeviceLocked(context),
        allowedInApp = BubbleApps.allows(
            scope = prefs.dictate.floatingButtonAppScope.get(),
            selected = prefs.dictate.floatingButtonApps.get().toSet(),
            pkg = appPackage,
        ),
        secureField = isSecureInputType(inputType),
    )

    private val _holdingBack = MutableStateFlow(false)

    /**
     * Whether the keyboard is, right now, held back for a field that is open: [hidesKeyboardNow] as the
     * keyboard answered it for that very field, password or not, and false once it has given the field
     * its keyboard after all. What appears only *in place of* the keyboard — the edit buttons beside the
     * floating button — shows while this is true.
     */
    val holdingBack: StateFlow<Boolean> = _holdingBack.asStateFlow()

    /** The keyboard service saying whether it holds itself back for the field open now. */
    fun reportHolding(holding: Boolean) {
        _holdingBack.value = holding
    }

    /**
     * Whether a focused field still has to wait for an on-screen keyboard before the floating button
     * comes up for it. That is the button's "only while a keyboard is open" choice ([showWhen]), and it
     * cannot hold where this mode keeps the keyboard away: the button would wait for something that is
     * not coming, and the field would be left with neither.
     */
    fun fieldWaitsForKeyboard(
        showWhen: DictateFloatingButtonShowWhen,
        context: Context,
        prefs: FlorisPreferenceModel,
        appPackage: String?,
    ): Boolean = showWhen.keyboardRequired && !hidesKeyboardNow(context, prefs, appPackage)

    /**
     * Whether switching the mode on would hide the keyboard that is open on a field with [inputType]:
     * there is a floating button to hand over to, and the field is not a password. The keyboard's own
     * "hide keyboard" chip is only offered while this holds, so it is never a chip that does nothing.
     */
    fun canTakeOver(buttonEnabled: Boolean, serviceRunning: Boolean, inputType: Int): Boolean = hidesKeyboard(
        modeOn = true,
        buttonEnabled = buttonEnabled,
        serviceRunning = serviceRunning,
        deviceLocked = false,
        allowedInApp = true,
        secureField = isSecureInputType(inputType),
    )

    /**
     * Emits whenever something [hidesKeyboardNow] reads has changed, so the keyboard can ask again. The
     * keyguard and the field are not in it: both are asked afresh each time a field wants the keyboard.
     */
    fun changes(prefs: FlorisPreferenceModel): Flow<Any> = combine(
        prefs.dictate.voiceOnlyMode.asFlow(),
        prefs.dictate.floatingButtonEnabled.asFlow(),
        DictateAccessibilityService.running,
        prefs.dictate.floatingButtonAppScope.asFlow(),
        prefs.dictate.floatingButtonApps.asFlow(),
    ) { mode, enabled, running, scope, apps -> listOf(mode, enabled, running, scope, apps) }
        .distinctUntilChanged()

    /** Whether [inputType] is a password field of any kind: text, web, visible or numeric. */
    fun isSecureInputType(inputType: Int): Boolean {
        val variation = inputType and InputType.TYPE_MASK_VARIATION
        return when (inputType and InputType.TYPE_MASK_CLASS) {
            InputType.TYPE_CLASS_TEXT ->
                variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                    variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD ||
                    variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            InputType.TYPE_CLASS_NUMBER -> variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
            else -> false
        }
    }

    private fun isDeviceLocked(context: Context): Boolean = runCatching {
        (context.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager).isKeyguardLocked
    }.getOrDefault(false)
}
