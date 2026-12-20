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

import dev.patrickgold.florisboard.ime.nlp.latin.DictFold
import dev.patrickgold.florisboard.ime.text.gestures.GlideCorrectionTracker.Correction
import dev.patrickgold.florisboard.ime.text.gestures.GlideCorrectionTracker.Glide
import kotlin.test.Test
import kotlin.test.assertEquals

/** What the tracker makes of the things a user does after a swipe. */
class GlideCorrectionTrackerTest {

    private val verdicts = ArrayList<String>()
    private var clock = 0L

    private val tracker = GlideCorrectionTracker(
        sink = object : GlideCorrectionTracker.Sink<Int> {
            override fun onKept(glide: Glide<Int>) { verdicts += "kept ${glide.word}" }
            override fun onCorrected(glide: Glide<Int>, intended: String, how: Correction, second: Glide<Int>?) {
                verdicts += "${glide.word} -> $intended $how" + (second?.let { " by #${it.payload}" } ?: "")
            }
            override fun onDeleted(glide: Glide<Int>) { verdicts += "deleted ${glide.word}" }
            override fun onEdited(glide: Glide<Int>) { verdicts += "edited ${glide.word}" }
        },
        fold = DictFold::foldKey,
        now = { clock },
    )

    private var serial = 0
    private fun swipe(word: String, before: String) =
        tracker.onGlideCommit(Glide(word, GlideCorrectionTracker.anchorOf(before), "ru", ++serial))

    @Test
    fun `going on writing keeps the word`() {
        swipe("это", "")
        swipe("было", "это ")
        tracker.onInput()
        assertEquals(listOf("kept это", "kept было"), verdicts)
    }

    @Test
    fun `a tap on another word in the strip is a correction`() {
        swipe("был", "это")
        tracker.onPick(picked = "было", replaced = "был", anchor = "это", lang = "ru")
        // …and that is the end of it: the picked word is not a swipe under watch.
        tracker.onInput()
        swipe("давно", "это было ")
        assertEquals(listOf("был -> было PICKED"), verdicts)
    }

    @Test
    fun `a tap that completes a different word says nothing about the swipe`() {
        swipe("был", "это")
        // The swipe stood; the user typed `да` and took `давно` from the strip.
        tracker.onInput()
        tracker.onPick(picked = "давно", replaced = "да", anchor = "это был", lang = "ru")
        assertEquals(listOf("kept был"), verdicts)
    }

    @Test
    fun `tapping the swiped word itself keeps it`() {
        swipe("Был", "")
        tracker.onPick(picked = "был", replaced = "Был", anchor = "", lang = "ru")
        assertEquals(listOf("kept Был"), verdicts)
    }

    @Test
    fun `deleting the word and swiping another in its place is a correction`() {
        swipe("был", "это")
        tracker.onWordDeleted("был")
        clock += 2_000
        swipe("было", "это ")
        tracker.onInput()
        assertEquals(listOf("был -> было RESWIPED by #2", "kept было"), verdicts)
    }

    @Test
    fun `a second attempt that is wrong as well names no right word`() {
        swipe("был", "это")
        tracker.onWordDeleted("был")
        swipe("была", "это ")
        // Neither of them: the user takes `было` from the strip.
        tracker.onPick(picked = "было", replaced = "была", anchor = "это", lang = "ru")
        assertEquals(listOf("был -> было RESWIPED", "была -> было PICKED"), verdicts)
    }

    @Test
    fun `three attempts are answered by the one that stays`() {
        swipe("был", "это")
        tracker.onWordDeleted("был")
        swipe("была", "это ")
        tracker.onWordDeleted("была")
        swipe("было", "это ")
        tracker.onInput()
        assertEquals(listOf("был -> было RESWIPED by #3", "была -> было RESWIPED by #3", "kept было"), verdicts)
    }

    @Test
    fun `the same word swiped again teaches nothing`() {
        swipe("был", "это")
        tracker.onWordDeleted("был")
        swipe("был", "это ")
        assertEquals(listOf("deleted был"), verdicts)
    }

    @Test
    fun `a swipe long after the delete is a new thought`() {
        swipe("был", "это")
        tracker.onWordDeleted("был")
        clock += GlideCorrectionTracker.RESWIPE_WINDOW_MS + 1
        swipe("было", "это ")
        assertEquals(listOf("deleted был"), verdicts)
    }

    @Test
    fun `a swipe somewhere else is not a replacement`() {
        swipe("был", "это")
        tracker.onWordDeleted("был")
        // The user deleted on, and writes after a different word now.
        swipe("было", "вот ")
        assertEquals(listOf("deleted был"), verdicts)
    }

    @Test
    fun `typing the word out after the delete is a correction too`() {
        swipe("был", "это")
        tracker.onWordDeleted("был")
        repeat(4) { tracker.onInput() }
        clock += 6_000
        tracker.onTypedWord("было", anchor = "это", lang = "ru")
        assertEquals(listOf("был -> было RETYPED"), verdicts)
    }

    @Test
    fun `so is picking it from the strip after a few letters`() {
        swipe("был", "это")
        tracker.onWordDeleted("был")
        tracker.onInput()
        tracker.onPick(picked = "было", replaced = "бы", anchor = "это", lang = "ru")
        assertEquals(listOf("был -> было RETYPED"), verdicts)
    }

    @Test
    fun `a space after the swipe ends the swiped word and keeps it`() {
        swipe("был", "это")
        tracker.onInput()
        tracker.onTypedWord("был", anchor = "это", lang = "ru")
        assertEquals(listOf("kept был"), verdicts)
    }

    @Test
    fun `editing the word by hand gives no verdict`() {
        swipe("было", "это")
        tracker.onCharDeleted()
        tracker.onInput()
        assertEquals(listOf("edited было"), verdicts)
    }

    @Test
    fun `deleting some other word leaves the swipe standing`() {
        swipe("был", "это")
        tracker.onWordDeleted("это")
        assertEquals(listOf("kept был"), verdicts)
    }

    @Test
    fun `leaving the field settles what is open`() {
        swipe("был", "это")
        tracker.onFieldClosed()
        swipe("было", "")
        tracker.onWordDeleted("было")
        tracker.onFieldClosed()
        assertEquals(listOf("kept был", "deleted было"), verdicts)
    }

    @Test
    fun `nothing is reported after a reset`() {
        swipe("был", "это")
        tracker.reset()
        tracker.onInput()
        tracker.onFieldClosed()
        assertEquals(emptyList(), verdicts)
    }
}
