package dev.a3ro.qenlomemory.engine

/** The four kinds qenlo-memory sorts memories into, as on the desktop. */
enum class Kind { EPISODIC, SEMANTIC, PROCEDURAL, LONG_TERM;
    val label get() = name.lowercase()
    companion object { fun of(label: String) = entries.first { it.label == label } }
}

/**
 * One saved memory. Field for field the desktop's `memories` row, so an export from one reads into the other.
 * [agent] is who saved it: on the phone, the app it came from ("chatgpt", "gemini") or "you".
 */
data class Memory(
    val id: Long,
    val kind: Kind,
    val text: String,
    val agent: String,
    val project: String = "",
    val created: Long,
    val key: String? = null,
    val supersededBy: Long? = null,
    val supersededAt: Long? = null,
    val tentative: Boolean = false,
    val contestedBy: Long? = null,
) {
    val current get() = supersededBy == null
}

/** A recall hit: the memory and its blended score (0.5 meaning + 0.5 words + 0.4 time before query coverage). */
data class Hit(val memory: Memory, val score: Double)

/** A current memory that is probably about the same thing as a new one, and why it may disagree ("" if not). */
data class Related(val memory: Memory, val similarity: Double, val conflict: String)

/** What remember() did. */
data class Saved(val memory: Memory, val duplicate: Boolean, val replaced: Long?, val related: List<Related>)

/** A write that lost a race or would contradict a current memory; nothing was saved. */
class Conflict(message: String) : Exception(message)

/**
 * Where memories live between app starts. The engine keeps everything in RAM (a phone's store is small: 10,000
 * memories is about 15 MB of vectors) and tells the journal about every change. The app's journal is sqlite;
 * the tests use [InMemoryJournal].
 */
interface Journal {
    fun load(): List<Pair<Memory, FloatArray?>> // vectors only for current memories
    fun nextId(): Long
    fun insert(memory: Memory, vector: FloatArray)
    fun update(memory: Memory)                  // supersession, contested/tentative flags; the vector may be dropped
    fun delete(id: Long)
    /** Roll back every journal change if the block or commit fails. */
    fun <T> transaction(block: () -> T): T
}

class InMemoryJournal : Journal {
    val rows = LinkedHashMap<Long, Memory>()
    val vectors = HashMap<Long, FloatArray>()
    private var last = 0L
    override fun <T> transaction(block: () -> T): T {
        val savedRows = LinkedHashMap(rows)
        val savedVectors = HashMap(vectors)
        val savedLast = last
        try {
            return block()
        } catch (failure: Throwable) {
            rows.clear()
            rows.putAll(savedRows)
            vectors.clear()
            vectors.putAll(savedVectors)
            last = savedLast
            throw failure
        }
    }

    override fun load() = rows.values.map { it to vectors[it.id] }
    override fun nextId() = ++last
    override fun insert(memory: Memory, vector: FloatArray) { rows[memory.id] = memory; vectors[memory.id] = vector }
    override fun update(memory: Memory) {
        rows[memory.id] = memory
        if (!memory.current) vectors.remove(memory.id)
    }
    override fun delete(id: Long) { rows.remove(id); vectors.remove(id) }
}
