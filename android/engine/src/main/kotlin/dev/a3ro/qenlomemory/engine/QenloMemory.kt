package dev.a3ro.qenlomemory.engine

import java.time.ZoneId

/**
 * The phone's memory engine: qenlo-memory's store.py remember and recall, ported to Kotlin so it runs on the
 * device with no server. Recall blends three signals, as on the desktop:
 *
 *  - meaning: cosine similarity to the query over the best 64 memories, scaled so the best is 1 and the worst 0
 *  - words:   BM25 over the same 64, scaled by the best score and trusted only once that score is real evidence
 *  - time:    if the query names a time ("last week", "in March"), meaning again, but only over memories saved then
 *
 * score = 0.5 × meaning + 0.5 × words + 0.4 × time. The weights and the pool of 64 are store.py's, chosen there
 * on LongMemEval-S (see research/src/rankers.py, recall_prod).
 *
 * What this engine is not: the qenlo Rust core. The phone search is exact and in plain Kotlin; with a few thousand
 * memories that is as accurate and still fast. Bringing the core over needs an Android NDK build, a later step.
 *
 * @param relatedAt cosine above which an existing memory is probably about the same thing as a new one. store.py
 *   uses 0.82 for its default model (snowflake arctic); bge-small spreads similarities differently, so the phone
 *   uses the value measured for it (see [BGE_RELATED]).
 */
class QenloMemory(
    private val embedder: Embedder,
    private val journal: Journal = InMemoryJournal(),
    private val clock: () -> Long = System::currentTimeMillis,
    private val zone: ZoneId = ZoneId.systemDefault(),
    private val relatedAt: Double = BGE_RELATED,
) {
    private val rows = LinkedHashMap<Long, Memory>()
    private val vectors = VectorIndex(embedder.dim)
    private val words = LexicalIndex()
    private val lock = Any()

    init {
        val missing = ArrayList<Memory>()
        for ((m, v) in journal.load()) {
            rows[m.id] = m
            if (!m.current) continue
            if (v != null && v.size == embedder.dim) index(m, v) else missing.add(m)
        }
        // vectors made by another model (or lost): the text is all we need to make them again
        if (missing.isNotEmpty()) {
            val fresh = embedder.embed(missing.map { it.text })
            write {
                missing.zip(fresh).forEach { (m, v) ->
                    journal.delete(m.id)
                    insert(m, v)
                }
            }
        }
    }

    private fun index(m: Memory, v: FloatArray) {
        vectors.put(m.id, m.kind, m.created, v)
        words.put(m.id, "${m.text} ${m.key ?: ""}") // the key is indexed with the text, as on the desktop
    }

    val size get() = synchronized(lock) { rows.values.count { it.current } }

    fun get(id: Long): Memory? = synchronized(lock) { rows[id] }

    // ---------------------------------------------------------------- remember

    /**
     * Save a memory. Mirrors store.remember:
     *  - secrets are redacted first; empty text is refused
     *  - only the exact same text, kind, project and key count as a duplicate. "port 3000" and "port 3001" embed almost the same,
     *    so a similarity cutoff would silently keep the stale one; close memories come back as [Saved.related]
     *  - [replaces] updates an existing memory: the old one leaves search but stays in [history]
     *  - [key] names what the fact is about; a new memory with the key of a current one replaces it
     *  - [expect] is compare-and-swap on the key: the id the writer last saw for it (0 = empty)
     *  - a related memory that seems to disagree is marked contested, unless [strict], which refuses the write
     */
    fun remember(
        text: String, kind: Kind = Kind.SEMANTIC, agent: String = "you", project: String = "",
        replaces: Long? = null, key: String = "", expect: Long? = null, tentative: Boolean = false, strict: Boolean = false,
    ): Saved {
        val clean = Checks.redact(text.trim())
        require(clean.isNotEmpty()) { "nothing to remember" }
        val requestedKey = normalizeKey(key)
        require(expect == null || (requestedKey != null && replaces == null && expect >= 0)) {
            "expect requires a key, a non-negative id and no replaces"
        }
        val vector = embedder.embed(listOf(clean))[0] // embedding is the slow part, so it happens outside the lock
        synchronized(lock) {
            val explicit = replaces?.let { rows[it] ?: throw NoSuchElementException("no current memory #$it to replace") }
            if (explicit?.supersededBy != null) {
                val by = rows[explicit.supersededBy]
                throw Conflict("#${explicit.id} was already replaced by #${explicit.supersededBy} (by ${by?.agent ?: "?"}: " +
                    "${by?.text?.take(120) ?: "?"}). nothing saved: read it and decide again")
            }
            if (explicit != null && project.isNotEmpty() && project != explicit.project) {
                throw Conflict("#$replaces belongs to another project. Check history before replacing it.")
            }
            val scope = explicit?.project ?: project
            val slotKey = requestedKey ?: explicit?.key
            val slot = slotKey?.let {
                rows.values.asSequence().filter { it.current && it.project == scope && it.key == slotKey }.maxByOrNull { it.id }
            }
            if (expect != null && (slot?.id ?: 0L) != expect) {
                throw Conflict("key $slotKey changed since you read it, it is now " +
                    (slot?.let { "#${it.id} by ${it.agent}: ${it.text.take(120)}" } ?: "empty") +
                    ". nothing saved: read it and decide again")
            }
            if (explicit != null && slot != null && explicit.id != slot.id) {
                throw Conflict("key $slotKey already belongs to #${slot.id}")
            }
            val folded = asciiLower(clean)
            val same = rows.values.firstOrNull {
                it.current && it.kind == kind && it.project == scope && it.key == slotKey && asciiLower(it.text) == folded
            }
            val old = (explicit ?: slot)?.takeUnless { it.id == same?.id }
            val now = clock()
            val nearby = if (replaces != null) emptyList() else related(vector, clean, scope, old?.id)
            val conflicts = nearby.filter { it.conflict.isNotEmpty() }
            if (strict && conflicts.isNotEmpty() && same == null) {
                throw Conflict("it seems to contradict " + conflicts.joinToString("; ") {
                    "#${it.memory.id} (${it.conflict}): ${it.memory.text.take(120)}"
                } + ". pass replaces=<id> if it updates one, or save without strict to keep both")
            }
            return write {
                if (same != null) { // saved already. with replaces, this links the two after the fact
                    if (old != null) retire(old.id, same.id, now)
                    Saved(same, duplicate = true, replaced = old?.id, related = emptyList())
                } else {
                    val m = Memory(journal.nextId(), kind, clean, agent.ifBlank { "unknown" }, scope, now,
                        slotKey, tentative = tentative)
                    insert(m, vector)
                    if (old != null) retire(old.id, m.id, now)
                    // both stay searchable; the older one is labelled until someone replaces or confirms it
                    for (r in conflicts) {
                        val cur = rows[r.memory.id] ?: continue
                        if (cur.current) put(cur.copy(contestedBy = m.id))
                    }
                    Saved(m, duplicate = false, replaced = old?.id, related = nearby)
                }
            }
        }
    }

    /** One item for [rememberMany]. created = 0 means now. */
    data class Draft(val text: String, val kind: Kind = Kind.SEMANTIC, val agent: String = "", val project: String = "",
                     val created: Long = 0, val key: String = "", val tentative: Boolean = false)

    private data class ImportIdentity(val kind: Kind, val text: String, val project: String, val key: String?)

    /**
     * Bulk import (store.remember_many). Exact duplicates in the same kind, project and key are skipped.
     * A different value for an occupied key rejects the batch. Returns how many were added.
     */
    fun rememberMany(items: List<Draft>, agent: String = "import"): Int {
        val drafts = LinkedHashMap<ImportIdentity, Draft>()
        for (item in items) {
            val text = Checks.redact(item.text.trim())
            require(text.isNotEmpty()) { "nothing to remember" }
            val id = ImportIdentity(item.kind, text.lowercase(), item.project, normalizeKey(item.key))
            if (id !in drafts) drafts[id] = item.copy(text = text)
        }
        val pending = synchronized(lock) { freshImports(drafts.keys) }
        if (pending.isEmpty()) return 0
        val vectors = pending.zip(embedder.embed(pending.map { drafts.getValue(it).text })).toMap()
        check(vectors.size == pending.size) { "missing import embeddings" }
        val now = clock()
        return synchronized(lock) {
            write {
                // The first check avoids embedding duplicates. Recheck after other writers had a chance to commit.
                val fresh = freshImports(pending)
                for (id in fresh) {
                    val draft = drafts.getValue(id)
                    val memory = Memory(journal.nextId(), draft.kind, draft.text, draft.agent.ifEmpty { agent },
                        draft.project, if (draft.created != 0L) draft.created else now, id.key, tentative = draft.tentative)
                    insert(memory, vectors.getValue(id))
                }
                fresh.size
            }
        }
    }

    private fun freshImports(candidates: Collection<ImportIdentity>): List<ImportIdentity> {
        val seen = HashSet<ImportIdentity>()
        val keys = HashSet<Pair<String, String>>()
        for (row in rows.values) {
            if (!row.current) continue
            seen.add(ImportIdentity(row.kind, row.text.lowercase(), row.project, row.key))
            if (row.key != null) keys.add(row.project to row.key)
        }
        return candidates.filter { id ->
            if (id in seen) return@filter false
            if (id.key != null && !keys.add(id.project to id.key)) {
                throw Conflict("key ${id.key} already has another value in project '${id.project}'. Review before importing.")
            }
            true
        }
    }

    private fun normalizeKey(key: String): String? =
        key.lowercase().split(KEY_WHITESPACE).filter { it.isNotEmpty() }.joinToString(" ").ifEmpty { null }

    /** current memories probably about the same thing as a new text, closest first, at most 3. */
    private fun related(vector: FloatArray, text: String, project: String, old: Long?): List<Related> =
        vectors.search(vector, 64).asSequence().filter { it.second >= relatedAt }.mapNotNull { (id, s) ->
            val m = rows[id] ?: return@mapNotNull null
            if (m.project != project || !m.current || id == old || m.text.lowercase() == text.lowercase()) null
            else Related(m, Math.round(s * 1000) / 1000.0, Checks.contradicts(text, m.text))
        }.take(3).toList()

    // Called under lock. Publish rows and both search indexes only after the journal commits.
    private fun <T> write(block: Changes.() -> T): T {
        val changes = Changes()
        val result = journal.transaction { changes.block() }
        changes.publish()
        return result
    }

    private inner class Changes {
        private val committed = ArrayList<() -> Unit>()

        fun publish() = committed.forEach { it() }

        fun insert(m: Memory, vector: FloatArray) {
            require(vector.size == embedder.dim)
            journal.insert(m, vector)
            committed.add { rows[m.id] = m; index(m, vector) }
        }

        fun put(m: Memory) {
            journal.update(m)
            committed.add { rows[m.id] = m }
        }

        fun retire(id: Long, by: Long?, now: Long) {
            val old = rows.getValue(id)
            if (by == null) {
                journal.delete(id)
                committed.add { rows.remove(id) }
            } else {
                put(old.copy(supersededBy = by, supersededAt = now))
            }
            committed.add { vectors.remove(id); words.remove(id) }
            rows.values.filter { it.id != id && it.contestedBy == id }.forEach { put(it.copy(contestedBy = null)) }
        }
    }

    // ---------------------------------------------------------------- recall

    /** the k memories that best answer a query (k is kept between 1 and 64), best first. */
    fun recall(query: String, kind: Kind? = null, agent: String = "", project: String = "", k: Int = 8, now: Long = 0): List<Hit> =
        rank(query, kind, now, agent, project).take(k.coerceIn(1, 64))

    /** every memory any channel found for the query, best first (recall before the cut to k). */
    fun rank(query: String, kind: Kind? = null, now: Long = 0, agent: String = "", project: String = ""): List<Hit> {
        val vector = embedder.embed(listOf(query), query = true)[0]
        val ranked = synchronized(lock) {
            fun eligible(id: Long): Boolean {
                val m = rows[id] ?: return false
                return m.current && (kind == null || m.kind == kind) && (agent.isEmpty() || m.agent == agent) &&
                    (project.isEmpty() || m.project == project)
            }
            val pool = 64
            val dense = norm(vectors.search(vector, pool, kind).filter { eligible(it.first) })
            val lexical = lexical(words.search(query, pool, ::eligible))
            val window = TimeWindow.of(query, if (now != 0L) now else clock(), zone)
            val timed = window?.let { (from, to) ->
                norm(vectors.search(vector, 20, kind, from, to).filter { eligible(it.first) })
            } ?: emptyMap()
            (dense.keys + lexical.keys + timed.keys).map { id ->
                Hit(rows.getValue(id), 0.5 * (dense[id] ?: 0.0) + 0.5 * (lexical[id] ?: 0.0) + 0.4 * (timed[id] ?: 0.0))
            }.sortedWith(compareByDescending<Hit> { it.score }.thenBy { it.memory.id })
        }
        return coverQuery(query, ranked)
    }

    // Same bounded bonus as store.rank. Keep the first hit and the original order on ties.
    internal fun coverQuery(query: String, ranked: List<Hit>): List<Hit> {
        if (ranked.size < 3) return ranked
        val terms = Fts.contentWords(query)
        if (terms.size < 2) return ranked
        val pool = ranked.take(32).toMutableList()
        val hits = pool.associate { (m, _) ->
            val text = m.key?.let { "$it ${m.text}" } ?: m.text
            m.id to Fts.contentWords(text.take(4096)).intersect(terms)
        }
        val first = pool.removeAt(0)
        val covered = hits.getValue(first.memory.id)
        val missing = hits.values.flatten().toMutableSet().apply { removeAll(covered) }
        if (covered.isEmpty() || missing.isEmpty()) return ranked
        val weight = 0.12 / missing.size
        val out = mutableListOf(first)
        while (missing.isNotEmpty() && pool.isNotEmpty()) {
            fun adjusted(hit: Hit) = hit.score * (1 + weight * hits.getValue(hit.memory.id).count { it in missing })
            val next = pool.removeAt(pool.indices.maxBy { adjusted(pool[it]) })
            out.add(next.copy(score = minOf(first.score, adjusted(next))))
            missing.removeAll(hits.getValue(next.memory.id))
        }
        return out + pool + ranked.drop(32)
    }

    // ---------------------------------------------------------------- reading and tidying

    /** current memories, newest first. */
    fun recent(n: Int = 20, kind: Kind? = null, agent: String = "", project: String = ""): List<Memory> = synchronized(lock) {
        rows.values.filter { it.current && (kind == null || it.kind == kind) && (agent.isEmpty() || it.agent == agent) &&
            (project.isEmpty() || it.project == project) }.sortedByDescending { it.id }.take(n.coerceIn(1, 500))
    }

    /** every version of a memory, oldest first: what it replaced, and what replaced it. */
    fun history(id: Long): List<Memory> = synchronized(lock) {
        if (id !in rows) throw NoSuchElementException("no memory #$id")
        val chain = ArrayDeque(listOf(id))
        while (true) chain.addFirst(rows.values.firstOrNull { it.supersededBy == chain.first() }?.id ?: break)
        while (true) {
            val next = rows[chain.last()]?.supersededBy ?: break
            if (next in chain) break
            chain.addLast(next)
        }
        chain.mapNotNull { rows[it] }
    }

    /** delete a memory for good (not history: gone). */
    fun forget(id: Long): Memory = synchronized(lock) {
        val m = rows[id] ?: throw NoSuchElementException("no memory #$id")
        write { retire(id, null, 0) }
        m
    }

    /** someone checked it and it holds: no longer tentative, no longer "possibly stale". */
    fun confirm(id: Long, expect: Long? = null): Memory = synchronized(lock) {
        val m = rows[id]?.takeIf { it.current } ?: throw NoSuchElementException("no current memory #$id")
        if (m.contestedBy != null && expect != m.contestedBy) {
            throw Conflict("#$id is contested by #${m.contestedBy}" + (expect?.let { ", not #$it" } ?: "") +
                ". read #${m.contestedBy}, then confirm with expect = ${m.contestedBy}")
        }
        write { m.copy(tentative = false, contestedBy = null).also { put(it) } }
    }

    /** current memories waiting on a decision: tentative ones, and ones a newer memory seems to contradict. */
    fun pending(project: String = "", n: Int = 50): List<Memory> = synchronized(lock) {
        rows.values.filter { it.current && (it.tentative || it.contestedBy != null) && (project.isEmpty() || it.project == project) }
            .sortedBy { it.id }.take(n.coerceIn(1, 500))
    }

    /** everything, replaced versions included, oldest first. */
    fun export(): List<Memory> = synchronized(lock) { rows.values.sortedBy { it.id } }

    companion object {
        /**
         * bge-small-en-v1.5 int8, measured on research/src/product.py's update test (20 facts that change, 200
         * distractors; UpdatesTest runs it): at 0.80 the old version shows up as related for 19 of 20 changed facts
         * and no distractor does; at 0.82, store.py's arctic value, only 16 of 20. Random pairs of LongMemEval user
         * turns pass 0.80 0.5% of the time, so a large store will sometimes list an unrelated note; it is only listed.
         */
        const val BGE_RELATED = 0.80

        /** best hit 1, worst 0, so cosine and bm25 can be added (store._norm). */
        fun norm(pairs: List<Pair<Long, Double>>): Map<Long, Double> {
            if (pairs.isEmpty()) return emptyMap()
            val hi = pairs.maxOf { it.second }; val lo = pairs.minOf { it.second }
            return pairs.associate { (i, s) -> i to if (hi > lo) (s - lo) / (hi - lo) else 1.0 }
        }

        /** bm25 over its best score, trusted only as far as that score is real evidence (store._lexical): fts5
         * floors the idf of words found in most rows at 1e-6, which is every word in a store of three memories. */
        fun lexical(pairs: List<Pair<Long, Double>>): Map<Long, Double> {
            val hi = pairs.maxOfOrNull { it.second } ?: 0.0
            return if (hi > 0) pairs.associate { (i, s) -> i to s / hi * minOf(1.0, hi) } else emptyMap()
        }

        // sqlite's lower() without ICU only folds A-Z, and store.py's duplicate check is a sqlite lower()
        private val KEY_WHITESPACE = Regex("""[\s\p{Z}\u0085\u001C-\u001F]+""")

        private fun asciiLower(s: String) = buildString(s.length) { s.forEach { append(if (it in 'A'..'Z') it + 32 else it) } }
    }
}
