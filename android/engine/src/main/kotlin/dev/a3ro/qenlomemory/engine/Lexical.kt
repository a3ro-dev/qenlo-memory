package dev.a3ro.qenlomemory.engine

import kotlin.math.ln

/**
 * BM25 over the memories' words, scored exactly as sqlite FTS5's bm25() scores the desktop query
 * `words MATCH '"w1" OR "w2"'`: k1 1.2, b 0.75, one column, idf ln((N - n + 0.5) / (n + 0.5)) floored at 1e-6,
 * where n is how many rows contain the phrase and N and the average length count every row in the index.
 * A phrase of several tokens ("staging.db.port") only counts where its tokens sit next to each other.
 *
 * Returned scores are positive, higher is better (store.py negates fts5's lower-is-better score the same way).
 */
class LexicalIndex {
    private val docs = HashMap<Long, List<String>>()
    private val postings = HashMap<String, HashMap<Long, IntArray>>() // token -> row -> positions
    private var totalTokens = 0L

    val size get() = docs.size

    fun put(id: Long, text: String) {
        remove(id)
        val tokens = Fts.tokens(text)
        docs[id] = tokens
        totalTokens += tokens.size
        val positions = HashMap<String, MutableList<Int>>()
        tokens.forEachIndexed { i, t -> positions.getOrPut(t) { ArrayList() }.add(i) }
        for ((t, p) in positions) postings.getOrPut(t) { HashMap() }[id] = p.toIntArray()
    }

    fun remove(id: Long) {
        val tokens = docs.remove(id) ?: return
        totalTokens -= tokens.size
        for (t in tokens.toSet()) {
            val rows = postings[t] ?: continue
            rows.remove(id)
            if (rows.isEmpty()) postings.remove(t)
        }
    }

    /** rows where the phrase occurs, with how often. */
    private fun phraseHits(phrase: List<String>): Map<Long, Int> {
        val first = postings[phrase[0]] ?: return emptyMap()
        if (phrase.size == 1) return first.mapValues { it.value.size }
        val rest = phrase.drop(1).map { postings[it] ?: return emptyMap() }
        val out = HashMap<Long, Int>()
        for ((row, starts) in first) {
            val next = rest.map { it[row] ?: IntArray(0) }
            if (next.any { it.isEmpty() }) continue
            val count = starts.count { s -> next.withIndex().all { (j, pos) -> pos.binarySearch(s + j + 1) >= 0 } }
            if (count > 0) out[row] = count
        }
        return out
    }

    /**
     * The best k rows for a query text, after [keep] drops rows (store.py filters kind in the same SQL, after
     * idf is already fixed by the whole index). Ties go to the lower id.
     */
    fun search(query: String, k: Int, keep: (Long) -> Boolean = { true }): List<Pair<Long, Double>> {
        val phrases = Fts.queryPhrases(query)
        if (phrases.isEmpty() || docs.isEmpty()) return emptyList()
        val n = docs.size.toDouble()
        val avgdl = totalTokens / n
        val score = HashMap<Long, Double>()
        for (phrase in phrases) {
            val hits = phraseHits(phrase)
            if (hits.isEmpty()) continue
            var idf = ln((n - hits.size + 0.5) / (hits.size + 0.5))
            if (idf <= 0.0) idf = 1e-6
            for ((row, tf) in hits) {
                val dl = docs.getValue(row).size
                val part = idf * (tf * (K1 + 1)) / (tf + K1 * (1 - B + B * dl / avgdl))
                score[row] = (score[row] ?: 0.0) + part
            }
        }
        return score.entries.filter { keep(it.key) }
            .sortedWith(compareByDescending<Map.Entry<Long, Double>> { it.value }.thenBy { it.key })
            .take(k).map { it.key to it.value }
    }

    companion object {
        const val K1 = 1.2
        const val B = 0.75
    }
}
