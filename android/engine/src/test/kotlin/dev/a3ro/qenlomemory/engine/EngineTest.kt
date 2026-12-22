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

    private class FailingJournal(val store: InMemoryJournal = InMemoryJournal()) : Journal by store {
        var failAt = ""

        override fun update(memory: Memory) {
            store.update(memory)
            check(failAt != "update")
        }

        override fun <T> transaction(block: () -> T): T =
            store.transaction { block().also { check(failAt != "commit") } }
    }

    @Test
    fun `a missing term can break a near tie but cannot replace the strongest hit`() {
        val e = engine()
        fun note(id: Long, text: String, score: Double) =
            Hit(Memory(id, Kind.SEMANTIC, text, "writer", created = id), score)
        val hits = listOf(note(1, "deploy", 0.5), note(2, "deploy info", 0.47), note(3, "rollback", 0.44))
        val ranked = e.coverQuery("deploy and rollback", hits)
        assertEquals(listOf(1L, 3L, 2L), ranked.map { it.memory.id })
        assertEquals(0.4928, ranked[1].score, 1e-8)
        assertEquals(hits, e.coverQuery("deploy", hits))
    }

    @Test
    fun `journal failures leave reads search and retry consistent`() {
        for (failure in listOf("update", "commit")) {
            val journal = FailingJournal()
            val facts = setOf("server port 5432", "server port 5433", "server port 5434")
            val e = engine(near = facts, journal = journal)
            val old = e.remember("server port 5432", tentative = true).memory

            fun verifyRollback(write: () -> Unit) {
                val rows = e.export()
                val pending = e.pending()
                val hits = e.rank(old.text)
                journal.failAt = failure
                assertFailsWith<IllegalStateException> { write() }
                journal.failAt = ""
                assertEquals(rows, e.export())
                assertEquals(rows, engine(journal = journal).export())
                assertEquals(pending, e.pending())
                assertEquals(hits, e.rank(old.text))
            }

            verifyRollback { e.remember("server port 5433") }
            val challenger = e.remember("server port 5433").memory
            assertEquals(challenger.id, e.get(old.id)?.contestedBy)
            verifyRollback { e.forget(challenger.id) }
            assertEquals(challenger, e.forget(challenger.id))
            assertNull(e.get(old.id)?.contestedBy)
            val retried = e.remember(challenger.text).memory
            verifyRollback { e.confirm(old.id, expect = retried.id) }
            assertFalse(e.confirm(old.id, expect = retried.id).tentative)
            verifyRollback { e.remember("server port 5434", replaces = old.id) }
            val replacement = e.remember("server port 5434", replaces = old.id).memory
            assertEquals(listOf(old.id, replacement.id), e.history(replacement.id).map { it.id })

        }
    }

    @Test
    fun `bulk import can retry after failed commit`() {
        val journal = FailingJournal()
        val e = engine(journal = journal)
        val drafts = listOf(QenloMemory.Draft("first"), QenloMemory.Draft("second"))
        journal.failAt = "commit"
        assertFailsWith<IllegalStateException> { e.rememberMany(drafts) }
        assertTrue(e.export().isEmpty())
        assertTrue(e.rank("first").isEmpty())
        journal.failAt = ""
        assertEquals(2, e.rememberMany(drafts))
        assertEquals(e.export(), engine(journal = journal).export())
    }

    @Test
    fun `single writes deduplicate within project and key`() {
        val e = engine()
        val global = e.remember("Keep receipts").memory
        val scoped = e.remember(global.text, project = "travel").memory
        val keyed = e.remember(global.text, project = "travel", key = "receipts", expect = 0).memory
        val other = e.remember(global.text, project = "travel", key = "expenses").memory
        assertEquals(4, e.size)
        assertEquals(scoped.id, e.remember("keep receipts", project = "travel").memory.id)
        val repeat = e.remember("keep receipts", project = "travel", key = " RECEIPTS ", expect = keyed.id)
        assertTrue(repeat.duplicate)
        assertEquals(keyed.id, repeat.memory.id)
        assertNull(repeat.replaced)
        assertFailsWith<Conflict> {
            e.remember(global.text, project = "travel", key = "receipts", expect = other.id)
        }
        assertFailsWith<IllegalArgumentException> { e.remember(global.text, expect = 0) }
    }

    @Test
    fun `explicit replacement inherits scope and cannot take another key`() {
        val e = engine()
        val old = e.remember("Keep receipts", project = "travel", key = "receipts").memory
        val other = e.remember("Keep invoices", project = "travel", key = "invoices").memory
        assertFailsWith<Conflict> { e.remember("Changed", project = "home", replaces = old.id) }
        assertFailsWith<Conflict> { e.remember(other.text, key = "invoices", replaces = old.id) }
        assertEquals(old, e.get(old.id))
        assertEquals(other, e.get(other.id))
        val same = e.remember(old.text, replaces = old.id)
        assertTrue(same.duplicate)
        assertNull(same.replaced)
        val update = e.remember("Scan receipts", replaces = old.id)
        assertEquals(old.id, update.replaced)
        assertEquals(old.project, update.memory.project)
        assertEquals(old.key, update.memory.key)
    }

    @Test
    fun `related conflicts stay within the project`() {
        val e = engine(near = setOf("server port 5432", "server port 5433"))
        val old = e.remember("server port 5432", project = "staging").memory
        val other = e.remember("server port 5433", project = "production", strict = true)
        assertTrue(other.related.isEmpty())
        assertNull(e.get(old.id)?.contestedBy)
        assertFailsWith<Conflict> { e.remember("server port 5433", project = "staging", strict = true) }
    }

    @Test
    fun `bulk import scopes duplicates and rejects conflicting key ownership`() {
        val e = engine()
        val original = QenloMemory.Draft("Keep receipts", project = "travel", key = "Saved Receipts", tentative = true)
        val drafts = listOf(original, original.copy(text = "keep receipts", key = " saved receipts "),
            original.copy(project = "home"), original.copy(key = ""))
        assertEquals(3, e.rememberMany(drafts))
        assertEquals(0, e.rememberMany(drafts))
        assertTrue(e.export().all { it.tentative })
        val baseline = e.export()
        val other = original.copy(text = "Scan receipts")
        val unoccupied = original.copy(project = "work")
        assertFailsWith<Conflict> { e.rememberMany(listOf(unoccupied, other)) }
        assertFailsWith<Conflict> { e.rememberMany(listOf(unoccupied, other.copy(project = "work"))) }
        assertEquals(baseline, e.export())
    }

    @Test
    fun `bulk import rechecks duplicates and occupied keys after embedding`() {
        val draft = QenloMemory.Draft("Keep receipts", project = "travel", key = "receipts")
        for (concurrentText in listOf(draft.text, "Scan receipts")) {
            val delegate = FakeEmbedder()
            var duringEmbedding: (() -> Unit)? = null
            val embedder = object : Embedder by delegate {
                override fun embed(texts: List<String>, query: Boolean): List<FloatArray> {
                    val action = duringEmbedding
                    duringEmbedding = null
                    action?.invoke()
                    return delegate.embed(texts, query)
                }
            }
            val journal = InMemoryJournal()
            val e = QenloMemory(embedder, journal)
            // Interleave a write between the import's initial validation and its journal transaction.
            duringEmbedding = { e.remember(concurrentText, project = draft.project, key = draft.key) }
            if (concurrentText == draft.text) {
                assertEquals(0, e.rememberMany(listOf(draft)))
            } else {
                assertFailsWith<Conflict> { e.rememberMany(listOf(QenloMemory.Draft("Unrelated"), draft)) }
            }
            assertEquals(concurrentText, e.export().single().text)
            assertEquals(e.export(), engine(journal = journal).export())
        }
    }

    @Test
    fun `Unicode words digits and spaces survive Android compatible patterns`() {
        assertEquals(listOf(listOf("東京", "１２")), Fts.queryPhrases("東京/１２"))
        assertEquals("温度: １２ -> １５", Checks.contradicts("温度 １５", "温度 １２"))
        assertEquals("password = [redacted] 次", Checks.redact("password = 秘密秘密秘密 次"))
        assertEquals("", Checks.contradicts("énot", "é"))
    }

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
