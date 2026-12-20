/*
 * Copyright (C) 2021-2025 The FlorisBoard Contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package dev.patrickgold.florisboard.app.settings.dictionary

import android.text.format.Formatter
import androidx.compose.material3.AlertDialog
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
import androidx.compose.ui.platform.LocalContext
import dev.patrickgold.florisboard.ime.dictionary.GlideTraceStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.ui.Modifier
import dev.patrickgold.florisboard.R
import dev.patrickgold.florisboard.app.settings.search.settingsSearchAnchor
import dev.patrickgold.florisboard.app.LocalNavController
import dev.patrickgold.florisboard.app.Routes
import dev.patrickgold.florisboard.lib.compose.FlorisScreen
import dev.patrickgold.jetpref.datastore.ui.Preference
import dev.patrickgold.jetpref.datastore.ui.SwitchPreference
import org.florisboard.lib.compose.stringRes

@Composable
fun DictionaryScreen() = FlorisScreen {
    title = stringRes(R.string.settings__dictionary__title)
    previewFieldVisible = true

    val navController = LocalNavController.current

    content {
        SwitchPreference(
            prefs.dictionary.enableSystemUserDictionary,
            modifier = Modifier.settingsSearchAnchor("pref__dictionary__enable_system_user_dictionary__label"),
            title = stringRes(R.string.pref__dictionary__enable_system_user_dictionary__label),
            summary = stringRes(R.string.pref__dictionary__enable_system_user_dictionary__summary),
        )
        Preference(
            modifier = Modifier.settingsSearchAnchor("pref__dictionary__manage_system_user_dictionary__label"),
            title = stringRes(R.string.pref__dictionary__manage_system_user_dictionary__label),
            summary = stringRes(R.string.pref__dictionary__manage_system_user_dictionary__summary),
            onClick = { navController.navigate(Routes.Settings.UserDictionary(UserDictionaryType.SYSTEM)) },
            enabledIf = { prefs.dictionary.enableSystemUserDictionary isEqualTo true },
        )
        SwitchPreference(
            prefs.dictionary.enableFlorisUserDictionary,
            modifier = Modifier.settingsSearchAnchor("pref__dictionary__enable_internal_user_dictionary__label"),
            title = stringRes(R.string.pref__dictionary__enable_internal_user_dictionary__label),
            summary = stringRes(R.string.pref__dictionary__enable_internal_user_dictionary__summary),
        )
        Preference(
            modifier = Modifier.settingsSearchAnchor("pref__dictionary__manage_floris_user_dictionary__label"),
            title = stringRes(R.string.pref__dictionary__manage_floris_user_dictionary__label),
            summary = stringRes(R.string.pref__dictionary__manage_floris_user_dictionary__summary),
            onClick = { navController.navigate(Routes.Settings.UserDictionary(UserDictionaryType.FLORIS)) },
            enabledIf = { prefs.dictionary.enableFlorisUserDictionary isEqualTo true },
        )
        // Issue #318. The switch hangs off the internal dictionary rather than standing alone, because
        // promotion writes into exactly that dictionary — with it off, a learned word could never graduate
        // and the feature would half-work in a way nobody could diagnose.
        SwitchPreference(
            prefs.suggestion.learnTypedWords,
            modifier = Modifier.settingsSearchAnchor("pref__dictionary__learn_typed_words__label"),
            title = stringRes(R.string.pref__dictionary__learn_typed_words__label),
            summary = stringRes(R.string.pref__dictionary__learn_typed_words__summary),
            enabledIf = { prefs.dictionary.enableFlorisUserDictionary isEqualTo true },
        )
        Preference(
            modifier = Modifier.settingsSearchAnchor("pref__dictionary__manage_learned_words__label"),
            title = stringRes(R.string.pref__dictionary__manage_learned_words__label),
            summary = stringRes(R.string.pref__dictionary__manage_learned_words__summary),
            onClick = { navController.navigate(Routes.Settings.LearnedWords) },
        )
        // The swipes kept for training (tools/glide-traces). Beside the learned words because it is the
        // same promise — what you write stays on this device — and hangs off the same switch.
        SwitchPreference(
            prefs.glide.collectTraces,
            modifier = Modifier.settingsSearchAnchor("pref__dictionary__collect_swipes__label"),
            title = stringRes(R.string.pref__dictionary__collect_swipes__label),
            summary = stringRes(R.string.pref__dictionary__collect_swipes__summary),
            enabledIf = { prefs.suggestion.learnTypedWords isEqualTo true },
        )
        CollectedSwipesPreference()
    }
}

/** How many swipes are kept and how much room they take, with the two things that can be done about it. */
@Composable
private fun CollectedSwipesPreference() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var kept by remember { mutableStateOf<Pair<Long, Long>?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    var open by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(refresh) {
        kept = withContext(Dispatchers.IO) {
            runCatching { GlideTraceStore.count(context) to GlideTraceStore.sizeBytes(context) }.getOrNull()
        }
    }
    val exported = stringRes(R.string.settings__collected_swipes__exported)
    val nothingNew = stringRes(R.string.settings__collected_swipes__nothing_new)

    Preference(
        modifier = Modifier.settingsSearchAnchor("pref__dictionary__collected_swipes__label"),
        title = stringRes(R.string.pref__dictionary__collected_swipes__label),
        summary = kept?.let { (count, bytes) ->
            stringRes(
                R.string.pref__dictionary__collected_swipes__summary,
                "count" to count, "size" to Formatter.formatShortFileSize(context, bytes),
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
            text = { Text(message ?: stringRes(R.string.settings__collected_swipes__about)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        scope.launch {
                            val export = runCatching { GlideTraceStore.exportPending(context) }.getOrNull()
                            message = export?.let { "$exported\n${it.count} → ${it.file.absolutePath}" } ?: nothingNew
                            refresh++
                        }
                    },
                ) { Text(stringRes(R.string.settings__collected_swipes__export)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = true }) {
                    Text(stringRes(R.string.settings__collected_swipes__delete))
                }
            },
        )
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(stringRes(R.string.settings__collected_swipes__delete)) },
            text = { Text(stringRes(R.string.settings__collected_swipes__delete_confirm)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmDelete = false
                        open = false
                        scope.launch {
                            runCatching { GlideTraceStore.deleteAll(context) }
                            refresh++
                        }
                    },
                ) { Text(stringRes(R.string.settings__collected_swipes__delete)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) { Text(stringRes(R.string.action__cancel)) }
            },
        )
    }
}
