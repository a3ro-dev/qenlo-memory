package dev.a3ro.qenlomemory.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The keyword channel against python's sqlite FTS5 on the same rows and queries. */
class FtsParityTest {
    private val fx = Fixtures.json("fts.json")
    private val docs = fx.getJSONArray("docs").strings()

    @Test
    fun `tokens and porter stems match fts5vocab for every row`() {
        val expected = fx.getJSONArray("tokens").strings()
        val wrong = docs.indices.filter { Fts.tokens(docs[it]).joinToString(" ") != expected[it] }
        val first = wrong.firstOrNull()?.let { i ->
            val got = Fts.tokens(docs[i]); val want = expected[i].split(" ")
            got.zip(want).firstOrNull { (a, b) -> a != b }?.let { "row $i: got ${it.first}, sqlite has ${it.second}" }
                ?: "row $i: got ${got.size} tokens, sqlite has ${want.size}"
        }
        assertTrue(wrong.isEmpty(), "${wrong.size} of ${docs.size} rows differ; $first")
    }

    @Test
    fun `bm25 ranking and scores match sqlite`() {
        val index = LexicalIndex()
        docs.forEachIndexed { i, d -> index.put(i + 1L, d) }
        val queries = fx.getJSONArray("queries")
        for (q in 0 until queries.length()) {
            val case = queries.getJSONObject(q)
            val want = case.getJSONArray("hits").let { a -> (0 until a.length()).map { a.getJSONArray(it) } }
            val got = index.search(case.getString("query"), 64)
            assertEquals(want.size, got.size, "hit count for \"${case.getString("query")}\"")
            for ((j, w) in want.withIndex()) {
                assertEquals(w.getDouble(1), got[j].second, 1e-9, "score of hit $j for \"${case.getString("query")}\"")
                // sqlite breaks exact ties its own way; compare ids only where the score is not tied
                val tied = want.count { it.getDouble(1) == w.getDouble(1) } > 1
                if (!tied) assertEquals(w.getLong(0), got[j].first, "hit $j for \"${case.getString("query")}\"")
            }
        }
    }
}
