package dev.a3ro.qenlomemory.engine

import org.junit.jupiter.api.Assumptions.assumeTrue
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * The Kotlin embedder (WordPiece + onnxruntime + CLS pooling) against python onnxruntime on the same model.
 * Python's vectors come from scripts/reference_vectors.py run on this machine (-Dqenlo.reference, set from
 * QENLO_REFERENCE_VECTORS), because the 8-bit model's output shifts a little between CPUs. Without it, the vectors
 * saved in fixtures/embeddings.json (made on the machine that made the fixtures) are used.
 */
class EmbeddingParityTest {
    @Test
    fun `vectors match python onnxruntime`() {
        assumeTrue(Fixtures.embedder != null, "set QENLO_MODEL_DIR to the int8 model folder to run this")
        val fx = System.getProperty("qenlo.reference")?.let { org.json.JSONObject(java.io.File(it).readText()) }
            ?: Fixtures.json("embeddings.json")
        val texts = fx.getJSONArray("texts").strings()
        val got = Fixtures.embedder!!.embed(texts)
        for (i in texts.indices) {
            val want = fx.getJSONArray("vectors").getJSONArray(i)
            val cos = (0 until want.length()).sumOf { want.getDouble(it) * got[i][it] }
            assertTrue(cos > 0.99999, "text $i: cosine $cos with python's vector")
        }
    }
}
