/*
 * Copyright (C) 2026 DevEmperor (Dictate)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package dev.patrickgold.florisboard.ime.text.gestures

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dev.patrickgold.florisboard.ime.dictionary.GlideTraceStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Lets the swipes be exported from a computer, without touching the phone:
 *
 *     adb shell am broadcast -n net.devemperor.dictate/dev.patrickgold.florisboard.ime.text.gestures.GlideTraceExportReceiver
 *
 * Declared with `android.permission.DUMP`, which the shell has and no installed app can get, so this is
 * for whoever holds the cable and nobody else. It writes a file where the settings button does and
 * says which: the result code is the number of swipes in it, the result data its path.
 */
class GlideTraceExportReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val export = runCatching { GlideTraceStore.exportPending(context) }.getOrNull()
                pending.resultCode = export?.count ?: 0
                pending.resultData = export?.file?.absolutePath ?: "nothing new to export"
            } finally {
                pending.finish()
            }
        }
    }
}
