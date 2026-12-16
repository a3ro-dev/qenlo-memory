package dev.a3ro.qenlomemory.engine

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

/** The Kotlin tokenizer against huggingface tokenizers (bge's tokenizer.json) on conversation text. */
class WordPieceParityTest {
    @Test
    fun `token ids match huggingface tokenizers`() {
        val vocab = File(System.getProperty("qenlo.fixtures"), "../vocab.txt").readLines()
        val wp = WordPiece(vocab)
        val fx = Fixtures.json("wordpiece.json")
        val texts = fx.getJSONArray("texts").strings()
        val ids = fx.getJSONArray("ids")
        for ((i, t) in texts.withIndex()) {
            val want = ids.getJSONArray(i).let { a -> (0 until a.length()).map { a.getInt(it) } }
            assertEquals(want, wp.encode(t).toList(), "text $i: ${t.take(60)}")
        }
    }
}
