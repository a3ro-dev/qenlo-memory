package dev.a3ro.qenlomemory.engine

/**
 * Exact nearest-neighbour search over current memories. On the desktop this is the qenlo core; a phone holds a few
 * thousand memories, where reading every vector takes about a millisecond, so exact search loses nothing.
 * Vectors are unit length, so cosine similarity is the dot product.
 */
class VectorIndex(val dim: Int) {
    private class Row(val kind: Kind, val created: Long, val vector: FloatArray)
    private val rows = LinkedHashMap<Long, Row>()

    val size get() = rows.size

    fun put(id: Long, kind: Kind, created: Long, vector: FloatArray) {
        require(vector.size == dim) { "vector has ${vector.size} numbers, the index holds $dim" }
        rows[id] = Row(kind, created, vector)
    }

    fun remove(id: Long) { rows.remove(id) }

    /** the k most similar, best first, optionally only one kind and only memories created in [from, to]. */
    fun search(query: FloatArray, k: Int, kind: Kind? = null, from: Long? = null, to: Long? = null): List<Pair<Long, Double>> {
        val scored = ArrayList<Pair<Long, Double>>()
        for ((id, r) in rows) {
            if (kind != null && r.kind != kind) continue
            if (from != null && r.created < from) continue
            if (to != null && r.created > to) continue
            var dot = 0.0
            for (i in 0 until dim) dot += query[i] * r.vector[i]
            scored.add(id to dot)
        }
        return scored.sortedWith(compareByDescending<Pair<Long, Double>> { it.second }.thenBy { it.first }).take(k)
    }
}
