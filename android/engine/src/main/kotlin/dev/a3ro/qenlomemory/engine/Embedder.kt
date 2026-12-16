package dev.a3ro.qenlomemory.engine

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.nio.LongBuffer
import kotlin.math.sqrt

/** Turns text into unit-length vectors. query = true for search text, which some models prefix. */
interface Embedder {
    val name: String
    val dim: Int
    fun embed(texts: List<String>, query: Boolean = false): List<FloatArray>
}

/**
 * bge-small-en-v1.5 (int8) through onnxruntime, entirely on the device: the [CLS] vector of the last layer,
 * L2-normalised, with bge's search prefix in front of queries. android/scripts/prepare_model.py makes the model.
 *
 * The engine module only compiles against onnxruntime. The app ships onnxruntime-android; the tests use the
 * desktop onnxruntime jar. Both have this same ai.onnxruntime API.
 */
class OnnxEmbedder(
    modelBytes: ByteArray,
    vocabLines: List<String>,
    override val name: String = "bge-small-en-v1.5-int8",
    override val dim: Int = 384,
    private val queryPrefix: String = "Represent this sentence for searching relevant passages: ",
    maxTokens: Int = 512,
    threads: Int = 2,
) : Embedder, AutoCloseable {
    private val env = OrtEnvironment.getEnvironment()
    private val session: OrtSession = env.createSession(modelBytes, OrtSession.SessionOptions().apply {
        setIntraOpNumThreads(threads)
    })
    private val tokenizer = WordPiece(vocabLines, maxTokens)

    override fun embed(texts: List<String>, query: Boolean): List<FloatArray> =
        // one text per run: no padding to the longest text in a batch, and phones embed one note at a time anyway
        texts.map { embedOne(if (query) queryPrefix + it else it) }

    @Synchronized
    private fun embedOne(text: String): FloatArray {
        val ids = tokenizer.encode(text)
        val shape = longArrayOf(1, ids.size.toLong())
        val inputIds = LongBuffer.wrap(LongArray(ids.size) { ids[it].toLong() })
        val mask = LongBuffer.wrap(LongArray(ids.size) { 1L })
        val types = LongBuffer.wrap(LongArray(ids.size))
        OnnxTensor.createTensor(env, inputIds, shape).use { a ->
            OnnxTensor.createTensor(env, mask, shape).use { b ->
                OnnxTensor.createTensor(env, types, shape).use { c ->
                    session.run(mapOf("input_ids" to a, "attention_mask" to b, "token_type_ids" to c)).use { out ->
                        @Suppress("UNCHECKED_CAST")
                        val hidden = (out[0].value as Array<Array<FloatArray>>)[0]
                        return unit(hidden[0].copyOf()) // [CLS] is position 0
                    }
                }
            }
        }
    }

    override fun close() = session.close()

    companion object {
        fun unit(v: FloatArray): FloatArray {
            var s = 0.0
            for (x in v) s += x * x
            val n = sqrt(s).toFloat()
            if (n > 0f) for (i in v.indices) v[i] /= n
            return v
        }
    }
}
