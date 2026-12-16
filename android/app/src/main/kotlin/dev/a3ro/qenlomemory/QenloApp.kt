package dev.a3ro.qenlomemory

import android.app.Application
import android.content.Context
import dev.a3ro.qenlomemory.data.SqliteJournal
import dev.a3ro.qenlomemory.engine.OnnxEmbedder
import dev.a3ro.qenlomemory.engine.QenloMemory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import org.json.JSONObject

class QenloApp : Application() {
    val brain by lazy { Brain(this) }
}

val Context.brain: Brain get() = (applicationContext as QenloApp).brain

/**
 * The one memory engine for the whole app (screens, share sheet, text actions and the bubble all use it).
 * Loading the model takes about a second, so it starts in the background when the app starts; every call
 * waits for it and runs off the main thread.
 */
class Brain(private val context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val engine: Deferred<QenloMemory> = scope.async {
        val info = JSONObject(context.assets.open("model/model.json").bufferedReader().readText())
        val embedder = OnnxEmbedder(
            modelBytes = context.assets.open("model/model.onnx").use { it.readBytes() },
            vocabLines = context.assets.open("model/vocab.txt").bufferedReader().readLines(),
            name = info.getString("name"),
            dim = info.getInt("dim"),
            queryPrefix = info.getString("query_prefix"),
            maxTokens = info.getInt("max_tokens"),
        )
        QenloMemory(embedder, SqliteJournal(context, embedder.name))
    }

    private val _changes = MutableStateFlow(0)

    /** goes up after every write, so screens know to read again. */
    val changes: StateFlow<Int> = _changes

    suspend fun <T> read(block: (QenloMemory) -> T): T = withContext(Dispatchers.IO) { block(engine.await()) }

    suspend fun <T> write(block: (QenloMemory) -> T): T = read(block).also { _changes.value++ }
}
