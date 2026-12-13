package dev.a3ro.qenlomemory.engine

import kotlin.math.sqrt
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * remember / recall / history / forget / confirm behaviour, with a stand-in embedder so the rules are tested
 * without the model: texts in [near] share one direction (cosine 0.95 between them), every other text gets its own.
 */
class EngineTest {
    private class FakeEmbedder(private val near: Set<String> = emptySet(), private val words: Boolean = false) : Embedder {
        override val name = "fake"
        override val dim = 32
        private val base = unit(FloatArray(dim) { Random(1).nextFloat() - 0.5f })
        override fun embed(texts: List<String>, query: Boolean) = texts.map { t ->
            if (words) return@map bagOfWords(t)
            val own = unit(FloatArray(dim) { Random(t.lowercase().hashCode()).nextFloat() - 0.5f })
            if (t in near || near.any { it.equals(t, ignoreCase = true) }) unit(FloatArray(dim) { base[it] * 3f + own[it] * 0.3f }) else own
        }
        // meaning, roughly: texts that share words point the same way
        private fun bagOfWords(t: String): FloatArray {
            val v = FloatArray(dim) { 0.01f }
            Fts.tokens(t).forEach { v[Math.floorMod(it.hashCode(), dim)] += 1f }
            return unit(v)
        }
        private fun unit(v: FloatArray): FloatArray { val n = sqrt(v.sumOf { (it * it).toDouble() }).toFloat(); return FloatArray(v.size) { v[it] / n } }
    }

    private var time = 1_000_000L
    private fun engine(near: Set<String> = emptySet(), journal: Journal = InMemoryJournal(), words: Boolean = false) =
        QenloMemory(FakeEmbedder(near, words), journal, clock = { time++ })

    @Test
    fun `secrets are redacted and empty text refused`() {
        val e = engine()
        assertEquals("my password is [redacted]", e.remember("my password is hunter2abc").memory.text)
        assertFailsWith<IllegalArgumentException> { e.remember("   ") }
    }

    @Test
    fun `only the exact same text is a duplicate`() {
        val e = engine()
        val a = e.remember("The DB listens on port 5433")
        val b = e.remember("the db listens on port 5433")
        assertTrue(b.duplicate); assertEquals(a.memory.id, b.memory.id)
        assertFalse(e.remember("the db listens on port 5433", kind = Kind.EPISODIC).duplicate) // another kind is not
        assertEquals(2, e.size)
    }

    @Test
    fun `replaces keeps the old version as history and out of search`() {
        val e = engine()
        val old = e.remember("staging port is 5432").memory
        val new = e.remember("staging port is 5433", replaces = old.id)
        assertEquals(old.id, new.replaced)
        assertEquals(listOf(old.id, new.memory.id), e.history(old.id).map { it.id })
        assertEquals(listOf(new.memory.id), e.recall("staging port", k = 5).map { it.memory.id })
        val conflict = assertFailsWith<Conflict> { e.remember("staging port is 6000", replaces = old.id) }
        assertTrue("already replaced" in conflict.message!!)
    }

    @Test
    fun `a key replaces the current memory with that key, and expect guards it`() {
        val e = engine()
        val a = e.remember("port is 5432", key = "Staging DB  Port").memory
        assertEquals("staging db port", a.key)
        val b = e.remember("port is 5433", key = "staging db port", expect = a.id)
        assertEquals(a.id, b.replaced)
        assertFailsWith<Conflict> { e.remember("port is 7000", key = "staging db port", expect = a.id) } // b holds it now
        assertEquals(1, e.size)
    }

    @Test
    fun `a related memory that disagrees is marked contested, or refused with strict`() {
        val texts = setOf("the db listens on port 5433", "the db listens on port 5432")
        val e = engine(near = texts)
        val old = e.remember("the db listens on port 5432").memory
        assertFailsWith<Conflict> { e.remember("the db listens on port 5433", strict = true) }
        val saved = e.remember("the db listens on port 5433")
        assertEquals("port: 5432 -> 5433", saved.related.single().conflict)
        assertEquals(saved.memory.id, e.get(old.id)!!.contestedBy)
        assertEquals(listOf(old.id), e.pending().map { it.id })
        assertFailsWith<Conflict> { e.confirm(old.id) }
        assertNull(e.confirm(old.id, expect = saved.memory.id).contestedBy)
        // forgetting the newer note takes its objection with it
        e.remember("the db listens on port 5433") // duplicate, no change
        e.forget(saved.memory.id)
        assertTrue(e.pending().isEmpty())
    }

    @Test
    fun `recall blends words and meaning and honours kind, agent and project`() {
        val e = engine(words = true)
        e.remember("I bought a Gundam model kit last weekend", agent = "chatgpt")
        e.remember("My sister's birthday is on 4 March", kind = Kind.LONG_TERM, agent = "gemini")
        e.remember("Prefers window seats on long flights", kind = Kind.LONG_TERM, agent = "you", project = "travel")
        assertEquals("I bought a Gundam model kit last weekend", e.recall("model kit", k = 1).single().memory.text)
        assertTrue(e.recall("birthday", kind = Kind.SEMANTIC).none { "birthday" in it.memory.text })
        assertEquals(listOf("gemini"), e.recall("sister birthday", agent = "gemini").map { it.memory.agent }.distinct())
        assertEquals(listOf("travel"), e.recall("seats", project = "travel").map { it.memory.project })
    }

    @Test
    fun `the journal brings everything back, and re-embeds what has no vector`() {
        val j = InMemoryJournal()
        val e = engine(journal = j)
        val a = e.remember("first note").memory
        e.remember("second note", replaces = a.id)
        j.vectors.clear() // as if the model changed
        val again = engine(journal = j)
        assertEquals(1, again.size)
        assertEquals(2, again.history(a.id).size)
        assertEquals("second note", again.recall("second note", k = 1).single().memory.text)
    }

    @Test
    fun `bulk import skips exact duplicates and keeps the given dates`() {
        val e = engine()
        val added = e.rememberMany(listOf(
            QenloMemory.Draft("note one", created = 42), QenloMemory.Draft("Note One"), QenloMemory.Draft("note two"),
        ))
        assertEquals(2, added)
        assertEquals(42, e.recent(5).last().created)
    }
}
