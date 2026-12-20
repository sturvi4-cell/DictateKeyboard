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

import dev.patrickgold.florisboard.ime.dictionary.GlideConfusionEntry
import dev.patrickgold.florisboard.ime.dictionary.GlidePersonalData
import dev.patrickgold.florisboard.ime.dictionary.WordUsageEntry
import dev.patrickgold.florisboard.ime.nlp.LearningGate
import dev.patrickgold.florisboard.ime.nlp.latin.DictFold
import dev.patrickgold.florisboard.ime.nlp.latin.EvalKeyboard
import dev.patrickgold.florisboard.ime.text.gestures.GlideCorrectionTracker.Correction
import dev.patrickgold.florisboard.ime.text.gestures.GlideCorrectionTracker.Glide
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A measuring stand for what the keyboard learns from one user's swipes: the same person writes for a
 * while, corrects what comes out wrong the way people do, and then writes some more — is the second
 * stretch better than it would have been without the first?
 *
 * [GlideEvalTest] measures the classifier as it ships to everybody; this measures the part that only
 * exists after use. The user is simulated, and so is honest only about what it simulates:
 *
 *  - they write running text (`typing-eval`, with the words in front of each word), the first part of
 *    it several times over as the *history*, the rest as the *test*;
 *  - a swipe that writes the wrong word is corrected: by a tap if the right word is among the first
 *    [STRIP] alternatives, otherwise by deleting it and swiping again, and if that fails too by
 *    typing it. Every one of those goes through the shipping [GlideCorrectionTracker], and what it
 *    reports is stored the way [dev.patrickgold.florisboard.ime.dictionary.GlideLearningStore] stores it;
 *  - the test stretch is swiped twice with the very same finger movements, once with nothing learned
 *    and once with the history behind it.
 *
 * Printed per language: the word committed (top-1) before and after, over all test words and over the
 * two groups learning can move — words the user was corrected *into* during the history (should rise)
 * and words they were corrected *away from* (must not fall by more than the first group gains).
 */
class GlideLearningEvalTest {

    private data class Lang(val code: String, val layout: String, val popups: String)

    private companion object {
        const val SEED = 20261221
        const val TEXT = 2600
        const val HISTORY_SHARE = 0.6
        const val HISTORY_PASSES = 3
        const val TEST_PASSES = 2
        const val AIM = 0.22f

        /** Alternatives the user looks at before giving up on the strip. */
        const val STRIP = 3
        const val NOW = 1_800_000_000L

        /** Words a run may lose to chance before the stand calls it a loss. */
        const val FLOOR_SLACK = 2
    }

    private class Step(
        val name: String,
        val learned: Boolean,
        val model: StatisticalGlideTypingClassifier.Model?,
        val geometry: Boolean = false,
    )

    private fun model(correction: Float, usage: Float, pair: Float) = StatisticalGlideTypingClassifier.Model(
        priorWeight = 0.07f, pairWeight = 300f, tripleWeight = 900f,
        correctionWeight = correction, usageWeight = usage, learnedPairWeight = pair,
    )

    /** What is learned, switched on one part after another; the last is what ships. */
    private val steps = listOf(
        Step("nothing", learned = false, model = null),
        Step("+corrections", learned = true, model = model(StatisticalGlideTypingClassifier.Model.CORRECTION_NATS, 0f, 0f)),
        Step(
            "+usage", learned = true,
            model = model(StatisticalGlideTypingClassifier.Model.CORRECTION_NATS, StatisticalGlideTypingClassifier.Model.USAGE_WEIGHT, 0f),
        ),
        Step("+pairs", learned = true, model = StatisticalGlideTypingClassifier.Model.DEFAULT),
        Step("+geometry", learned = true, model = null, geometry = true),
    )

    private val langs = listOf(
        Lang("ru", "jcuken_russian", "ru"),
        Lang("az", "azerbaijani", "tr"),
    )

    /** What one simulated user's keyboard has stored — the rows, as the database would hold them. */
    private class Memory(val lang: String) {
        val confusions = LinkedHashMap<List<String>, GlideConfusionEntry>()
        val usage = HashMap<String, Int>()

        /** `"prev word" → count`, as [dev.patrickgold.florisboard.ime.dictionary.LearnedWordsStore.bigrams] has it. */
        val pairs = HashMap<String, Int>()

        /** Where the keys are passed. */
        val offsets = GlideKeyOffsets()

        fun passes(swipe: GlideSwipe, word: String) {
            if (!LearningGate.admits(LearningGate.Form.WORD, word)) return
            val passes = swipe.passesOf(word) ?: return
            for (i in passes.codes.indices) offsets.add(passes.codes[i], passes.dx[i], passes.dy[i])
        }
        private var built: GlidePersonalData? = null

        fun fold(word: String) = DictFold.foldKey(lang, word)
        private fun key(word: String) = GlideLearning.storedKey(lang, word)

        fun confusion(wrong: String, intended: String, anchor: String) {
            val w = key(wrong) ?: return
            val i = key(intended) ?: return
            if (w == i) return
            val prev = key(GlideLearning.previousWordOf(anchor)).orEmpty()
            val old = confusions[listOf(w, i, prev)]
            confusions[listOf(w, i, prev)] = old?.copy(count = old.count + 1)
                ?: GlideConfusionEntry(lang = lang, wrong = w, intended = i, prev = prev, count = 1, lastUsed = NOW)
            built = null
        }

        fun used(word: String) {
            val k = key(word) ?: return
            usage.merge(k, 1, Int::plus)
            built?.used(k)
        }

        fun pair(previous: String, word: String) {
            if (!LearningGate.admits(LearningGate.Form.WORD, previous, word)) return
            pairs.merge("${fold(previous)} $word", 1, Int::plus)
        }

        /** [tables] with the learned pairs beside them — what the provider hands the classifier. */
        fun context(previous: List<String>, tables: StatisticalGlideTypingClassifier.FollowCounts?) =
            if (pairs.isEmpty() || previous.isEmpty()) tables else object : StatisticalGlideTypingClassifier.FollowCounts {
                private val one = fold(previous.last()) + " "

                // Found once a swipe, as the provider does it.
                private val after: Map<String, Int> by lazy {
                    val found = HashMap<String, Int>()
                    for ((pair, count) in pairs) {
                        if (pair.startsWith(one)) found.merge(fold(pair.substring(one.length)), count, Int::plus)
                    }
                    found
                }
                override fun afterOne(word: String) = tables?.afterOne(word) ?: 0
                override fun afterTwo(word: String) = tables?.afterTwo(word) ?: 0
                override fun learnedAfterOne(word: String) = if (after.isEmpty()) 0 else after[fold(word)] ?: 0
            }

        fun data(): GlidePersonalData = built ?: GlidePersonalData.of(
            confusions.values.toList(),
            usage.map { (key, count) -> WordUsageEntry(lang = lang, key = key, count = count, lastUsed = NOW) },
            NOW,
        ).also { built = it }

        fun personal(previous: List<String>): GlidePersonal? = data().takeIf { !it.isEmpty }
            ?.forSwipe(previous.lastOrNull()?.let(::fold).orEmpty(), !DictFold.hasNonTrivialFold(lang), ::fold)
    }

    private class Score(var n: Int = 0, var top1: Int = 0) {
        fun add(hit: Boolean) { n++; if (hit) top1++ }
        val share get() = 100.0 * top1 / maxOf(n, 1)
        override fun toString() = "%5.1f%% of %-4d".format(share, n)
    }

    /** A hand: how far off the centre of every key it comes down, in key widths and heights. */
    private class Hand(val name: String, val right: Float, val down: Float)

    private val hands = listOf(
        Hand("centred", 0f, 0f),
        // A thumb that lands low and towards the hand holding the phone — the commonest bias there is.
        Hand("low+right", 0.22f, 0.30f),
    )

    private inner class User(lang: Lang, private val hand: Hand) {
        val code = lang.code
        val board = GlideStand.board(lang.layout, lang.popups, lang.code)
        private val freq = EvalKeyboard.parseDict(
            requireNotNull(GlideStand.repoFile("app/src/main/assets/ime/dict/${lang.code}.json")).readText(),
        )
        val glide = StatisticalGlideTypingClassifier(GlideStand.FixedVocabulary(freq))
            .also { it.setLayout(board.keys, board.subtype) }
        private val tables = GlideStand.Tables(lang.code)
        val memory = Memory(lang.code)
        var nanos = 0L
        var swipes = 0

        /** The text, with each word in the spelling the dictionary has it in; unknown words left out. */
        val samples: List<GlideStand.Sample> = run {
            val known = HashMap<String, String>()
            for (word in freq.keys.sortedByDescending { freq.getValue(it) }) {
                if (GlideStand.swipeable(board, word)) known.putIfAbsent(memory.fold(word), word)
            }
            GlideStand.text(lang.code, board, TEXT).mapNotNull { sample ->
                known[memory.fold(sample.word)]?.let { GlideStand.Sample(it, sample.previous) }
            }
        }

        private val same: (String) -> String = { memory.fold(it).replace('ё', 'е') }

        fun swipe(
            sample: GlideStand.Sample,
            rng: Random,
            learned: Boolean,
            model: StatisticalGlideTypingClassifier.Model? = null,
            geometry: Boolean = learned,
        ): List<String> = recognize(sample, rng, learned, model, geometry).first

        /** One swipe of [sample] by this user's hand: the words it could be, and the swipe as recorded. */
        fun recognize(
            sample: GlideStand.Sample,
            rng: Random,
            learned: Boolean,
            model: StatisticalGlideTypingClassifier.Model? = null,
            geometry: Boolean = learned,
            record: Boolean = false,
        ): Pair<List<String>, GlideSwipe?> {
            val key = board.keys.first().visibleBounds
            val points = GlideStand.humanTrace(board, sample.word, rng, AIM).map {
                GlideTypingGesture.Detector.Position(it.x + hand.right * key.width, it.y + hand.down * key.height)
            }
            glide.clear()
            for (point in points) glide.addGesturePoint(point)
            glide.setKeyOffsets(if (geometry) memory.offsets.applied() else null)
            glide.setContext(tables.after(sample.previous).let { if (learned) memory.context(sample.previous, it) else it })
            glide.setPersonal(if (learned) memory.personal(sample.previous) else null)
            val started = System.nanoTime()
            val swipe = if (record) glide.recognize(8) else null
            val result = swipe?.candidates?.map { it.word }
                ?: if (model == null) glide.getSuggestions(8, true) else glide.rank(glide.matchCandidates(), 8, model)
            nanos += System.nanoTime() - started
            swipes++
            glide.clear()
            return result to swipe
        }

        fun hit(result: List<String>, sample: GlideStand.Sample) = result.firstOrNull()?.let(same) == same(sample.word)

        private val tracker = GlideCorrectionTracker(
            sink = object : GlideCorrectionTracker.Sink<GlideSwipe> {
                // What [GlideLearning] writes down at each verdict.
                override fun onKept(glide: Glide<GlideSwipe>) {
                    memory.used(glide.word)
                    memory.passes(glide.payload, glide.word)
                    GlideLearning.previousWordOf(glide.anchor).takeIf { it.isNotEmpty() }?.let { memory.pair(it, glide.word) }
                }
                override fun onDeleted(glide: Glide<GlideSwipe>) = Unit
                override fun onCorrected(glide: Glide<GlideSwipe>, intended: String, how: Correction, second: Glide<GlideSwipe>?) {
                    memory.confusion(glide.word, intended, glide.anchor)
                    memory.passes(glide.payload, intended)
                    if (how == Correction.PICKED) {
                        memory.used(intended)
                        // The keyboard learns the pair of any word picked from the strip.
                        GlideLearning.previousWordOf(glide.anchor).takeIf { it.isNotEmpty() }?.let { memory.pair(it, intended) }
                    }
                }
            },
            fold = DictFold::foldKey,
            now = { 0L },
        )

        /** Writes [sample] the way a person does: swipe, and put right what came out wrong. */
        fun write(sample: GlideStand.Sample, rng: Random) {
            val anchor = sample.previous.joinToString(" ")
            fun offered(result: List<String>) = result.drop(1).take(STRIP).firstOrNull { same(it) == same(sample.word) }
            var (result, swipe) = recognize(sample, rng, learned = true, record = true)
            repeat(2) { attempt ->
                val written = result.firstOrNull()
                if (written == null) {
                    tracker.onTypedWord(sample.word, anchor, code)
                    return
                }
                tracker.onGlideCommit(Glide(written, anchor, code, swipe!!))
                if (hit(result, sample)) return
                offered(result)?.let { right ->
                    tracker.onPick(right, written, anchor, code)
                    return
                }
                tracker.onWordDeleted(written)
                if (attempt == 0) {
                    val again = recognize(sample, rng, learned = true, record = true)
                    result = again.first
                    swipe = again.second
                }
            }
            tracker.onTypedWord(sample.word, anchor, code)
        }

        fun settle() = tracker.onFieldClosed()
    }

    @Test
    fun measureWhatIsLearnedFromOneUsersSwipes() {
        println("\n=== glide typing · word committed (top-1), before and after a user's history ===")
        println("lang hand     text       learned          stored     all words          corrected into     corrected away from  ms/swipe")
        for (lang in langs) for (hand in hands) {
            if (GlideStand.repoFile("app/src/main/assets/ime/dict/${lang.code}.json") == null) continue
            val user = User(lang, hand)
            val split = (user.samples.size * HISTORY_SHARE).toInt()
            val history = user.samples.subList(0, split)
            val test = user.samples.subList(split, user.samples.size)

            // Nothing learned yet: asking with an empty memory is asking without one.
            val rngEmpty = Random(SEED)
            val rngNone = Random(SEED)
            for (sample in test.take(300)) {
                assertEquals(user.swipe(sample, rngNone, learned = false), user.swipe(sample, rngEmpty, learned = true))
            }
            user.nanos = 0
            user.swipes = 0

            val historyRng = Random(SEED + 1)
            repeat(HISTORY_PASSES) { for (sample in history) user.write(sample, historyRng) }
            user.settle()
            val writing = user.nanos / 1e6 / maxOf(user.swipes, 1)
            val learnedOffset = user.memory.offsets.applied()
            println("%-3s %-9s wrote %d words (%.2f ms/swipe while learning); keys passed %+.2f wide, %+.2f high off centre".format(
                lang.code, hand.name, history.size * HISTORY_PASSES, writing,
                learnedOffset?.dx(-1) ?: 0f, learnedOffset?.dy(-1) ?: 0f,
            ))

            val into = user.memory.confusions.values.map { it.intended }.toSet()
            val awayFrom = user.memory.confusions.values.map { it.wrong }.toSet()
            val learnedRows = user.memory.confusions.size + user.memory.usage.size + user.memory.pairs.size
            // Two stretches after the history: text the user has not written before, and the text of the
            // history once more — what somebody writes every day, with a finger that never moves twice
            // the same way.
            for ((name, text) in listOf("new text" to test, "same again" to history)) {
                val results = steps.map { step ->
                    val scores = List(3) { Score() }
                    user.nanos = 0
                    user.swipes = 0
                    val rng = Random(SEED + 2)
                    repeat(TEST_PASSES) {
                        for (sample in text) {
                            val hit = user.hit(user.swipe(sample, rng, step.learned, step.model, step.geometry), sample)
                            val key = user.memory.fold(sample.word)
                            scores[0].add(hit)
                            if (key in into) scores[1].add(hit)
                            if (key in awayFrom) scores[2].add(hit)
                        }
                    }
                    println("%-3s %-9s %-10s %-13s %5d rows   %s   %s   %s   %6.2f".format(
                        lang.code, hand.name, name, step.name, if (step.learned) learnedRows else 0,
                        scores[0], scores[1], scores[2], user.nanos / 1e6 / maxOf(user.swipes, 1),
                    ))
                    scores
                }
                // Floors, not targets: what was learned must not cost more than it gives.
                val before = results.first()
                val after = results.last()
                assertTrue(after[0].top1 >= before[0].top1 - FLOOR_SLACK, "${lang.code} ${hand.name} $name: $before -> $after")
            }
        }
    }
}
