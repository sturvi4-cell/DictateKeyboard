/*
 * Copyright (C) 2026 DevEmperor (Dictate)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package dev.patrickgold.florisboard.ime.dictionary

import android.content.Context
import dev.patrickgold.florisboard.ime.nlp.LearningGate
import dev.patrickgold.florisboard.ime.nlp.latin.WordLearningGate
import dev.patrickgold.florisboard.ime.text.gestures.GlideKeyOffsets
import org.florisboard.lib.kotlin.guardedByLock

/**
 * The one read/write path for what the keyboard has learned from the user's swipes, in the learned
 * words' database ([LearnedWordsStore]) and under the same rules: nothing is written without a
 * [LearningGate.Permit], and everything here goes when the user has the keyboard forget what it learned.
 *
 * Holds no policy, like its neighbour: which swipe counts as corrected is
 * [dev.patrickgold.florisboard.ime.text.gestures.GlideCorrectionTracker], and what a correction is worth
 * to the next swipe is [GlidePersonalData].
 */
object GlideLearningStore {

    /** Corrections kept per language before the weakest are dropped. */
    const val MAX_CONFUSIONS_PER_LANG = 4_000

    /** A correction whose decayed count has fallen below this is forgotten. */
    private const val PRUNE_MIN_SCORE = 0.2

    /**
     * Words whose use is counted, per language. Nobody's active vocabulary is this large; past it the
     * table is counting words met once, which the decay would drop anyway.
     */
    const val MAX_USAGE_PER_LANG = 20_000

    /** A word used this little and not for [USAGE_MAX_AGE_DAYS] is dropped. */
    private const val USAGE_MIN_SCORE = 0.5
    private const val USAGE_MAX_AGE_DAYS = 90

    private val data = guardedByLock { mutableMapOf<String, GlidePersonalData>() }

    /** `lang|layout` → where the keys of that layout are passed. Kept in memory once read; there are few. */
    private val keyOffsets = guardedByLock { mutableMapOf<String, GlideKeyOffsets>() }

    private suspend fun keyOffsetsOf(context: Context, lang: String, layout: String): GlideKeyOffsets =
        keyOffsets.withLock { cache ->
            cache.getOrPut("$lang|$layout") {
                GlideKeyOffsets().also { offsets ->
                    for (row in dao(context).keyOffsetsFor(lang, layout)) offsets.restore(row.code, row.n, row.dx, row.dy)
                }
            }
        }

    /** Where the user passes the keys of [layout], to swipe by; null while too little is known. */
    suspend fun keyOffsets(context: Context, lang: String, layout: String): GlideKeyOffsets.Applied? =
        keyOffsetsOf(context, lang, layout).applied()

    /** A confirmed swipe passed the keys [codes] this far from their centres. */
    suspend fun noteKeyPasses(
        permit: LearningGate.Permit,
        context: Context,
        lang: String,
        layout: String,
        codes: IntArray,
        dx: FloatArray,
        dy: FloatArray,
    ) {
        val offsets = keyOffsetsOf(context, lang, layout)
        for (i in codes.indices) offsets.add(codes[i], dx[i], dy[i])
        val known = offsets.snapshot()
        dao(context).putKeyOffsets(
            codes.distinct().mapNotNull { code ->
                known[code]?.let { GlideKeyOffsetEntry(lang = lang, layout = layout, code = code, n = it.n, dx = it.dx, dy = it.dy) }
            },
        )
    }

    private fun dao(context: Context) = LearnedWordsStore.database(context).glideDao()

    private fun nowSeconds(): Long = System.currentTimeMillis() / 1000L

    internal suspend fun invalidate(lang: String? = null) {
        data.withLock { cache -> if (lang == null) cache.clear() else cache.remove(lang) }
    }

    /** What has been learned for [lang], decayed as of now. Cached until the next write. */
    suspend fun data(context: Context, lang: String): GlidePersonalData = data.withLock { cache ->
        cache.getOrPut(lang) {
            GlidePersonalData.of(
                confusions = dao(context).confusionsFor(lang),
                usage = dao(context).usageFor(lang),
                now = nowSeconds(),
            )
        }
    }

    suspend fun noteConfusion(
        permit: LearningGate.Permit,
        context: Context,
        lang: String,
        wrong: String,
        intended: String,
        prev: String,
    ) {
        if (wrong.isEmpty() || intended.isEmpty() || wrong == intended) return
        dao(context).noteConfusion(lang, wrong, intended, prev, nowSeconds())
        invalidate(lang)
    }

    /**
     * One more use of the word [key]. Unlike a correction this happens at every word, so what is cached
     * is brought up to date in place rather than thrown away and read again.
     */
    suspend fun noteUsage(permit: LearningGate.Permit, context: Context, lang: String, key: String) {
        if (key.isEmpty()) return
        dao(context).noteUsage(lang, key, nowSeconds())
        data.withLock { cache -> cache[lang]?.used(key) }
    }

    /** Whether anything at all has been learned from swipes. */
    suspend fun isEmpty(context: Context): Boolean = with(dao(context)) {
        countConfusions() == 0 && countUsage() == 0 && countKeyOffsets() == 0
    }

    /** Everything learned from swipes, gone — the swipe half of "forget what you picked up". */
    suspend fun forgetAll(context: Context) {
        dao(context).deleteAllConfusions()
        dao(context).deleteAllUsage()
        dao(context).deleteAllKeyOffsets()
        keyOffsets.withLock { it.clear() }
        invalidate()
    }

    /** Drops what has decayed away for [lang], then whatever still exceeds the cap, weakest first. */
    suspend fun prune(context: Context, lang: String) {
        val dao = dao(context)
        val now = nowSeconds()
        val scored = dao.confusionsFor(lang).map { it to WordLearningGate.decayedScore(it.count, it.lastUsed, now) }
        val gone = scored.filter { it.second < PRUNE_MIN_SCORE }.map { it.first.id } +
            scored.filter { it.second >= PRUNE_MIN_SCORE }.sortedByDescending { it.second }
                .drop(MAX_CONFUSIONS_PER_LANG).map { it.first.id }
        gone.chunked(500).forEach { dao.deleteConfusions(it) }

        val cutoff = now - USAGE_MAX_AGE_DAYS * 86_400L
        val used = dao.usageFor(lang).map { it to WordLearningGate.decayedScore(it.count, it.lastUsed, now) }
        val (stale, live) = used.partition { it.second < USAGE_MIN_SCORE && it.first.lastUsed < cutoff }
        val unused = stale.map { it.first.id } +
            live.sortedByDescending { it.second }.drop(MAX_USAGE_PER_LANG).map { it.first.id }
        unused.chunked(500).forEach { dao.deleteUsage(it) }

        if (gone.isNotEmpty() || unused.isNotEmpty()) invalidate(lang)
    }

    // ── Backup ───────────────────────────────────────────────────────────────────────────────────

    suspend fun exportConfusions(context: Context): List<GlideConfusionEntry> = dao(context).allConfusions()

    suspend fun exportUsage(context: Context): List<WordUsageEntry> = dao(context).allUsage()

    suspend fun exportKeyOffsets(context: Context): List<GlideKeyOffsetEntry> = dao(context).allKeyOffsets()

    suspend fun importAll(
        context: Context,
        confusions: List<GlideConfusionEntry>,
        usage: List<WordUsageEntry>,
        keyOffsets: List<GlideKeyOffsetEntry>,
    ) {
        val dao = dao(context)
        for (entry in confusions) dao.mergeConfusion(entry)
        for (entry in usage) dao.mergeUsage(entry)
        // Of two accounts of the same key, the one that has seen more of it.
        val here = dao.allKeyOffsets().associateBy { Triple(it.lang, it.layout, it.code) }
        dao.putKeyOffsets(
            keyOffsets.filter { it.n > (here[Triple(it.lang, it.layout, it.code)]?.n ?: 0) }.map { it.copy(id = 0) },
        )
        this.keyOffsets.withLock { it.clear() }
        invalidate()
    }
}
