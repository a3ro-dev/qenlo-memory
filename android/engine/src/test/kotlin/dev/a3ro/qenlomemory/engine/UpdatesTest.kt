package dev.a3ro.qenlomemory.engine

import org.junit.jupiter.api.Assumptions.assumeTrue
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * research/src/product.py's update test on the phone engine and the real model: 20 facts get an old value,
 * 200 distractors, then a new value. Append-only memory shows the stale value; with replaces or a key it must not.
 */
class UpdatesTest {
    private val slots = listOf( // (question, statement, old value, new value), copied from product.py
        listOf("which port does the staging database listen on", "the staging database listens on port {}", "5432", "6543"),
        listOf("what node version does the web app need", "the web app needs node {}", "18", "22"),
        listOf("which branch do we release from", "releases are cut from the {} branch", "main", "release"),
        listOf("what is the api rate limit", "the public api rate limit is {} requests per minute", "60", "120"),
        listOf("who reviews database migrations", "database migrations are reviewed by {}", "priya", "marco"),
        listOf("which embedding model is the default", "the default embedding model is {}", "all-minilm", "snowflake-arctic-embed:22m"),
        listOf("where are the nightly backups stored", "nightly backups are stored in {}", "s3://old-backups", "r2://backups-eu"),
        listOf("what python version does the sdk support", "the sdk supports python {} and newer", "3.9", "3.10"),
        listOf("which test runner does the repo use", "the repo's tests run with {}", "nose", "pytest"),
        listOf("how often does the cron job run", "the cleanup cron job runs every {}", "hour", "15 minutes"),
        listOf("what is the user's preferred editor", "the user's preferred editor is {}", "vim", "zed"),
        listOf("which cloud region hosts production", "production runs in {}", "us-east-1", "ap-south-1"),
        listOf("what package manager does the frontend use", "the frontend uses {} for packages", "npm", "pnpm"),
        listOf("what is the max upload size", "the max upload size is {}", "10 MB", "50 MB"),
        listOf("which font does the brand use", "the brand typeface is {}", "Inter", "IBM Plex Sans"),
        listOf("what is the support email", "support requests go to {}", "help@old.dev", "support@qenlo.dev"),
        listOf("how long do sessions stay logged in", "login sessions expire after {}", "1 day", "7 days"),
        listOf("which ci provider runs the builds", "builds run on {}", "travis", "github actions"),
        listOf("what is the default branch protection", "the default branch requires {} approvals", "1", "2"),
        listOf("what timezone are standups in", "standups are scheduled in {}", "UTC", "IST"),
    )
    private val distract = listOf("refactored the parser", "the logo is red", "lunch at noon", "docs moved to the wiki",
        "the laptop has 16GB", "ci takes 6 minutes", "the pet sleeps at night", "rust toolchain is pinned", "qenlo uses avx2")
        .let { words -> val r = Random(7); (0 until 200).map { "unrelated note $it: ${words[r.nextInt(words.size)]}" } }

    private fun fill(t: String, v: String) = t.replace("{}", v)

    private fun run(mode: String): Triple<Int, Int, Int> {
        val e = QenloMemory(Fixtures.embedder!!)
        val key = { i: Int -> if (mode == "key") "slot.$i" else "" }
        val old = slots.mapIndexed { i, s -> e.remember(fill(s[1], s[2]), agent = "codex", key = key(i)).memory.id }
        e.rememberMany(distract.map { QenloMemory.Draft(it) })
        var caught = 0
        slots.forEachIndexed { i, s ->
            val r = e.remember(fill(s[1], s[3]), agent = "claude-code", key = key(i))
            if (old[i] in r.related.map { it.memory.id } || r.replaced == old[i]) caught++
            assertTrue(r.related.none { it.memory.text.startsWith("unrelated note") }, "a distractor listed as related to ${s[1]}")
            if (mode == "supersede") e.remember(fill(s[1], s[3]), agent = "claude-code", replaces = old[i])
        }
        val top = slots.map { e.recall(it[0], k = 1).single().memory.text }
        val fresh = slots.indices.count { top[it] == fill(slots[it][1], slots[it][3]) }
        val stale = slots.indices.count { top[it] == fill(slots[it][1], slots[it][2]) }
        println("$mode: fresh@1 $fresh/20, stale@1 $stale/20, old shown as related $caught/20")
        return Triple(fresh, stale, caught)
    }

    @Test
    fun `replacing or keying a fact keeps the stale value off the top`() {
        assumeTrue(Fixtures.embedder != null, "set QENLO_MODEL_DIR to the int8 model folder to run this")
        run("append-only") // printed for comparison, not asserted: append-only is expected to go stale
        val (fresh, stale, caught) = run("supersede")
        assertEquals(20, fresh); assertEquals(0, stale)
        assertTrue(caught >= 19, "old version listed as related for only $caught of 20")
        val keyed = run("key")
        assertEquals(20, keyed.first); assertEquals(20, keyed.third)
    }
}
