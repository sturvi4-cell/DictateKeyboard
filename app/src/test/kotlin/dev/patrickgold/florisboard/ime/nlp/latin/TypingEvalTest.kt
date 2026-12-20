/*
 * Copyright (C) 2026 DevEmperor (Dictate)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package dev.patrickgold.florisboard.ime.nlp.latin

import dev.patrickgold.florisboard.ime.text.gestures.GlideStand
import dev.patrickgold.florisboard.ime.text.gestures.glideCode
import java.io.File
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Autocorrect measured the way it is met: on running text, on the real layout of the language.
 *
 * [AutocorrectEvalTest] settles the shape of the auto-commit gate on a synthetic QWERTY, with English
 * words as what must be fixed and German ones as what must be left alone. This asks the question a
 * person typing Russian or Azerbaijani asks. The words are those of text the dictionary was not built
 * from (`src/test/resources/typing-eval`), so a common word is tried as often as it is written:
 *
 *  - every word the dictionary knows is mistyped five ways — a neighbouring key hit dead-centre, taps
 *    scattered until one lands on a neighbour, two letters swapped, a letter dropped, a letter doubled
 *    — and the question is whether Space puts the intended word back (**fixed**), puts another word
 *    there (**wrong**), or at least shows the intended word in the strip (**offered**);
 *  - a mistyped word that happens to be another word of the dictionary is never looked at by the
 *    corrector (**hidden**) — the price of a larger dictionary, and the reason to count it;
 *  - every word the dictionary does *not* know — names, slang, the long tail — is typed correctly, and
 *    the question is whether Space rewrites it (**broken**).
 *
 * The decisions are the shipping ones — [CorrectionReaders], [AutoCommitGate], [KeyProximityInfo] on
 * keys laid out from the layout assets. What is rebuilt here is only the wiring between them in
 * `LatinLanguageProvider.suggest`, without the sentence context.
 *
 * `TYPING_EVAL_BASELINE_DIR` adds rows for another dictionary of the same language, `TYPING_EVAL_WHY`
 * a count of what stood in the way of each typo that was not fixed.
 */
class TypingEvalTest {

    private data class Lang(val code: String, val layout: String, val popups: String)

    private companion object {
        const val SEED = 20261220
        const val WORDS = 1500
        val FLOORS = listOf(170, 160, 150, 128)
        val KINDS = listOf("neighbour", "scatter", "swap", "dropped", "doubled")
    }

    private val langs = listOf(
        Lang("ru", "jcuken_russian", "ru"),
        Lang("az", "azerbaijani", "tr"),
        Lang("en", "qwerty", "en"),
    )

    /** What Space would do with a typed word, and what the strip would show. */
    private class Outcome(
        val lead: String?,
        val leadFreq: Int,
        /** The gate's verdict on the taps, or null where the taps have nothing to say. */
        val byTaps: Boolean?,
        /** Whether a longer word begins with what was typed — the strip would be showing completions. */
        val isPrefix: Boolean,
        val distance1Empty: Boolean,
        val offered: List<String>,
    ) {
        fun swapsIn(floor: Int): Boolean = lead != null && leadFreq >= floor && when {
            byTaps != null -> byTaps
            else -> !isPrefix && !distance1Empty
        }
    }

    private class Dictionary(lang: String, stored: Map<String, Int>, centres: Map<Char, Pair<Float, Float>>) {
        val freq = HashMap<String, Int>(stored.size).also { out ->
            for ((word, f) in stored) {
                val key = DictFold.foldKey(lang, word)
                if ((out[key] ?: -1) < f) out[key] = f
            }
        }
        val alphabet: Set<Char> = HashSet<Char>().also { set ->
            for (key in freq.keys) for (ch in key) if (DictFold.isWordChar(ch)) set.add(ch)
            set.add('\'')
        }
        val words = freq.keys.toTypedArray().apply { sort() }
        val index = TouchBeamDecoder.PrefixIndex(words, IntArray(words.size) { freq.getValue(words[it]) })
        val typeable: (String) -> Boolean = { word -> word.length >= 3 && word.all { it in centres } }

        /** Whether some longer word starts with [typed]. */
        fun isPrefix(typed: String): Boolean {
            val at = words.binarySearch(typed).let { if (it < 0) -it - 1 else it + 1 }
            return at < words.size && words[at].startsWith(typed)
        }
    }

    private fun decide(typed: String, taps: FloatArray, dict: Dictionary, layout: KeyProximityInfo.Layout): Outcome {
        val touch = CorrectionReaders.byTouch(
            points = taps, typed = typed, folded = typed, freq = dict.freq, alphabet = dict.alphabet,
            prefixIndex = dict.index, layout = layout, maxCount = CorrectionReaders.MAX_CORRECTIONS,
            contextScore = { 0.0 },
        )
        val text = CorrectionReaders.byString(
            folded = typed, freq = dict.freq, alphabet = dict.alphabet, prefixIndex = dict.index,
            sqDistance = KeyProximityInfo::normSqDistance, contextScore = { 0.0 }, allowDistance2 = touch == null,
        )
        val offered = CorrectionReaders.merge(touch?.words.orEmpty(), text.words, CorrectionReaders.MAX_CORRECTIONS)
        val lead = offered.firstOrNull()
        // LatinLanguageProvider.suggest, the three cases of `allowAutoCommit`: the taps decide where
        // they can; a fix the string reading alone found needs a word one edit away.
        return Outcome(
            lead = lead,
            leadFreq = lead?.let { dict.freq[it] } ?: 0,
            byTaps = touch?.topCost?.let { AutoCommitGate.allows(it, typed.length, AutoCorrectStrength.BALANCED) },
            isPrefix = dict.isPrefix(typed),
            distance1Empty = touch == null && text.distance1Empty,
            offered = offered,
        )
    }

    @Test
    fun measureAutocorrectOnRunningText() {
        println("\n=== autocorrect on running text · Space puts the intended word back (fixed), another (wrong) ===")
        for (lang in langs) {
            val board = GlideStand.board(lang.layout, lang.popups, lang.code)
            KeyProximityInfo.update(board.keys)
            val layout = requireNotNull(KeyProximityInfo.snapshot())
            val width = board.keys.first().visibleBounds.width
            val centres = board.keys
                .filter { it.glideCode() > 32 && Character.isLetter(it.glideCode()) }
                .associate { it.glideCode().toChar() to (it.visibleBounds.center.x / width to it.visibleBounds.center.y / width) }
            val neighbours = EvalKeyboard.neighboursOf(centres)
            val sample = GlideStand.repoFile("app/src/test/resources/typing-eval/${lang.code}.txt")
                ?.readLines()?.mapNotNull { it.split(' ').getOrNull(2) }.orEmpty()

            val bundled = EvalKeyboard.dictFile("${lang.code}.json")
            val baseline = System.getenv("TYPING_EVAL_BASELINE_DIR")?.let { File(it, "${lang.code}.json") }?.takeIf { it.isFile }
            val shippedDict = Dictionary(lang.code, EvalKeyboard.parseDict(bundled.readText()), centres)
            val typeable = sample.filter(shippedDict.typeable)
            // The same words are mistyped against every dictionary: those the bundled one knows. Another
            // dictionary that lacks one of them cannot put it back, and that is its result.
            val known = typeable.filter { it in shippedDict.freq }.take(WORDS)
            for ((name, file) in listOfNotNull(baseline?.let { "before" to it }, "bundled" to bundled)) {
                val dict = if (file === bundled) shippedDict else Dictionary(lang.code, EvalKeyboard.parseDict(file.readText()), centres)
                val unknown = typeable.filter { it !in dict.freq }

                val rng = Random(SEED)
                val typos = ArrayList<Triple<String, String, Outcome>>() // intended, kind, outcome
                val hidden = HashMap<String, Int>()
                val tried = HashMap<String, Int>()
                for (word in known) {
                    val made = listOf(
                        "neighbour" to EvalKeyboard.cleanNeighbourSlip(word, rng, 1, centres, neighbours),
                        "scatter" to EvalKeyboard.noisySlip(word, rng, 0.55f, centres),
                        "swap" to EvalKeyboard.transposition(word, rng, centres),
                        "dropped" to EvalKeyboard.omission(word, rng, centres),
                        "doubled" to EvalKeyboard.doubling(word, rng, centres),
                    )
                    for ((kind, typo) in made) {
                        val (typed, taps) = typo ?: continue
                        tried.merge(kind, 1, Int::plus)
                        if (typed in dict.freq) {
                            hidden.merge(kind, 1, Int::plus)
                            continue
                        }
                        typos.add(Triple(word, kind, decide(typed, taps, dict, layout)))
                    }
                }
                val kept = unknown.map { it to decide(it, EvalKeyboard.tapsFor(it, centres), dict, layout) }

                println()
                println("${lang.code} · $name (${dict.freq.size} words): ${known.size} words mistyped " +
                    "${tried.values.sum()} ways, ${unknown.size} unknown words of ${typeable.size} typed correctly")
                println("  hidden behind another word: " + KINDS.joinToString("  ") {
                    "%s %.1f%%".format(it, 100.0 * (hidden[it] ?: 0) / maxOf(tried[it] ?: 0, 1))
                })
                if (System.getenv("TYPING_EVAL_WHY") != null) {
                    val why = typos.groupingBy { (word, _, o) ->
                        when {
                            o.lead == null -> "no candidate"
                            o.lead != word && word !in o.offered -> "intended not found"
                            o.lead != word -> "intended not first"
                            o.byTaps == false -> "taps too far"
                            o.byTaps == null && o.distance1Empty -> "distance 2"
                            o.byTaps == null && o.isPrefix -> "is a prefix"
                            o.leadFreq < AutoCommitGate.minFreq(lang.code) -> "below floor (%d)".format(o.leadFreq / 10 * 10)
                            else -> "fixed"
                        }
                    }.eachCount()
                    println("  why: " + why.entries.sortedByDescending { it.value }.joinToString("  ") { "${it.key} ${it.value}" })
                    println("  not first: " + typos.filter { it.third.lead != it.first && it.first in it.third.offered }.take(25)
                        .joinToString("  ") { "${it.first}>${it.third.lead}(${it.third.leadFreq}/${dict.freq[it.first]})" })
                }
                println("  %-6s %7s  %s  %7s %8s %8s".format(
                    "floor", "fixed", KINDS.joinToString(" ") { "%9s".format(it) }, "wrong", "offered", "broken",
                ))
                // Out of every typo made, the hidden ones included: that is what the typist sees.
                val all = tried.values.sum().toDouble()
                var shippedFixed = 0.0
                var shippedBroken = 0.0
                val shipped = AutoCommitGate.minFreq(lang.code)
                for (floor in (FLOORS + shipped).distinct().sortedDescending()) {
                    fun fixed(t: Triple<String, String, Outcome>) = t.third.swapsIn(floor) && t.third.lead == t.first
                    val perKind = KINDS.joinToString(" ") { kind ->
                        "%8.1f%%".format(100.0 * typos.count { it.second == kind && fixed(it) } / maxOf(tried[kind] ?: 0, 1))
                    }
                    val wrong = typos.count { it.third.swapsIn(floor) && it.third.lead != it.first }
                    val offered = typos.count { it.first in it.third.offered }
                    val broken = kept.count { (word, o) -> o.swapsIn(floor) && o.lead != word }
                    val fixedShare = 100.0 * typos.count(::fixed) / all
                    val brokenShare = 100.0 * broken / maxOf(kept.size, 1)
                    println("  %-6s %6.1f%%  %s  %6.1f%% %7.1f%% %7.1f%%%s".format(
                        floor, fixedShare, perKind, 100.0 * wrong / all, 100.0 * offered / all, brokenShare,
                        if (floor == shipped) "   (shipped)" else "",
                    ))
                    if (floor == shipped) {
                        shippedFixed = fixedShare
                        shippedBroken = brokenShare
                    }
                }
                if (file === bundled) {
                    // Floors, not targets: measured 55–72 % fixed when this was written, 2–7 % broken (21 % for English).
                    assertTrue(shippedFixed > 45.0, "${lang.code}: fixes $shippedFixed % of typos")
                    // English is held to less: its sample is news, lower-cased, and what the dictionary
                    // does not know there is mostly surnames — which nobody types in lower case.
                    val ceiling = if (lang.code == "en") 30.0 else 12.0
                    assertTrue(shippedBroken < ceiling, "${lang.code}: rewrites $shippedBroken % of unknown words")
                }
            }
        }
    }
}
