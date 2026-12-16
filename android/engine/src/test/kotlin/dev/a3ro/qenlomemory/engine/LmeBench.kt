package dev.a3ro.qenlomemory.engine

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.log2

/**
 * LongMemEval-S session retrieval with the phone engine, the protocol of research/src/lme_retrieval.py:
 * non-abstention questions, every non-empty turn saved (redacted) with time = session date + i seconds, sessions
 * ranked by their best turn, R_any / R_all / NDCG at 3, 5, 10. Run: gradle :engine:bench -Pargs="LME.json MODEL_DIR N"
 */
fun main(args: Array<String>) {
    val lme = File(args[0]); val model = File(args[1]); val limit = args.getOrNull(2)?.toInt() ?: 0
    val onnx = File(model, args.getOrNull(3) ?: "model.onnx")
    val inner = OnnxEmbedder(onnx.readBytes(), File(model, "vocab.txt").readLines(),
        threads = Runtime.getRuntime().availableProcessors())
    val cache = HashMap<String, FloatArray>()
    val embedder = object : Embedder by inner {
        override fun embed(texts: List<String>, query: Boolean) =
            if (query) inner.embed(texts, true) else texts.map { t -> cache.getOrPut(t) { inner.embed(listOf(t))[0] } }
    }
    val fmt = DateTimeFormatter.ofPattern("yyyy/MM/dd (EEE) HH:mm", Locale.ENGLISH)
    fun ms(s: String) = LocalDateTime.parse(s, fmt).toInstant(ZoneOffset.UTC).toEpochMilli()

    val data = JSONArray(lme.readText())
    val questions = (0 until data.length()).map { data.getJSONObject(it) }.filterNot { it.getString("question_id").endsWith("_abs") }
    val picked = if (limit > 0) questions.take(limit) else questions
    val sums = LinkedHashMap<String, Double>()
    val started = System.nanoTime()
    for ((n, q) in picked.withIndex()) {
        val engine = QenloMemory(embedder, InMemoryJournal(), clock = { 0L }, zone = ZoneOffset.UTC)
        val session = HashMap<Long, String>()
        val drafts = ArrayList<QenloMemory.Draft>(); val owners = ArrayList<String>()
        val ids = q.getJSONArray("haystack_session_ids"); val dates = q.getJSONArray("haystack_dates")
        val sessions = q.getJSONArray("haystack_sessions")
        for (s in 0 until sessions.length()) {
            val turns = sessions.getJSONArray(s); val start = ms(dates.getString(s))
            for (i in 0 until turns.length()) {
                val text = turns.getJSONObject(i).optString("content").trim()
                if (text.isEmpty()) continue
                drafts.add(QenloMemory.Draft(text, created = start + i * 1000L)); owners.add(ids.getString(s))
            }
        }
        // rememberMany skips exact duplicate turns, as store.remember_many would; map ids back by text
        engine.rememberMany(drafts)
        val byText = HashMap<String, String>()
        drafts.zip(owners).forEach { (d, o) -> byText.putIfAbsent(Checks.redact(d.text).lowercase(), o) }
        engine.export().forEach { session[it.id] = byText.getValue(it.text.lowercase()) }
        val gold = q.getJSONArray("answer_session_ids").let { a -> (0 until a.length()).map { a.get(it).toString() }.toSet() }
        val ranked = engine.rank(q.getString("question"), now = ms(q.getString("question_date"))).map { session.getValue(it.memory.id) }.distinct()
        for (k in listOf(3, 5, 10)) {
            val top = ranked.take(k).toSet()
            sums.merge("R_any@$k", if (gold.any { it in top }) 1.0 else 0.0, Double::plus)
            sums.merge("R_all@$k", if (top.containsAll(gold)) 1.0 else 0.0, Double::plus)
            val dcg = ranked.take(k).withIndex().sumOf { (i, s) -> if (s in gold) 1 / log2(i + 2.0) else 0.0 }
            val ideal = (0 until minOf(gold.size, k)).sumOf { 1 / log2(it + 2.0) }
            sums.merge("NDCG@$k", if (ideal > 0) dcg / ideal else 0.0, Double::plus)
        }
        if ((n + 1) % 10 == 0) System.err.println("${n + 1}/${picked.size} questions, ${cache.size} turns embedded, " +
            "${(System.nanoTime() - started) / 1_000_000_000}s, R_all@5 so far ${"%.2f".format(100 * sums.getValue("R_all@5") / (n + 1))}")
    }
    val row = JSONObject().put("engine", "android-kotlin").put("model", onnx.name).put("n", picked.size)
    sums.forEach { (k, v) -> row.put(k, Math.round(10000 * v / picked.size) / 100.0) }
    println(row)
}
