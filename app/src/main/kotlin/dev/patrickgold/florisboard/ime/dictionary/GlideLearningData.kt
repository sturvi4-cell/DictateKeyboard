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

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.serialization.Serializable

internal const val GLIDE_CONFUSIONS_TABLE = "glide_confusions"

/**
 * A swipe that wrote one word where the user meant another, and how often.
 *
 * Kept next to the learned words because it is the same kind of thing — what this user's writing has
 * shown — and has to go where they go: into the backup, and away when the user asks the keyboard to
 * forget. It is not a learned pair ([LearnedBigramEntry]): that one says which word follows which, this
 * one says which word a swipe is mistaken for.
 *
 * One row per ([wrong], [intended], [prev]), counted, rather than a row per event. Nothing reads the
 * events one by one, and the swipe itself — the path, the candidates — is kept elsewhere, by the trace
 * log, when that is switched on.
 */
@Serializable
@Entity(
    tableName = GLIDE_CONFUSIONS_TABLE,
    indices = [Index(value = ["lang", "wrong", "intended", "prev"], unique = true)],
)
data class GlideConfusionEntry(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id")
    val id: Long = 0,
    val lang: String,
    /** The word that was written, folded (`DictFold.foldKey`). */
    val wrong: String,
    /** The word that was meant, folded. */
    val intended: String,
    /** The word in front of it, folded; empty at the start of a sentence or after a mark. */
    val prev: String,
    val count: Int,
    /** Epoch seconds of the latest correction; the input to the decay. */
    val lastUsed: Long,
)

internal const val WORD_USAGE_TABLE = "word_usage"

/**
 * How often the user has written a word the dictionary already has, and when last.
 *
 * The learned words count what is typed out on the keys, and only the words no dictionary knew
 * ([LearnedWordEntry]). This counts the other way of writing: a word swiped and left standing, or
 * picked from the strip over a swipe. So one use of a word is counted in one of the two tables and
 * never in both.
 */
@Serializable
@Entity(
    tableName = WORD_USAGE_TABLE,
    indices = [Index(value = ["lang", "key"], unique = true)],
)
data class WordUsageEntry(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id")
    val id: Long = 0,
    val lang: String,
    /** The word, folded (`DictFold.foldKey`). */
    val key: String,
    val count: Int,
    /** Epoch seconds of the latest use; the input to the decay. */
    val lastUsed: Long,
)

internal const val GLIDE_KEY_OFFSETS_TABLE = "glide_key_offsets"

/**
 * Where the user's finger passes one key of one layout, relative to its centre
 * ([dev.patrickgold.florisboard.ime.text.gestures.GlideKeyOffsets]).
 */
@Serializable
@Entity(
    tableName = GLIDE_KEY_OFFSETS_TABLE,
    indices = [Index(value = ["lang", "layout", "code"], unique = true)],
)
data class GlideKeyOffsetEntry(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id")
    val id: Long = 0,
    val lang: String,
    /** The arrangement of the keys ([dev.patrickgold.florisboard.ime.text.gestures.GlideBoard.id]). */
    val layout: String,
    /** The key, by the code of its letter. */
    val code: Int,
    /** Passes seen. */
    val n: Int,
    /** Their mean: right of the centre in key widths, below it in key heights. */
    val dx: Float,
    val dy: Float,
)

@Dao
abstract class GlideLearningDao {

    // ── Where the keys are passed ────────────────────────────────────────────────────────────────

    @Query("SELECT * FROM $GLIDE_KEY_OFFSETS_TABLE WHERE lang = :lang AND layout = :layout")
    abstract suspend fun keyOffsetsFor(lang: String, layout: String): List<GlideKeyOffsetEntry>

    @Query("SELECT * FROM $GLIDE_KEY_OFFSETS_TABLE")
    abstract suspend fun allKeyOffsets(): List<GlideKeyOffsetEntry>

    /** Stores [rows], each in place of what was there for its key. */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun putKeyOffsets(rows: List<GlideKeyOffsetEntry>)

    @Query("DELETE FROM $GLIDE_KEY_OFFSETS_TABLE")
    abstract suspend fun deleteAllKeyOffsets()

    @Query("SELECT COUNT(*) FROM $GLIDE_KEY_OFFSETS_TABLE")
    abstract suspend fun countKeyOffsets(): Int

    @Query("SELECT COUNT(*) FROM $WORD_USAGE_TABLE")
    abstract suspend fun countUsage(): Int

    // ── Words in use ─────────────────────────────────────────────────────────────────────────────

    @Query("SELECT * FROM $WORD_USAGE_TABLE WHERE lang = :lang")
    abstract suspend fun usageFor(lang: String): List<WordUsageEntry>

    @Query("SELECT * FROM $WORD_USAGE_TABLE")
    abstract suspend fun allUsage(): List<WordUsageEntry>

    @Query("SELECT * FROM $WORD_USAGE_TABLE WHERE lang = :lang AND key = :key LIMIT 1")
    abstract suspend fun findUsage(lang: String, key: String): WordUsageEntry?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    abstract suspend fun insertUsage(entry: WordUsageEntry): Long

    @Query("UPDATE $WORD_USAGE_TABLE SET count = :count, lastUsed = :now WHERE id = :id")
    abstract suspend fun setUsage(id: Long, count: Int, now: Long)

    @Query("DELETE FROM $WORD_USAGE_TABLE WHERE id IN (:ids)")
    abstract suspend fun deleteUsage(ids: List<Long>)

    @Query("DELETE FROM $WORD_USAGE_TABLE")
    abstract suspend fun deleteAllUsage()

    /** One more use of [key]. */
    @Transaction
    open suspend fun noteUsage(lang: String, key: String, now: Long) {
        val existing = findUsage(lang, key)
        if (existing != null) {
            setUsage(existing.id, existing.count + 1, now)
        } else {
            insertUsage(WordUsageEntry(lang = lang, key = key, count = 1, lastUsed = now))
        }
    }

    @Transaction
    open suspend fun mergeUsage(entry: WordUsageEntry) {
        val existing = findUsage(entry.lang, entry.key)
        if (existing == null) {
            insertUsage(entry.copy(id = 0))
        } else {
            setUsage(existing.id, maxOf(existing.count, entry.count), maxOf(existing.lastUsed, entry.lastUsed))
        }
    }

    // ── Swipes corrected ─────────────────────────────────────────────────────────────────────────

    @Query("SELECT * FROM $GLIDE_CONFUSIONS_TABLE WHERE lang = :lang")
    abstract suspend fun confusionsFor(lang: String): List<GlideConfusionEntry>

    @Query("SELECT * FROM $GLIDE_CONFUSIONS_TABLE")
    abstract suspend fun allConfusions(): List<GlideConfusionEntry>

    @Query(
        "SELECT * FROM $GLIDE_CONFUSIONS_TABLE " +
            "WHERE lang = :lang AND wrong = :wrong AND intended = :intended AND prev = :prev LIMIT 1",
    )
    abstract suspend fun findConfusion(lang: String, wrong: String, intended: String, prev: String): GlideConfusionEntry?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    abstract suspend fun insertConfusion(entry: GlideConfusionEntry): Long

    @Query("UPDATE $GLIDE_CONFUSIONS_TABLE SET count = :count, lastUsed = :now WHERE id = :id")
    abstract suspend fun setConfusion(id: Long, count: Int, now: Long)

    @Query("DELETE FROM $GLIDE_CONFUSIONS_TABLE WHERE id IN (:ids)")
    abstract suspend fun deleteConfusions(ids: List<Long>)

    @Query("DELETE FROM $GLIDE_CONFUSIONS_TABLE")
    abstract suspend fun deleteAllConfusions()

    @Query("SELECT COUNT(*) FROM $GLIDE_CONFUSIONS_TABLE")
    abstract suspend fun countConfusions(): Int

    /** One more correction of [wrong] into [intended] after [prev]. */
    @Transaction
    open suspend fun noteConfusion(lang: String, wrong: String, intended: String, prev: String, now: Long) {
        val existing = findConfusion(lang, wrong, intended, prev)
        if (existing != null) {
            setConfusion(existing.id, existing.count + 1, now)
        } else {
            insertConfusion(
                GlideConfusionEntry(lang = lang, wrong = wrong, intended = intended, prev = prev, count = 1, lastUsed = now),
            )
        }
    }

    /** A backup row coming back: the higher count and the later date win, as for the learned words. */
    @Transaction
    open suspend fun mergeConfusion(entry: GlideConfusionEntry) {
        val existing = findConfusion(entry.lang, entry.wrong, entry.intended, entry.prev)
        if (existing == null) {
            insertConfusion(entry.copy(id = 0))
        } else {
            setConfusion(existing.id, maxOf(existing.count, entry.count), maxOf(existing.lastUsed, entry.lastUsed))
        }
    }
}
