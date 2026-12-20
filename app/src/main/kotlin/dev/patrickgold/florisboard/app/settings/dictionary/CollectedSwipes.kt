/*
 * Copyright (C) 2026 DevEmperor (Dictate)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package dev.patrickgold.florisboard.app.settings.dictionary

import android.text.format.Formatter
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.patrickgold.florisboard.R
import dev.patrickgold.florisboard.app.settings.search.settingsSearchAnchor
import dev.patrickgold.florisboard.ime.dictionary.GlideTraceStore
import dev.patrickgold.jetpref.datastore.ui.Preference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.florisboard.lib.compose.stringRes

/** What is kept of the user's swipes right now. */
private class Kept(val swipes: Long, val bytes: Long, val exportFiles: Int, val exportBytes: Long)

@Composable
private fun keptSwipes(refresh: Int): Kept? {
    val context = LocalContext.current
    var kept by remember { mutableStateOf<Kept?>(null) }
    LaunchedEffect(refresh) {
        kept = withContext(Dispatchers.IO) {
            runCatching {
                val (files, bytes) = GlideTraceStore.exports(context)
                Kept(GlideTraceStore.count(context), GlideTraceStore.sizeBytes(context), files, bytes)
            }.getOrNull()
        }
    }
    return kept
}

/**
 * The one button that removes the collected swipes, with the question it asks first. Nothing else in
 * the app deletes them — not "forget learned words", not a restore, not the keyboard on its own.
 */
@Composable
fun DeleteCollectedSwipesButton(modifier: Modifier = Modifier, onDeleted: () -> Unit = {}) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var confirm by remember { mutableStateOf(false) }
    TextButton(modifier = modifier, onClick = { confirm = true }) {
        Text(stringRes(R.string.settings__collected_swipes__delete))
    }
    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text(stringRes(R.string.settings__collected_swipes__delete)) },
            text = { Text(stringRes(R.string.settings__collected_swipes__delete_confirm)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirm = false
                        scope.launch {
                            runCatching { GlideTraceStore.deleteAll(context) }
                            onDeleted()
                        }
                    },
                ) { Text(stringRes(R.string.settings__collected_swipes__delete)) }
            },
            dismissButton = {
                TextButton(onClick = { confirm = false }) { Text(stringRes(R.string.action__cancel)) }
            },
        )
    }
}

/**
 * On the learned words screen: says that the swipes kept for training are a separate thing which
 * "Forget everything" leaves alone, and puts their own delete button right there. Nothing when no swipe
 * is kept.
 */
@Composable
fun CollectedSwipesNote(modifier: Modifier = Modifier) {
    var refresh by remember { mutableIntStateOf(0) }
    val kept = keptSwipes(refresh) ?: return
    if (kept.swipes == 0L && kept.exportFiles == 0) return
    Column(modifier = modifier) {
        Text(
            text = stringRes(R.string.settings__collected_swipes__separate, "count" to kept.swipes),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        DeleteCollectedSwipesButton(modifier = Modifier.align(Alignment.End), onDeleted = { refresh++ })
    }
}

/** How many swipes are kept and how much room they take, with what can be done about it. */
@Composable
fun CollectedSwipesPreference() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var refresh by remember { mutableIntStateOf(0) }
    var open by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val kept = keptSwipes(refresh)
    val exported = stringRes(R.string.settings__collected_swipes__exported)
    val nothingNew = stringRes(R.string.settings__collected_swipes__nothing_new)

    Preference(
        modifier = Modifier.settingsSearchAnchor("pref__dictionary__collected_swipes__label"),
        title = stringRes(R.string.pref__dictionary__collected_swipes__label),
        summary = kept?.let {
            stringRes(
                R.string.pref__dictionary__collected_swipes__summary,
                "count" to it.swipes, "size" to Formatter.formatShortFileSize(context, it.bytes),
            )
        },
        onClick = {
            message = null
            open = true
        },
    )

    if (open) {
        AlertDialog(
            onDismissRequest = { open = false },
            title = { Text(stringRes(R.string.pref__dictionary__collected_swipes__label)) },
            text = {
                Column {
                    Text(stringRes(R.string.settings__collected_swipes__about))
                    if (kept != null && kept.exportFiles > 0) {
                        Text(
                            modifier = Modifier.padding(top = 8.dp),
                            text = stringRes(
                                R.string.settings__collected_swipes__exports,
                                "count" to kept.exportFiles, "size" to Formatter.formatShortFileSize(context, kept.exportBytes),
                            ),
                        )
                    }
                    message?.let { Text(modifier = Modifier.padding(top = 8.dp), text = it) }
                }
            },
            confirmButton = {
                Column(horizontalAlignment = Alignment.End) {
                    TextButton(
                        onClick = {
                            scope.launch {
                                val export = runCatching { GlideTraceStore.exportPending(context) }.getOrNull()
                                message = export?.let { "$exported ${it.count} → ${it.file.absolutePath}" } ?: nothingNew
                                refresh++
                            }
                        },
                    ) { Text(stringRes(R.string.settings__collected_swipes__export)) }
                    if (kept != null && kept.exportFiles > 0) {
                        TextButton(
                            onClick = {
                                scope.launch {
                                    runCatching { GlideTraceStore.deleteExports(context) }
                                    message = null
                                    refresh++
                                }
                            },
                        ) { Text(stringRes(R.string.settings__collected_swipes__delete_exports)) }
                    }
                    DeleteCollectedSwipesButton(onDeleted = {
                        message = null
                        refresh++
                    })
                    TextButton(onClick = { open = false }) { Text(stringRes(R.string.action__done)) }
                }
            },
        )
    }
}
