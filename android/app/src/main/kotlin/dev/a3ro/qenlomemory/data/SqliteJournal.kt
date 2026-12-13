package dev.a3ro.qenlomemory.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import dev.a3ro.qenlomemory.engine.Journal
import dev.a3ro.qenlomemory.engine.Kind
import dev.a3ro.qenlomemory.engine.Memory
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Memories on disk: one sqlite table with the desktop's columns, plus each current memory's vector and the
 * model that made it. A vector from another model is ignored on load, and the engine embeds that text again.
 */
class SqliteJournal(context: Context, private val model: String) :
    SQLiteOpenHelper(context, "memories.db", null, 1), Journal {

    private var last = -1L

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE memories(id INTEGER PRIMARY KEY, kind TEXT NOT NULL, text TEXT NOT NULL,
            agent TEXT NOT NULL, project TEXT NOT NULL DEFAULT '', created INTEGER NOT NULL, key TEXT,
            superseded_by INTEGER, superseded_at INTEGER, tentative INTEGER, contested_by INTEGER,
            vector BLOB, model TEXT)""")
        db.execSQL("CREATE TABLE meta(name TEXT PRIMARY KEY, value INTEGER NOT NULL)") // the last id handed out
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {}

    override fun load(): List<Pair<Memory, FloatArray?>> {
        val out = ArrayList<Pair<Memory, FloatArray?>>()
        readableDatabase.rawQuery("SELECT * FROM memories ORDER BY id", null).use { c ->
            while (c.moveToNext()) {
                val vector = if (c.str("model") == model) c.getBlob(c.getColumnIndexOrThrow("vector"))?.let(::floats) else null
                out.add(memory(c) to vector)
            }
        }
        return out
    }

    @Synchronized
    override fun nextId(): Long {
        val db = writableDatabase
        if (last < 0) {
            val stored = db.rawQuery("SELECT value FROM meta WHERE name = 'last_id'", null).use { if (it.moveToFirst()) it.getLong(0) else 0L }
            val max = db.rawQuery("SELECT IFNULL(MAX(id), 0) FROM memories", null).use { it.moveToFirst(); it.getLong(0) }
            last = maxOf(stored, max)
        }
        last += 1 // ids are never reused, like the desktop's AUTOINCREMENT
        db.execSQL("INSERT OR REPLACE INTO meta(name, value) VALUES ('last_id', ?)", arrayOf<Any>(last))
        return last
    }

    override fun insert(memory: Memory, vector: FloatArray) {
        writableDatabase.insertOrThrow("memories", null, values(memory).apply {
            put("vector", bytes(vector)); put("model", model)
        })
    }

    override fun update(memory: Memory) {
        val v = values(memory)
        if (!memory.current) { v.putNull("vector"); v.putNull("model") } // replaced memories leave search for good
        writableDatabase.update("memories", v, "id = ?", arrayOf(memory.id.toString()))
    }

    override fun delete(id: Long) {
        writableDatabase.delete("memories", "id = ?", arrayOf(id.toString()))
    }

    override fun <T> transaction(block: () -> T): T {
        val db = writableDatabase
        db.beginTransaction()
        try {
            return block().also { db.setTransactionSuccessful() }
        } finally {
            db.endTransaction()
        }
    }

    private fun values(m: Memory) = ContentValues().apply {
        put("id", m.id); put("kind", m.kind.label); put("text", m.text); put("agent", m.agent); put("project", m.project)
        put("created", m.created); put("key", m.key); put("superseded_by", m.supersededBy); put("superseded_at", m.supersededAt)
        put("tentative", if (m.tentative) 1 else null); put("contested_by", m.contestedBy)
    }

    private fun memory(c: Cursor) = Memory(
        id = c.getLong(c.getColumnIndexOrThrow("id")), kind = Kind.of(c.str("kind")!!), text = c.str("text")!!,
        agent = c.str("agent")!!, project = c.str("project") ?: "", created = c.getLong(c.getColumnIndexOrThrow("created")),
        key = c.str("key"), supersededBy = c.long("superseded_by"), supersededAt = c.long("superseded_at"),
        tentative = c.long("tentative") != null, contestedBy = c.long("contested_by"),
    )

    private fun Cursor.str(col: String) = getColumnIndexOrThrow(col).let { if (isNull(it)) null else getString(it) }
    private fun Cursor.long(col: String) = getColumnIndexOrThrow(col).let { if (isNull(it)) null else getLong(it) }

    companion object {
        fun bytes(v: FloatArray): ByteArray =
            ByteBuffer.allocate(v.size * 4).order(ByteOrder.LITTLE_ENDIAN).apply { asFloatBuffer().put(v) }.array()

        fun floats(b: ByteArray): FloatArray =
            FloatArray(b.size / 4).also { ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(it) }
    }
}
