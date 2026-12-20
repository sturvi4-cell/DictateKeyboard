/*
 * Copyright (C) 2026 DevEmperor (Dictate)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package dev.patrickgold.florisboard.dictate.edit

import android.os.SystemClock
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.inputmethod.InputConnection
import dev.patrickgold.florisboard.dictate.overlay.DictateAccessibilityService

/**
 * Personal fork: the one way an edit asked for outside the keyboard reaches the focused field.
 *
 * The buttons beside the floating button live in the accessibility service; the field's input connection
 * belongs to the keyboard, which in voice-only mode is bound to the field though it draws nothing. So the
 * keyboard service leaves its connection here while a field is open, and an edit goes through it. Only
 * when there is none does the accessibility service do the edit itself, on the node.
 */
object FieldEditChannel {

    /** The keyboard's connection to the field that is open now, or null when it has none. */
    @Volatile
    private var imeConnection: (() -> InputConnection?)? = null

    /** The keyboard service, as it comes up: [connection] answers null whenever no field is open. */
    fun attachIme(connection: () -> InputConnection?) {
        imeConnection = connection
    }

    /** The keyboard service going away. */
    fun detachIme() {
        imeConnection = null
    }

    /**
     * A backspace: the selection goes, or one [step] in front of the cursor. Returns whether the field
     * was reached at all — a cursor at the start of the field is reached and has nothing to lose.
     */
    fun backspace(step: FieldEdit.Step): Boolean {
        val connection = runCatching { imeConnection?.invoke() }.getOrNull()
        if (connection != null && runCatching { backspace(connection, step) }.getOrDefault(false)) return true
        return DictateAccessibilityService.backspace(step)
    }

    /**
     * The backspace through an input connection. The field is read afresh each time rather than from
     * what the keyboard remembers of it: with no keyboard on screen, text arrives in the field from
     * dictation and from the user's own selecting, and only the field knows all of it.
     */
    private fun backspace(connection: InputConnection, step: FieldEdit.Step): Boolean {
        if (!connection.getSelectedText(0).isNullOrEmpty()) {
            connection.beginBatchEdit()
            connection.finishComposingText()
            val done = connection.commitText("", 1)
            connection.endBatchEdit()
            return done
        }
        val length = connection.getTextBeforeCursor(READ_WINDOW, 0)?.let { FieldEdit.backspaceLength(it, step) } ?: 0
        // A field that will not say what is in front of its cursor (a terminal, a game, a remote
        // desktop) gets the key itself, which is all it understands anyway.
        if (length == 0) return sendDelete(connection)
        connection.beginBatchEdit()
        connection.finishComposingText()
        val done = connection.deleteSurroundingText(length, 0)
        connection.endBatchEdit()
        return done
    }

    private fun sendDelete(connection: InputConnection): Boolean {
        val now = SystemClock.uptimeMillis()
        fun event(action: Int) = KeyEvent(
            now, now, action, KeyEvent.KEYCODE_DEL, 0, 0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0,
            KeyEvent.FLAG_SOFT_KEYBOARD or KeyEvent.FLAG_KEEP_TOUCH_MODE,
        )
        return connection.sendKeyEvent(event(KeyEvent.ACTION_DOWN)) && connection.sendKeyEvent(event(KeyEvent.ACTION_UP))
    }

    /** Enough to hold the longest word and any emoji sequence; the field is asked for no more. */
    private const val READ_WINDOW = 256
}
