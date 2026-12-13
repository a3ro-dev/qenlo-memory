package dev.a3ro.qenlomemory.engine

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** The fixtures android/scripts/make_fixtures.py wrote from the desktop pieces (sqlite, tokenizers, store.py). */
object Fixtures {
    private val dir = File(System.getProperty("qenlo.fixtures") ?: "src/test/resources/fixtures")
    fun json(name: String) = JSONObject(File(dir, name).readText())

    /** the int8 model folder (model.onnx, vocab.txt), from -Dqenlo.model / QENLO_MODEL_DIR. null when not set. */
    val modelDir: File? = System.getProperty("qenlo.model")?.let(::File)?.takeIf { File(it, "model.onnx").exists() }

    val embedder: OnnxEmbedder? by lazy {
        modelDir?.let { OnnxEmbedder(File(it, "model.onnx").readBytes(), File(it, "vocab.txt").readLines()) }
    }
}

fun JSONArray.strings() = (0 until length()).map { getString(it) }
