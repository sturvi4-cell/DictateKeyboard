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
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import dev.patrickgold.florisboard.ime.nlp.LearningGate
import dev.patrickgold.florisboard.ime.text.gestures.GlideSwipe
import dev.patrickgold.florisboard.ime.text.gestures.GlideTraceFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.zip.GZIPOutputStream

internal const val GLIDE_TRACES_TABLE = "glide_traces"
internal const val GLIDE_TRACE_BOARDS_TABLE = "glide_trace_boards"

/** One swipe, as the squeezed line of [GlideTraceFormat]. The row number is its id for good. */
@Entity(tableName = GLIDE_TRACES_TABLE)
class GlideTraceEntry(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id")
    val id: Long = 0,
    @ColumnInfo(typeAffinity = ColumnInfo.BLOB)
    val data: ByteArray,
)

/** A keyboard swipes were made on, stored once however many swipes there are. */
@Entity(
    tableName = GLIDE_TRACE_BOARDS_TABLE,
    indices = [Index(value = ["layout", "geometry"], unique = true)],
)
class GlideTraceBoardEntry(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id")
    val id: Long = 0,
    val layout: String,
    /** [GlideTraceFormat.geometryOf]. */
    val geometry: String,
)

@Dao
interface GlideTraceDao {
    @Insert
    suspend fun insert(entry: GlideTraceEntry): Long

    @Query("SELECT COUNT(*) FROM $GLIDE_TRACES_TABLE")
    suspend fun count(): Long

    @Query("SELECT MAX(id) FROM $GLIDE_TRACES_TABLE")
    suspend fun lastId(): Long?

    @Query("SELECT * FROM $GLIDE_TRACES_TABLE WHERE id > :after ORDER BY id LIMIT :limit")
    suspend fun after(after: Long, limit: Int): List<GlideTraceEntry>

    @Query("DELETE FROM $GLIDE_TRACES_TABLE")
    suspend fun deleteAll()

    @Query("SELECT * FROM $GLIDE_TRACE_BOARDS_TABLE")
    suspend fun boards(): List<GlideTraceBoardEntry>

    @Query("SELECT id FROM $GLIDE_TRACE_BOARDS_TABLE WHERE layout = :layout AND geometry = :geometry LIMIT 1")
    suspend fun boardId(layout: String, geometry: String): Long?

    @Insert
    suspend fun insertBoard(entry: GlideTraceBoardEntry): Long

    @Query("DELETE FROM $GLIDE_TRACE_BOARDS_TABLE")
    suspend fun deleteAllBoards()
}

/**
 * A database of its own rather than more tables beside the learned words: this one only ever grows, and
 * is read by nothing but the export.
 */
@Database(entities = [GlideTraceEntry::class, GlideTraceBoardEntry::class], version = 1)
abstract class GlideTraceDatabase : RoomDatabase() {
    abstract fun dao(): GlideTraceDao

    companion object {
        const val DB_FILE_NAME = "dictate_glide_traces"

        fun new(context: Context): GlideTraceDatabase =
            Room.databaseBuilder(context.applicationContext, GlideTraceDatabase::class.java, DB_FILE_NAME).build()
    }
}

/**
 * The swipes kept for training a better recogniser on later: every swipe that wrote a word, with what
 * became of that word.
 *
 * **Nothing here is ever deleted by the keyboard.** There is no limit, no rotation and no clean-up; the
 * only thing that removes swipes is [deleteAll], which the user asks for and confirms. They stay on the
 * phone, in the app's private storage: nothing is sent anywhere, and the database is not in the system
 * backup (the backup rules list what is, and this is not listed — like the learned words).
 *
 * The only way out is [exportPending], and only when somebody asks for it — the button in the settings,
 * or the owner's computer over USB ([dev.patrickgold.florisboard.ime.text.gestures.GlideTraceExportReceiver]).
 * It never runs by itself: an export is a copy in storage the computer can read, and such a copy is
 * made on request and removed again with [deleteExports] once it has been fetched.
 *
 * A swipe is written once, when it is known what became of it, so nothing is ever updated.
 */
object GlideTraceStore {
    /** Where exports go, under the app's external files — `Android/data/<package>/files/glide-traces`. */
    const val EXPORT_DIR = "glide-traces"

    private const val PREFS = "dictate_glide_traces"
    private const val LAST_EXPORTED = "last_exported_id"
    private const val PAGE = 500

    @Volatile
    private var instance: GlideTraceDatabase? = null

    private fun db(context: Context): GlideTraceDatabase =
        instance ?: synchronized(this) { instance ?: GlideTraceDatabase.new(context).also { instance = it } }

    private fun meta(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Geometry text → the row it is stored in. */
    private val boardRows = HashMap<String, Long>()
    private val writing = Mutex()
    private val exporting = Mutex()

    /** The result of an export: the file, and the swipes in it. */
    class Export(val file: File, val from: Long, val to: Long, val count: Int)

    /**
     * Keeps [swipe], which wrote [word] after [anchor] and came to [outcome].
     *
     * @param permit [LearningGate]'s, from where the word was swiped: no swipe is kept from a place
     *  where nothing is learned.
     */
    suspend fun record(
        permit: LearningGate.Permit,
        context: Context,
        swipe: GlideSwipe,
        lang: String,
        word: String,
        anchor: String,
        outcome: GlideTraceFormat.Outcome,
        meant: String?,
    ) {
        if (swipe.xs.size < 2) return
        val dao = db(context).dao()
        writing.withLock {
            val layout = swipe.board.id
            val geometry = GlideTraceFormat.geometryOf(swipe.board)
            val boardRow = boardRows["$layout|$geometry"]
                ?: (dao.boardId(layout, geometry) ?: dao.insertBoard(GlideTraceBoardEntry(layout = layout, geometry = geometry)))
                    .also { boardRows["$layout|$geometry"] = it }
            val line = GlideTraceFormat.swipeLine(
                swipe, boardRow, System.currentTimeMillis() / 1000L, lang, word, anchor, outcome, meant,
            ) ?: return
            dao.insert(GlideTraceEntry(data = GlideTraceFormat.pack(line)))
        }
    }

    suspend fun count(context: Context): Long = db(context).dao().count()

    /** Bytes the swipes take in the keyboard's own storage. */
    fun sizeBytes(context: Context): Long {
        val app = context.applicationContext
        return listOf("", "-wal", "-shm").sumOf { app.getDatabasePath(GlideTraceDatabase.DB_FILE_NAME + it).length() }
    }

    /** The exported files still lying on the phone: how many, and their bytes. */
    fun exports(context: Context): Pair<Int, Long> {
        val files = exportDir(context.applicationContext)?.listFiles().orEmpty()
        return files.size to files.sumOf { it.length() }
    }

    /**
     * Removes the exported files, once they have been fetched; the number removed. The swipes
     * themselves stay in the database, and are not exported a second time.
     */
    suspend fun deleteExports(context: Context): Int = withContext(Dispatchers.IO) {
        exporting.withLock { exportDir(context.applicationContext)?.listFiles().orEmpty().count { it.delete() } }
    }

    private fun exportDir(context: Context): File? = context.getExternalFilesDir(null)?.let { File(it, EXPORT_DIR) }

    /**
     * Writes the swipes not exported yet into a new file, `traces-<first>-<last>.jsonl.gz`, and
     * remembers how far it got; null when there are none, or there is nowhere to write. The swipes stay
     * in the database — an export is a copy to take away, not a move.
     */
    suspend fun exportPending(context: Context): Export? = withContext(Dispatchers.IO) {
        exporting.withLock {
            val app = context.applicationContext
            val dao = db(app).dao()
            val from = meta(app).getLong(LAST_EXPORTED, 0L)
            val last = dao.lastId() ?: return@withLock null
            if (last <= from) return@withLock null
            val dir = exportDir(app)?.also { it.mkdirs() }?.takeIf { it.isDirectory } ?: return@withLock null
            val boards = dao.boards().associateBy { it.id }
            val partial = File(dir, "traces.partial")
            var first = 0L
            var to = from
            var count = 0
            GZIPOutputStream(partial.outputStream().buffered()).bufferedWriter(Charsets.UTF_8).use { out ->
                // Every file stands alone: it carries the boards its swipes were made on.
                for (board in boards.values) {
                    out.write(GlideTraceFormat.boardLine(board.id, board.layout, board.geometry))
                    out.write("\n")
                }
                while (true) {
                    val rows = dao.after(to, PAGE)
                    if (rows.isEmpty()) break
                    for (row in rows) {
                        if (first == 0L) first = row.id
                        out.write(GlideTraceFormat.withId(row.id, GlideTraceFormat.unpack(row.data)))
                        out.write("\n")
                        to = row.id
                        count++
                    }
                }
            }
            if (count == 0) {
                partial.delete()
                return@withLock null
            }
            val file = File(dir, "traces-%07d-%07d.jsonl.gz".format(first, to))
            if (!partial.renameTo(file)) return@withLock null
            meta(app).edit().putLong(LAST_EXPORTED, to).apply()
            Export(file, first, to, count)
        }
    }

    /**
     * Removes every swipe from the phone, exported files included. Only ever on the user's word. The
     * numbering goes on from where it was, so a later export cannot be mistaken for an earlier one.
     */
    suspend fun deleteAll(context: Context) = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        writing.withLock {
            val dao = db(app).dao()
            val last = dao.lastId()
            dao.deleteAll()
            dao.deleteAllBoards()
            boardRows.clear()
            if (last != null) meta(app).edit().putLong(LAST_EXPORTED, last).apply()
            runCatching { db(app).openHelper.writableDatabase.execSQL("VACUUM") }
        }
        exporting.withLock { exportDir(app)?.listFiles()?.forEach { it.delete() } }
        Unit
    }
}
