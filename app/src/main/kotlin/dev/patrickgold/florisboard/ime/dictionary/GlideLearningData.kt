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

@Dao
abstract class GlideLearningDao {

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
