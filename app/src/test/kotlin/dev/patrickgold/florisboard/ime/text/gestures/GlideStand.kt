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

import dev.patrickgold.florisboard.ime.core.Subtype
import dev.patrickgold.florisboard.ime.keyboard.CaseSelector
import dev.patrickgold.florisboard.ime.text.key.KeyCode
import dev.patrickgold.florisboard.ime.text.key.KeyType
import dev.patrickgold.florisboard.ime.nlp.latin.DictFold
import dev.patrickgold.florisboard.ime.nlp.latin.NgramIndex
import dev.patrickgold.florisboard.ime.text.keyboard.TextKey
import dev.patrickgold.florisboard.ime.text.keyboard.TextKeyData
import dev.patrickgold.florisboard.lib.FlorisLocale
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.text.Normalizer
import java.util.Locale
import kotlin.math.hypot
import kotlin.random.Random
import kotlin.random.asJavaRandom

/**
 * The scaffolding the glide-typing tests share: a keyboard built from the shipped assets — a layout's
 * letter rows and a language's popup mapping — laid out the way the emulator draws it, and a finger's
 * trace across it. Moved out of [GlideAccentTest] unchanged when [GlideEvalTest] needed the same board;
 * what is measured is always the shipping [StatisticalGlideTypingClassifier], never a copy of it.
 */
internal object GlideStand {
    // ── Geometry ─────────────────────────────────────────────────────────────────────────────────────────
    const val ASSETS = "app/src/main/assets/ime/keyboard"
    const val WIDTH = 1080f
    const val ROW_HEIGHT = 140f
    const val TRACE_STEP = 12f

    fun repoFile(relative: String): File? {
        var dir = File(".").absoluteFile
        repeat(5) {
            val candidate = File(dir, relative)
            if (candidate.exists()) return candidate
            dir = dir.parentFile ?: return null
        }
        return null
    }

    fun json(relative: String): JsonElement =
        Json.parseToJsonElement(requireNotNull(repoFile(relative)) { "missing asset $relative" }.readText())

    /** Lower and upper code of a layout or popup entry; null for anything that is not a plain key. */
    fun codesOf(entry: JsonElement?): Pair<Int, Int>? {
        val obj = entry as? JsonObject ?: return null
        return when (obj["$"]?.jsonPrimitive?.content) {
            "case_selector" -> {
                val lower = codesOf(obj["lower"])?.first ?: return null
                val upper = codesOf(obj["upper"])?.first ?: return null
                lower to upper
            }
            null, "auto_text_key", "text_key" -> {
                val code = obj["code"]?.jsonPrimitive?.int ?: return null
                if (code <= 0) null else code to Character.toUpperCase(code)
            }
            else -> null
        }
    }

    fun data(code: Int) = TextKeyData(type = KeyType.CHARACTER, code = code, label = String(Character.toChars(code)))

    class Board(val keys: List<TextKey>, val locale: Locale, val subtype: Subtype) {
        /** The key printed with [letter], if the layout has one. */
        fun ownKey(letter: Char): TextKey? = keys.firstOrNull { it.glideCode() == letter.code }

        /** Where a typist goes for [letter] when nobody tells them otherwise. */
        fun naturalKey(letter: Char): TextKey? {
            val lower = letter.toString().lowercase(locale).first()
            ownKey(lower)?.let { return it }
            val base = Normalizer.normalize(lower.toString(), Normalizer.Form.NFD)[0]
            if (base != lower) ownKey(base)?.let { return it }
            return keys.firstOrNull { key ->
                (listOfNotNull(key.computedPopups.main) + key.computedPopups.relevant).any { popup ->
                    String(Character.toChars(popup.code)).lowercase(locale).first() == lower
                }
            }
        }
    }

    /**
     * The layout's letter rows, a shift and a delete key on the third row and a space bar below, laid out on a
     * 1080 px wide keyboard the way the emulator draws it, with the language's popups on each key.
     *
     * [shifted] computes the popups the way the keyboard does at a sentence start, upper half of every case
     * selector — the state the classifier often receives its keys in.
     */
    fun board(layout: String, popups: String, language: String, shifted: Boolean = false): Board {
        val locale = Locale(language)
        val rows = json("$ASSETS/org.florisboard.layouts/layouts/characters/$layout.json").jsonArray
        val mapping = json("$ASSETS/org.florisboard.localization/popupMappings/$popups.json")
            .jsonObject["all"]?.jsonObject.orEmpty()
        val keys = mutableListOf<TextKey>()

        fun place(key: TextKey, left: Float, row: Int, width: Float) {
            key.touchBounds.apply {
                this.left = left
                top = row * ROW_HEIGHT
                right = left + width
                bottom = (row + 1) * ROW_HEIGHT
            }
            key.visibleBounds.applyFrom(key.touchBounds).deflateBy(4f, 10f)
            keys.add(key)
        }

        rows.forEachIndexed { r, rowElement ->
            val entries = (rowElement as JsonArray).mapNotNull { entry -> codesOf(entry)?.let { entry to it } }
            val withModifiers = r == rows.size - 1
            val slots = entries.size + if (withModifiers) 3 else 0
            val pitch = minOf(WIDTH / 10f, WIDTH / slots)
            var x = (WIDTH - entries.size * pitch) / 2f
            if (withModifiers) {
                place(TextKey(TextKeyData(type = KeyType.MODIFIER, code = KeyCode.SHIFT, label = "shift")), 0f, r, x)
                place(TextKey(TextKeyData(type = KeyType.ENTER_EDITING, code = KeyCode.DELETE, label = "delete")),
                    WIDTH - x, r, x)
            }
            for ((entry, codes) in entries) {
                val (lower, upper) = codes
                val raw = if ((entry as JsonObject)["$"]?.jsonPrimitive?.content == "case_selector") {
                    CaseSelector(lower = data(lower), upper = data(upper))
                } else {
                    data(lower)
                }
                val key = TextKey(raw)
                val label = String(Character.toChars(lower))
                (mapping[label] as? JsonObject)?.let { popup ->
                    fun pick(e: JsonElement?) = codesOf(e)?.let { (lo, up) -> data(if (shifted) up else lo) }
                    key.computedPopups.main = pick(popup["main"])
                    popup["relevant"]?.jsonArray?.forEach { e -> pick(e)?.let { key.computedPopups.relevant.add(it) } }
                }
                place(key, x, r, pitch)
                x += pitch
            }
        }
        place(TextKey(TextKeyData(type = KeyType.CHARACTER, code = KeyCode.SPACE, label = "space")),
            WIDTH * 0.25f, rows.size, WIDTH * 0.5f)

        val subtype = Subtype.DEFAULT.copy(id = layout.hashCode().toLong(), primaryLocale = FlorisLocale.from(language))
        return Board(keys, locale, subtype)
    }

    class FixedVocabulary(private val freq: Map<String, Int>) : StatisticalGlideTypingClassifier.Vocabulary {
        override fun words(subtype: Subtype) = freq.keys.toList()
        override fun frequency(subtype: Subtype, word: String) = (freq[word] ?: 0) / 255.0
    }

    /**
     * A finger's trace through [route]'s key for every letter of [word]: dense points along straight lines, a
     * small loop on a doubled letter, and — with [random] — each key aimed at a little off its centre.
     */
    fun trace(
        board: Board,
        word: String,
        route: (Char) -> TextKey? = board::naturalKey,
        random: Random? = null,
    ): List<GlideTypingGesture.Detector.Position> {
        val out = mutableListOf<GlideTypingGesture.Detector.Position>()
        var last: Pair<Float, Float>? = null
        var previous: Char? = null
        for (letter in word) {
            val key = route(letter) ?: continue
            val bounds = key.visibleBounds
            val spread = 0.18f * bounds.width
            val x = bounds.center.x + (random?.let { (it.nextFloat() * 2f - 1f) * spread } ?: 0f)
            val y = bounds.center.y + (random?.let { (it.nextFloat() * 2f - 1f) * spread } ?: 0f)
            val from = last
            if (from == null) {
                out.add(GlideTypingGesture.Detector.Position(x, y))
            } else if (previous == letter) {
                val r = bounds.width / 4f
                for ((dx, dy) in listOf(r to r, r to -r, -r to -r, -r to r, 0f to 0f)) {
                    out.add(GlideTypingGesture.Detector.Position(x + dx, y + dy))
                }
            } else {
                val steps = maxOf(1, (hypot(x - from.first, y - from.second) / TRACE_STEP).toInt())
                for (i in 1..steps) {
                    val t = i.toFloat() / steps
                    out.add(GlideTypingGesture.Detector.Position(
                        from.first + (x - from.first) * t, from.second + (y - from.second) * t,
                    ))
                }
            }
            last = x to y
            previous = letter
        }
        return out
    }

    fun StatisticalGlideTypingClassifier.swipe(points: List<GlideTypingGesture.Detector.Position>): List<String> {
        clear()
        points.forEach { addGesturePoint(it) }
        return getSuggestions(8, true).map { it.toString() }.also { clear() }
    }

    /** Route [letter] through the key printed with [via] instead of its natural one. */

    // ── A finger that is not a ruler ─────────────────────────────────────────────────────────────────────

    /**
     * A trace the way a hand draws it rather than the way the classifier imagines it: every key aimed at
     * with a Gaussian error of [aim] key widths, corners rounded off instead of turned on the spot (the
     * path passes up to a third of a key beside a letter it turns at; a letter it turns back on is
     * reached), a doubled letter passed over
     * without a loop, and a slow wobble over the whole stroke. [trace] is the clean version, kept for the
     * tests that ask whether a word can be found at all; this is the one accuracy is measured on.
     */
    fun humanTrace(
        board: Board,
        word: String,
        random: Random,
        aim: Float,
    ): List<GlideTypingGesture.Detector.Position> {
        val targets = ArrayList<Pair<Float, Float>>()
        var previous: TextKey? = null
        var keyWidth = 0f
        for (letter in word) {
            val key = board.naturalKey(letter) ?: continue
            if (key === previous) continue
            previous = key
            val bounds = key.visibleBounds
            keyWidth = bounds.width
            val sigma = aim * bounds.width
            fun miss() = (random.asJavaRandom().nextGaussian().toFloat()).coerceIn(-2f, 2f) * sigma
            targets.add((bounds.center.x + miss()) to (bounds.center.y + miss()))
        }
        if (targets.isEmpty()) return emptyList()
        // Round every corner: leave the straight line `radius` before the key and rejoin it `radius` after.
        val radius = 0.6f * keyWidth
        val path = ArrayList<Pair<Float, Float>>()
        path.add(targets.first())
        for (i in 1 until targets.size - 1) {
            val (px, py) = targets[i - 1]
            val (cx, cy) = targets[i]
            val (nx, ny) = targets[i + 1]
            val inLen = hypot(cx - px, cy - py)
            val outLen = hypot(nx - cx, ny - cy)
            // How much of a corner there is to cut: nothing on a straight line, and nothing where the
            // finger turns back on itself — it reaches the key it reverses on — most at a right angle.
            val cosTurn = ((cx - px) * (nx - cx) + (cy - py) * (ny - cy)) / maxOf(inLen * outLen, 1e-3f)
            val sinTurn = kotlin.math.sqrt(maxOf(0f, 1f - cosTurn * cosTurn))
            val rIn = minOf(radius * sinTurn, inLen * 0.4f)
            val rOut = minOf(radius * sinTurn, outLen * 0.4f)
            val ax = cx + (px - cx) / maxOf(inLen, 1e-3f) * rIn
            val ay = cy + (py - cy) / maxOf(inLen, 1e-3f) * rIn
            val bx = cx + (nx - cx) / maxOf(outLen, 1e-3f) * rOut
            val by = cy + (ny - cy) / maxOf(outLen, 1e-3f) * rOut
            for (step in 0..4) {
                val t = step / 4f
                val u = 1 - t
                path.add((u * u * ax + 2 * u * t * cx + t * t * bx) to (u * u * ay + 2 * u * t * cy + t * t * by))
            }
        }
        if (targets.size > 1) path.add(targets.last())
        // Points as the touch screen reports them, with a wobble that drifts rather than jitters.
        val out = ArrayList<GlideTypingGesture.Detector.Position>()
        var wobbleX = 0f
        var wobbleY = 0f
        val drift = 0.012f * keyWidth
        val limit = 0.06f * keyWidth
        out.add(GlideTypingGesture.Detector.Position(path[0].first, path[0].second))
        for (i in 1 until path.size) {
            val (fx, fy) = path[i - 1]
            val (tx, ty) = path[i]
            val steps = maxOf(1, (hypot(tx - fx, ty - fy) / TRACE_STEP).toInt())
            for (k in 1..steps) {
                val t = k.toFloat() / steps
                wobbleX = (wobbleX + (random.nextFloat() * 2f - 1f) * drift).coerceIn(-limit, limit)
                wobbleY = (wobbleY + (random.nextFloat() * 2f - 1f) * drift).coerceIn(-limit, limit)
                out.add(GlideTypingGesture.Detector.Position(fx + (tx - fx) * t + wobbleX, fy + (ty - fy) * t + wobbleY))
            }
        }
        return out
    }

    // ── Words to swipe ───────────────────────────────────────────────────────────────────────────────────

    /** A word to swipe, with the words in front of it. */
    class Sample(val word: String, val previous: List<String>)

    /** The context tables of [lang] as the classifier is given them, for the words in [previous]. */
    class Tables(private val lang: String) {
        private val fold: (String) -> String = { DictFold.foldKey(lang, it) }
        private fun table(kind: String) =
            repoFile("app/src/main/assets/ime/dict/${lang}_$kind.txt")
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

    fun swipeable(board: Board, word: String): Boolean =
        word.length >= 2 && word.all { it.isLetter() && board.naturalKey(it) != null } &&
            word.map { board.naturalKey(it) }.distinct().size >= 2

    /** The held-out running text for [lang]: every word long enough to be swiped, known or not. */
    fun text(lang: String, board: Board, limit: Int): List<Sample> {
        val file = repoFile("app/src/test/resources/typing-eval/$lang.txt") ?: return emptyList()
        return file.readLines().mapNotNull { line ->
            val parts = line.split(' ')
            if (parts.size != 3 || !swipeable(board, parts[2])) return@mapNotNull null
            Sample(parts[2], parts.take(2).filter { it != "-" })
        }.take(limit)
    }
}
