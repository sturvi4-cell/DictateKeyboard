/*
 * Copyright (C) 2026 DevEmperor (Dictate)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package dev.patrickgold.florisboard.dictate.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.filled.Female
import androidx.compose.material.icons.filled.FormatClear
import androidx.compose.material.icons.filled.HeadsetMic
import androidx.compose.material.icons.filled.KeyboardHide
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.TextFormat
import androidx.compose.material.icons.filled.Male
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Wc
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ShortText
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.Spellcheck
import androidx.compose.material.icons.filled.Translate
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.patrickgold.florisboard.FlorisImeService
import dev.patrickgold.florisboard.R
import dev.patrickgold.florisboard.app.FlorisPreferenceStore
import dev.patrickgold.jetpref.datastore.model.collectAsState
import dev.patrickgold.florisboard.dictate.DictateController
import dev.patrickgold.florisboard.editorInstance
import dev.patrickgold.florisboard.dictate.VoiceOnlyMode
import dev.patrickgold.florisboard.dictate.audio.DictateMicInput
import dev.patrickgold.florisboard.dictate.overlay.DictateAccessibilityService
import dev.patrickgold.florisboard.dictate.data.prompts.PromptIcon
import dev.patrickgold.florisboard.dictate.data.prompts.PromptModel
import dev.patrickgold.florisboard.dictate.data.prompts.snippetBody
import dev.patrickgold.florisboard.ime.input.LocalInputFeedbackController
import dev.patrickgold.florisboard.ime.keyboard.FlorisImeSizing
import dev.patrickgold.florisboard.ime.theme.FlorisImeUi
import org.florisboard.lib.compose.stringRes
import org.florisboard.lib.snygg.ui.SnyggIcon
import org.florisboard.lib.snygg.ui.SnyggRow
import org.florisboard.lib.snygg.ui.SnyggText

/**
 * Personal fork: the size of a chip in the always-on prompt row, in one place for every chip in it.
 *
 * The chips are icons only, and were about 55 dp apart: most of that was air. They are now about 30 dp
 * apart, so close to twice as many fit before the row scrolls. What makes a chip easy to hit is kept: its
 * height, which fills the row, and an icon of the same size as before.
 */
private object PromptRowChip {
    val iconSize = 18.dp

    /** Beside the icon, inside the pill. The theme's own padding is already around it. */
    val iconSidePadding = 1.dp

    /** Only height: the pill is as tall as the row lets it be, which is what a thumb aims at. */
    val tapPadding = PaddingValues(vertical = 5.dp)

    /**
     * The theme puts a margin around every tile, which left a wide gap between two chips. Part of it is
     * given back on each side, leaving a narrow gap.
     */
    private val trimmedMargin = 3.dp

    val modifier: Modifier = Modifier.layout { measurable, constraints ->
        val placeable = measurable.measure(constraints)
        val trim = trimmedMargin.roundToPx()
        layout((placeable.width - 2 * trim).coerceAtLeast(0), placeable.height) {
            placeable.place(-trim, 0)
        }
    }
}

/** Matches the themed `smartbar-action-tile` shape (`rounded-corner(20%)`) for the highlight ring. */
private val ChipShape = RoundedCornerShape(percent = 20)

/**
 * How much of the user's accent colour washes over a highlighted chip. It is the one colour a theme
 * cannot control on this strip, so the high-contrast pair (#387) is measured against it at both
 * extremes the user can pick — see `HighContrastThemeTest`. Changing it changes that guarantee.
 */
const val HIGHLIGHT_WASH_ALPHA = 0.22f

/**
 * The contextual prompt chip strip shown in the Smartbar's center area, in place of the candidates,
 * while there is an active text selection and rewording is enabled (roadmap 4.3). Each chip runs the
 * matching prompt via [DictateController.applyPrompt] on the current selection (or, for free prompts,
 * generates from the instruction and replaces it). Horizontally scrollable so any number of prompts
 * fits. Used only in the PANEL layout mode; the ROW mode shows [DictatePromptRow] above the Smartbar.
 */
@Composable
fun DictatePromptStrip(
    prompts: List<PromptModel>,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scrollState = rememberScrollState()
    SnyggRow(
        elementName = FlorisImeUi.SmartbarSharedActionsRow.elementName,
        modifier = modifier
            .fillMaxSize()
            .horizontalScroll(scrollState)
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        prompts.forEach { prompt ->
            DictatePromptChip(
                icon = dictatePromptIcon(prompt),
                text = prompt.name.orEmpty(),
                onClick = { DictateController.applyPrompt(context, prompt) },
                onLongClick = { editPromptInSettings(prompt) },
                modifier = Modifier.padding(horizontal = 3.dp),
            )
        }
    }
}

/**
 * The always-on rewording prompt row (ROW layout mode): a horizontally scrollable strip pinned above
 * the Smartbar, so every prompt is one tap away without opening a panel. The live-prompt chip is the
 * first (leftmost) entry, followed by the user's saved prompts.
 *
 * Behavior depends on the dictation state:
 *  - idle: tapping a prompt reword-applies it immediately (live chip records a spoken instruction);
 *  - recording/transcribing: tapping a prompt *queues* it (toggle) to be applied in tap order once the
 *    transcript is ready, and the queued chips are highlighted in the accent color.
 */
@Composable
fun DictatePromptRow(
    prompts: List<PromptModel>,
    modifier: Modifier = Modifier,
    rows: Int = 1,
) {
    val context = LocalContext.current
    val inputFeedbackController = LocalInputFeedbackController.current
    val dictateState by DictateController.state.collectAsState()
    val pending by DictateController.pendingPrompts.collectAsState()
    val livePromptActive by DictateController.livePromptActive.collectAsState()
    val isCapturing = dictateState is DictateController.UiState.Recording ||
        dictateState is DictateController.UiState.Transcribing
    // Every chip in this row takes its size from [PromptRowChip], so they stay one size.

    val liveChip: @Composable () -> Unit = {
        DictateLivePromptChip(
            onClick = { DictateController.startLivePrompt(context) },
            modifier = PromptRowChip.modifier,
            tapPadding = PromptRowChip.tapPadding,
            iconSize = PromptRowChip.iconSize,
            iconOnlySidePadding = PromptRowChip.iconSidePadding,
            // Compact row: show only the voice icon to leave more width for the saved-prompt chips.
            iconOnly = true,
            // Accent-highlight it while its recording runs (tap again to stop — startLivePrompt toggles).
            highlighted = livePromptActive,
        )
    }
    // Personal fork: the speaker's gender for rewording — tap cycles off → male → female.
    val prefs by FlorisPreferenceStore
    val gender by prefs.dictate.speakerGender.collectAsState()
    val genderChip: @Composable () -> Unit = {
        DictatePromptChip(
            icon = when (gender) {
                DictateController.GENDER_MALE -> Icons.Default.Male
                DictateController.GENDER_FEMALE -> Icons.Default.Female
                else -> Icons.Default.Wc
            },
            text = stringRes(
                when (gender) {
                    DictateController.GENDER_MALE -> R.string.dictate__speaker_gender_male
                    DictateController.GENDER_FEMALE -> R.string.dictate__speaker_gender_female
                    else -> R.string.dictate__speaker_gender_off
                },
            ),
            onClick = {
                inputFeedbackController.keyPress()
                DictateController.cycleSpeakerGender()
            },
            modifier = PromptRowChip.modifier,
            tapPadding = PromptRowChip.tapPadding,
            iconSize = PromptRowChip.iconSize,
            iconOnlySidePadding = PromptRowChip.iconSidePadding,
            highlighted = gender.isNotEmpty(),
            iconOnly = true,
        )
    }
    // Personal fork, an experiment: the formatting pass after a recording — the full one, or one that
    // changes the speaker's gender and nothing else. Highlighted while it is "gender only".
    val formattingGenderOnly by prefs.dictate.formattingGenderOnly.collectAsState()
    val formattingChip: @Composable () -> Unit = {
        DictatePromptChip(
            icon = if (formattingGenderOnly) Icons.Default.FormatClear else Icons.Default.TextFormat,
            text = stringRes(
                if (formattingGenderOnly) R.string.dictate__formatting_mode_gender_only
                else R.string.dictate__formatting_mode_full,
            ),
            onClick = {
                inputFeedbackController.keyPress()
                DictateController.toggleFormattingGenderOnly()
            },
            modifier = PromptRowChip.modifier,
            tapPadding = PromptRowChip.tapPadding,
            iconSize = PromptRowChip.iconSize,
            iconOnlySidePadding = PromptRowChip.iconSidePadding,
            highlighted = formattingGenderOnly,
            iconOnly = true,
        )
    }
    // Personal fork: which microphone the next recording listens to — tap cycles auto → phone → headset.
    val micInput by prefs.dictate.micInput.collectAsState()
    val micInputChip: @Composable () -> Unit = {
        DictatePromptChip(
            icon = when (micInput) {
                DictateMicInput.AUTO -> Icons.Default.Mic
                DictateMicInput.PHONE -> Icons.Default.PhoneAndroid
                DictateMicInput.HEADSET -> Icons.Default.HeadsetMic
            },
            text = stringRes(
                when (micInput) {
                    DictateMicInput.AUTO -> R.string.dictate__mic_input_chip_auto
                    DictateMicInput.PHONE -> R.string.dictate__mic_input_chip_phone
                    DictateMicInput.HEADSET -> R.string.dictate__mic_input_chip_headset
                },
            ),
            onClick = {
                inputFeedbackController.keyPress()
                DictateController.cycleMicInput()
            },
            modifier = PromptRowChip.modifier,
            tapPadding = PromptRowChip.tapPadding,
            iconSize = PromptRowChip.iconSize,
            iconOnlySidePadding = PromptRowChip.iconSidePadding,
            highlighted = micInput != DictateMicInput.AUTO,
            iconOnly = true,
        )
    }
    // Personal fork: voice-only mode — hides the keyboard and leaves the floating button. Offered only
    // while there is a button to hand over to; the way back is the button's hold menu.
    val floatingButtonEnabled by prefs.dictate.floatingButtonEnabled.collectAsState()
    val floatingButtonRunning by DictateAccessibilityService.running.collectAsState()
    // Not in a password field: the keyboard stays there, so the chip would seem to do nothing.
    val editorInstance by context.editorInstance()
    val editorInfo by editorInstance.activeInfoFlow.collectAsState()
    val voiceOnlyChip: @Composable () -> Unit = {
        if (VoiceOnlyMode.canTakeOver(floatingButtonEnabled, floatingButtonRunning, editorInfo.inputAttributes.raw)) {
            DictatePromptChip(
                icon = Icons.Default.KeyboardHide,
                text = stringRes(R.string.dictate__voice_only_hide_keyboard),
                onClick = {
                    inputFeedbackController.keyPress()
                    DictateController.setVoiceOnlyMode(true)
                },
                modifier = PromptRowChip.modifier,
                tapPadding = PromptRowChip.tapPadding,
                iconSize = PromptRowChip.iconSize,
                iconOnlySidePadding = PromptRowChip.iconSidePadding,
                iconOnly = true,
            )
        }
    }
    val promptChip: @Composable (PromptModel) -> Unit = { prompt ->
        DictatePromptChip(
            icon = dictatePromptIcon(prompt),
            text = prompt.name.orEmpty(),
            onClick = {
                // While a recording/transcription is in flight, queue the prompt instead of applying it;
                // otherwise apply it right away. Queuing is a silent state change, so give a haptic tick.
                if (prompt.icon == PromptIcon.VOICE_TRANSLATE) {
                    DictateController.startVoicePrompt(context, prompt)
                } else if (isCapturing) {
                    inputFeedbackController.keyPress()
                    DictateController.togglePendingPrompt(prompt)
                } else {
                    DictateController.applyPrompt(context, prompt)
                }
            },
            onLongClick = { editPromptInSettings(prompt) },
            modifier = PromptRowChip.modifier,
            tapPadding = PromptRowChip.tapPadding,
            iconSize = PromptRowChip.iconSize,
            iconOnlySidePadding = PromptRowChip.iconSidePadding,
            highlighted = pending.any { it.id == prompt.id },
            // Personal fork: the row shows icons only, the name stays as the accessibility label.
            iconOnly = true,
            badge = dictatePromptBadge(prompt),
        )
    }

    // One shared scroll state so the (optional) second row scrolls together with the first — it's really
    // one strip that happens to wrap onto two lines (#194), not two independently-scrolling rows.
    val scrollState = rememberScrollState()
    if (rows >= 2) {
        // Reading order stays left-to-right: the live chip + first half on the top line, the rest below;
        // both lines share the one horizontal scroll.
        val half = (prompts.size + 1) / 2
        Column(
            modifier = modifier
                .fillMaxWidth()
                .horizontalScroll(scrollState)
                .padding(horizontal = 4.dp),
        ) {
            Row(modifier = Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                liveChip()
                genderChip()
                formattingChip()
                micInputChip()
                voiceOnlyChip()
                prompts.take(half).forEach { promptChip(it) }
            }
            Row(modifier = Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                prompts.drop(half).forEach { promptChip(it) }
            }
        }
    } else {
        SnyggRow(
            elementName = FlorisImeUi.SmartbarSharedActionsRow.elementName,
            modifier = modifier
                .fillMaxWidth()
                .height(FlorisImeSizing.smartbarHeight * 1.25f)
                .horizontalScroll(scrollState)
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            liveChip()
            genderChip()
            formattingChip()
            micInputChip()
            voiceOnlyChip()
            prompts.forEach { promptChip(it) }
        }
    }
}

/**
 * Long-pressing a saved prompt chip jumps straight to that prompt's editor in the settings app by
 * deep-linking to the prompts screen with the prompt id as a route argument, so the screen opens that
 * prompt's editor directly.
 */
internal fun editPromptInSettings(prompt: PromptModel) {
    FlorisImeService.launchSettings("settings/dictate/prompts?editPromptId=${prompt.id}")
}

/**
 * A single rewording prompt chip: a themed rounded pill (reusing the Smartbar action-tile element so
 * it inherits the active theme) with a small leading icon, a gap, the label and some trailing room.
 * Shared by the contextual strip, the always-on row and the prompt panel so the styling stays in sync.
 *
 * @param iconSize leading-icon size (the panel uses a larger one than the compact row).
 * @param tapPadding extra padding inside the pill to enlarge the touch target (panel only).
 * @param highlighted draws an accent tint + ring, used to mark a queued/pending prompt.
 * @param onLongClick optional long-press handler (e.g. jump to the prompt's edit screen).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun DictatePromptChip(
    icon: ImageVector,
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    iconSize: Dp = 18.dp,
    tapPadding: PaddingValues = PaddingValues(0.dp),
    highlighted: Boolean = false,
    onLongClick: (() -> Unit)? = null,
    // Icon-only variant: drops the label and adds a little side padding so the pill stays a comfortable
    // tap target while taking less width — used for the live-prompt chip in the compact row.
    iconOnly: Boolean = false,
    // Personal fork: a small second glyph in the icon's corner (the mic on the voice-translate chip).
    badge: ImageVector? = null,
    // Room on each side of the icon of an icon-only chip; the always-on row packs its chips tighter.
    iconOnlySidePadding: Dp = 7.dp,
) {
    val prefs by FlorisPreferenceStore
    val accent by prefs.theme.accentColor.collectAsState() // follows the user's keyboard accent.
    SnyggRow(
        elementName = FlorisImeUi.SmartbarActionTile.elementName,
        modifier = modifier,
        // Applied between the themed background and the themed padding: the accent fill/ring paint on
        // top of the tile background (and are clipped to the tile shape by it), the ripple stays on top.
        clickAndSemanticsModifier = Modifier
            .then(
                if (highlighted) {
                    Modifier
                        .background(accent.copy(alpha = HIGHLIGHT_WASH_ALPHA))
                        .border(1.5.dp, accent, ChipShape)
                } else {
                    Modifier
                },
            )
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(tapPadding),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(modifier = Modifier.then(if (iconOnly) Modifier.padding(horizontal = iconOnlySidePadding) else Modifier)) {
            SnyggIcon(
                elementName = "${FlorisImeUi.SmartbarActionTile.elementName}-icon",
                imageVector = icon,
                // Icon-only chips hide the label, so the icon carries the accessibility name instead.
                contentDescription = if (iconOnly) text else null,
                // Slightly smaller than the theme default so the icon reads as a hint, not the focus.
                modifier = Modifier.size(iconSize),
            )
            if (badge != null) {
                SnyggIcon(
                    elementName = "${FlorisImeUi.SmartbarActionTile.elementName}-icon",
                    imageVector = badge,
                    contentDescription = null,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .offset(x = 5.dp, y = 4.dp)
                        .size(iconSize * 0.6f),
                )
            }
        }
        if (!iconOnly) {
            // Clear gap between the icon and the label.
            Spacer(modifier = Modifier.width(6.dp))
            SnyggText(
                elementName = "${FlorisImeUi.SmartbarActionTile.elementName}-text",
                // A touch of trailing room so the label never hugs the pill's right edge.
                modifier = Modifier.padding(end = 6.dp),
                text = text,
            )
        }
    }
}

/**
 * The live-prompt chip (voice + "Live prompt"): records a spoken instruction and hands it to the
 * rewording model. Rendered alongside the saved-prompt chips in the panel/row so the live prompt lives
 * with the other prompts instead of as a separate Smartbar button. Uses a distinct voice icon so it is
 * not confused with the free-prompt sparkle.
 */
@Composable
internal fun DictateLivePromptChip(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    iconSize: Dp = 18.dp,
    tapPadding: PaddingValues = PaddingValues(0.dp),
    iconOnly: Boolean = false,
    highlighted: Boolean = false,
    iconOnlySidePadding: Dp = 7.dp,
) {
    DictatePromptChip(
        iconOnlySidePadding = iconOnlySidePadding,
        icon = Icons.Default.RecordVoiceOver,
        text = stringRes(R.string.quick_action__dictate_live_prompt),
        onClick = onClick,
        modifier = modifier,
        iconSize = iconSize,
        tapPadding = tapPadding,
        iconOnly = iconOnly,
        highlighted = highlighted,
    )
}

/**
 * Distinct icon per prompt type, matching the management screen so users learn one set:
 *  - `[snippet]` (inserted literally, no API call) → short-text glyph
 *  - "requires selection" (rewrites the highlighted/whole text) → select-all glyph
 *  - free prompt (generates from the instruction) → sparkle glyph
 */
/** Personal fork: the corner glyph of a prompt chip, if its kind has one. */
internal fun dictatePromptBadge(prompt: PromptModel): ImageVector? =
    if (prompt.icon == PromptIcon.VOICE_TRANSLATE) Icons.Default.Mic else null

internal fun dictatePromptIcon(prompt: PromptModel): ImageVector {
    when (prompt.icon) {
        PromptIcon.SPELLCHECK -> return Icons.Default.Spellcheck
        PromptIcon.IMPROVE -> return Icons.Default.AutoFixHigh
        PromptIcon.TRANSLATE -> return Icons.Default.Translate
        PromptIcon.VOICE_TRANSLATE -> return Icons.Default.Translate
    }
    return when {
        prompt.snippetBody() != null -> Icons.AutoMirrored.Filled.ShortText
        prompt.requiresSelection -> Icons.Default.SelectAll
        else -> Icons.Default.AutoAwesome
    }
}
