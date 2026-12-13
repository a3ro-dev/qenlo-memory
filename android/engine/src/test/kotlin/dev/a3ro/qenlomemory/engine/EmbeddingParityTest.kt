package dev.a3ro.qenlomemory.engine

import org.junit.jupiter.api.Assumptions.assumeTrue
import kotlin.test.Test
import kotlin.test.assertTrue

/** The Kotlin embedder (WordPiece + onnxruntime + CLS pooling) against python onnxruntime on the same model. */
class EmbeddingParityTest {
    @Test
    fun `vectors match python onnxruntime`() {
        assumeTrue(Fixtures.embedder != null, "set QENLO_MODEL_DIR to the int8 model folder to run this")
        val fx = Fixtures.json("embeddings.json")
        val texts = fx.getJSONArray("texts").strings()
        val got = Fixtures.embedder!!.embed(texts)
        for (i in texts.indices) {
            val want = fx.getJSONArray("vectors").getJSONArray(i)
            val cos = (0 until want.length()).sumOf { want.getDouble(it) * got[i][it] }
            assertTrue(cos > 0.99999, "text $i: cosine $cos with python's vector")
        }
    }
}
