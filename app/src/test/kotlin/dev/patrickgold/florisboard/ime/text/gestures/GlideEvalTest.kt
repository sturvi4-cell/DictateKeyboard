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
import dev.patrickgold.florisboard.ime.nlp.latin.EvalKeyboard
import dev.patrickgold.florisboard.ime.nlp.latin.NgramIndex
import java.io.File
import kotlin.math.exp
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * A measuring stand for glide typing: how often the word that was swiped is the one committed.
 *
 * [GlideAccentTest] asks whether a word can be found at all and swipes it along ruler-straight lines
 * with each key hit almost in its centre; nearly everything passes that. This draws the stroke the way
 * a hand does ([GlideStand.humanTrace]) on the layouts of the three languages this build is typed in,
 * over the dictionaries it ships, and reports the two numbers a user feels — the word committed (top-1)
 * and the word at least offered (top-3) — next to what a swipe costs.
 *
 * Three populations, because one average hides the others:
 *  - **common**: words drawn the way running text draws them, so `и` and `что` dominate;
 *  - **tail**: words drawn evenly from ranks 5,000–60,000 — the inflected forms a 300,000-word list is
 *    there for, and the ones a frequency prior is tempted to trade away for a commoner neighbour;
 *  - **text**: words of running text the dictionaries were not built from
 *    (`src/test/resources/typing-eval`, written by `tools/dicts/make_eval.py`), each with the words
 *    before it. This is the figure closest to what typing feels like. A word the dictionary does not
 *    have cannot be swiped at all and counts as a miss; the share of those is the `known` column.
 *
 * Set `GLIDE_EVAL_SWEEP` to see the table for a grid of [StatisticalGlideTypingClassifier.Model]s rather
 * than the shipped one — the fit of each swipe is computed once and ranked under every model, so a
 * sweep costs no more than one run. `GLIDE_EVAL_BASELINE_DIR` adds rows for another dictionary.
 *
 * The times are a desktop JVM's; a phone is several times slower, and only their ratio means anything.
 */
class GlideEvalTest {

    private data class Lang(val code: String, val layout: String, val popups: String)

    private companion object {
        const val SEED = 20261220
        const val COMMON = 1200
        const val TAIL = 600
        const val TEXT = 2500
        const val TRIPLE_PER_PAIR = 3f
        val MISSES: String? = System.getenv("GLIDE_EVAL_MISSES")

        /** Aiming error, in key widths: a careful swipe and a hurried one. */
        val AIMS = listOf(0.15f, 0.28f)

        // Nats of log frequency per step of the stored scale, to draw words the way text does. The
        // scale runs 127 steps from the commonest word to the 82,000th, which are about e^11 apart.
        const val NATS_PER_STEP = 11.0 / 127
    }

    private val langs = listOf(
        Lang("ru", "jcuken_russian", "ru"),
        Lang("az", "azerbaijani", "tr"),
        Lang("en", "qwerty", "en"),
    )

    private class Sample(val word: String, val previous: List<String>)

    private class Outcome(var n: Int = 0, var top1: Int = 0, var top3: Int = 0) {
        fun line() = "%5.1f%% %5.1f%%".format(100.0 * top1 / maxOf(n, 1), 100.0 * top3 / maxOf(n, 1))
    }

    /**
     * `GLIDE_EVAL_SWEEP` is `prior/pair/shape/location/end`, each a comma-separated list of values to try;
     * a part left out keeps the shipped value.
     */
    private fun models(): List<Pair<String, StatisticalGlideTypingClassifier.Model>> {
        val d = StatisticalGlideTypingClassifier.Model.DEFAULT
        val shipped = "shipped" to d
        val sweep = System.getenv("GLIDE_EVAL_SWEEP") ?: return listOf(shipped)
        val parts = sweep.split('/')
        fun values(i: Int, default: Float) =
            parts.getOrNull(i)?.takeIf { it.isNotEmpty() }?.split(',')?.map { it.toFloat() } ?: listOf(default)
        val out = arrayListOf(shipped)
        for (prior in values(0, d.priorWeight)) for (pair in values(1, d.pairWeight)) {
            for (shape in values(2, d.shapeWeight)) for (location in values(3, d.locationWeight)) {
                for (end in values(4, d.endStd)) {
                    out.add("%.2f/%.0f/%.2f/%.2f/%.2f".format(prior, pair, shape, location, end) to
                        StatisticalGlideTypingClassifier.Model(prior, pair, pair * TRIPLE_PER_PAIR, shape, location, end))
                }
            }
        }
        return out
    }

    /** The context tables of [lang] as the classifier is given them, for the words in [previous]. */
    private class Tables(private val lang: String) {
        private val fold: (String) -> String = { DictFold.foldKey(lang, it) }
        private fun table(kind: String) =
            GlideStand.repoFile("app/src/main/assets/ime/dict/${lang}_$kind.txt")
                ?.let { NgramIndex.parse(it.readText(), if (DictFold.hasNonTrivialFold(lang)) fold else null) }
                ?: NgramIndex.EMPTY
        private val pairs = table("bigrams")
        private val triples = table("trigrams")

        fun after(previous: List<String>): StatisticalGlideTypingClassifier.FollowCounts? {
            if (previous.isEmpty() || pairs.isEmpty) return null
            val one = fold(previous.last()) + " "
            val two = if (previous.size >= 2) previous.joinToString(" ", postfix = " ") { fold(it) } else null
            return object : StatisticalGlideTypingClassifier.FollowCounts {
                override fun afterOne(word: String) = pairs.countOf(one + fold(word))
                override fun afterTwo(word: String) = if (two == null) 0 else triples.countOf(two + fold(word))
            }
        }
    }

    private fun swipeable(board: GlideStand.Board, word: String): Boolean =
        word.length >= 2 && word.all { it.isLetter() && board.naturalKey(it) != null } &&
            word.map { board.naturalKey(it) }.distinct().size >= 2

    private fun drawByFrequency(words: List<Pair<String, Int>>, n: Int, rng: Random): List<String> {
        val cumulative = DoubleArray(words.size)
        var total = 0.0
        words.forEachIndexed { i, (_, f) ->
            total += exp((f - 128) * NATS_PER_STEP)
            cumulative[i] = total
        }
        return List(n) {
            val at = cumulative.binarySearch(rng.nextDouble() * total).let { if (it < 0) -it - 1 else it }
            words[at.coerceAtMost(words.size - 1)].first
        }
    }

    /** The held-out running text for [lang]: every word long enough to be swiped, known or not. */
    private fun text(lang: String, board: GlideStand.Board): List<Sample> {
        val file = GlideStand.repoFile("app/src/test/resources/typing-eval/$lang.txt") ?: return emptyList()
        return file.readLines().mapNotNull { line ->
            val parts = line.split(' ')
            if (parts.size != 3 || !swipeable(board, parts[2])) return@mapNotNull null
            Sample(parts[2], parts.take(2).filter { it != "-" })
        }.take(TEXT)
    }

    /** One swipe per sample, ranked under every model. The result is per model, in order. */
    private fun measure(
        glide: StatisticalGlideTypingClassifier,
        board: GlideStand.Board,
        samples: List<Sample>,
        aim: Float,
        models: List<StatisticalGlideTypingClassifier.Model>,
        known: Map<String, String>?,
        tables: Tables?,
        nanos: LongArray,
    ): List<Outcome> {
        val rng = Random(SEED)
        val out = models.map { Outcome() }
        // `е` for `ё` is the same key, the same path and, to most people writing Russian, the same word.
        val same: (String) -> String = { it.replace('ё', 'е').replace('Ё', 'Е') }
        for (sample in samples) {
            // Text is lower-cased; the dictionary may hold the word with a capital, and that is a hit.
            val wanted = if (known == null) sample.word else known[sample.word]
            out.forEach { it.n++ }
            if (wanted == null) continue
            val points = GlideStand.humanTrace(board, wanted, rng, aim)
            glide.clear()
            for (point in points) glide.addGesturePoint(point)
            glide.setContext(tables?.after(sample.previous))
            val started = System.nanoTime()
            val matches = glide.matchCandidates()
            nanos[0] += System.nanoTime() - started
            nanos[1]++
            models.forEachIndexed { i, model ->
                val result = glide.rank(matches, 3, model)
                if (result.firstOrNull()?.let(same) == same(wanted)) out[i].top1++
                else if (i == 0 && MISSES != null && known != null) {
                    val by = matches.associateBy { it.word }
                    println("  miss %-14s -> %s".format(wanted, glide.rank(matches, 3, model).joinToString(" ") {
                        "%s(%.2f,%.0f)".format(it, model.logMatch(by.getValue(it)), by.getValue(it).frequency)
                    } + "   wanted " + (by[wanted]?.let { "(%.2f,%.0f)".format(model.logMatch(it), it.frequency) } ?: "pruned") + " of ${matches.size}"))
                }
                if (result.any { same(it) == same(wanted) }) out[i].top3++
            }
        }
        glide.clear()
        return out
    }

    @Test
    fun measureGlideTypingOnTheShippedDictionaries() {
        val models = models()
        val summary = LinkedHashMap<String, StringBuilder>()
        println("\n=== glide typing · word committed (top-1) and offered (top-3) ===")
        println("lang  dictionary  words   aim  model        common          tail            text          known  ms/swipe")
        for (lang in langs) {
            val bundled = GlideStand.repoFile("app/src/main/assets/ime/dict/${lang.code}.json") ?: continue
            // Another list of the same language, for a before/after row; only where somebody has put it.
            val baseline = System.getenv("GLIDE_EVAL_BASELINE_DIR")?.let { File(it, "${lang.code}.json") }?.takeIf { it.isFile }
            val board = GlideStand.board(lang.layout, lang.popups, lang.code)
            val shipped = EvalKeyboard.parseDict(bundled.readText())
            // The same words are swiped against every dictionary, drawn from the shipped one.
            val ranked = shipped.entries.filter { swipeable(board, it.key) }.sortedByDescending { it.value }
                .map { it.key to it.value }
            val rng = Random(SEED)
            val common = drawByFrequency(ranked, COMMON, rng).map { Sample(it, emptyList()) }
            val tail = ranked.subList(minOf(5_000, ranked.size), minOf(60_000, ranked.size))
                .let { band -> List(TAIL) { Sample(band[rng.nextInt(band.size)].first, emptyList()) } }
            val text = text(lang.code, board)
            val tables = Tables(lang.code)

            for ((name, file) in listOfNotNull(baseline?.let { "before" to it }, "bundled" to bundled)) {
                val freq = if (file === bundled) shipped else EvalKeyboard.parseDict(file.readText())
                val known = HashMap<String, String>()
                for (word in freq.keys.sortedByDescending { freq.getValue(it) }) {
                    if (swipeable(board, word)) known.putIfAbsent(DictFold.foldKey(lang.code, word), word)
                }
                val glide = StatisticalGlideTypingClassifier(GlideStand.FixedVocabulary(freq))
                    .also { it.setLayout(board.keys, board.subtype) }
                for (aim in AIMS) {
                    val nanos = LongArray(2)
                    val c = measure(glide, board, common, aim, models.map { it.second }, null, null, nanos)
                    val t = measure(glide, board, tail, aim, models.map { it.second }, null, null, nanos)
                    val x = measure(glide, board, text, aim, models.map { it.second }, known, tables, nanos)
                    val knownShare = 100.0 * text.count { it.word in known } / maxOf(text.size, 1)
                    models.forEachIndexed { i, (model, _) ->
                        summary.getOrPut(model) { StringBuilder() }.append("  %4.1f %4.1f %4.1f".format(
                            100.0 * c[i].top1 / c[i].n, 100.0 * t[i].top1 / t[i].n, 100.0 * x[i].top1 / x[i].n,
                        ))
                        if (models.size == 1 || i == 0) println("%-5s %-9s %7d  %.2f  %-10s   %s   %s   %s  %5.1f%%  %7.2f".format(
                            lang.code, name, freq.size, aim, model, c[i].line(), t[i].line(), x[i].line(),
                            knownShare, nanos[0] / 1e6 / maxOf(nanos[1], 1),
                        ))
                    }
                    if (file === bundled && aim == AIMS.first()) {
                        // Floors, not targets: a careful swipe of an everyday word has to come out right.
                        assertTrue(c[0].top1 >= 0.90 * c[0].n, "${lang.code}: common words committed ${c[0].line()}")
                        assertTrue(c[0].top3 >= 0.97 * c[0].n, "${lang.code}: common words offered ${c[0].line()}")
                        assertTrue(t[0].top3 >= 0.85 * t[0].n, "${lang.code}: tail words offered ${t[0].line()}")
                    }
                }
            }
        }
        if (models.size > 1) {
            println("\ntop-1, common tail text, for each language and aim in the order above")
            for ((model, row) in summary) println("  %-22s%s".format(model, row))
        }
    }
}
