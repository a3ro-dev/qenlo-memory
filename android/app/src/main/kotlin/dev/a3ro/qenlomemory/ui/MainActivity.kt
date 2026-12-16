package dev.a3ro.qenlomemory.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ActivityNotFoundException
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.runtime.DisposableEffect
import dev.a3ro.qenlomemory.brain
import dev.a3ro.qenlomemory.bubble.BubbleService
import dev.a3ro.qenlomemory.data.Sources
import dev.a3ro.qenlomemory.engine.Kind
import dev.a3ro.qenlomemory.engine.Memory
import dev.a3ro.qenlomemory.engine.Saved
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { QenloTheme { App() } }
    }
}

@Composable
private fun App() {
    var tab by rememberSaveable { mutableStateOf(Tab.MEMORIES) }
    var open by rememberSaveable { mutableStateOf<Long?>(null) }
    var writing by rememberSaveable { mutableStateOf(false) }
    var disclosure by rememberSaveable { mutableStateOf(false) }
    BackHandler(open != null || writing || disclosure) { open = null; writing = false; disclosure = false }
    val ctx = LocalContext.current

    Box(Modifier.fillMaxSize().background(Q.c.canvas).safeDrawingPadding().imePadding()) {
        when {
            open != null -> MemoryHost(open!!) { open = null }
            writing -> NewMemoryHost(source = "you", scrollInApp = true) { writing = false }
            disclosure -> BubbleDisclosure(onAgree = {
                disclosure = false
                ctx.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }, onCancel = { disclosure = false })
            else -> Column {
                TopBar(tab) { tab = it }
                when (tab) {
                    Tab.MEMORIES -> MemoriesHost(onOpen = { open = it.id }, onNew = { writing = true })
                    Tab.APPS -> AppsHost(onBubble = { on ->
                        // already on: straight to settings. off: read what it does first, then settings
                        if (on) ctx.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) else disclosure = true
                    })
                    Tab.PROFILE -> ProfileHost(onOpen = { open = it.id })
                }
            }
        }
    }
}

@Composable
private fun MemoriesHost(onOpen: (Memory) -> Unit, onNew: () -> Unit) {
    val ctx = LocalContext.current
    val changes by ctx.brain.changes.collectAsState()
    var query by rememberSaveable { mutableStateOf("") }
    val ui by produceState(MemoriesUi(ready = false), query, changes) {
        if (query.isNotBlank()) delay(250) // search once typing pauses; a new letter cancels this one
        value = ctx.brain.read { e ->
            val current = e.export().filter { it.current }
            val sources = current.groupingBy { it.agent }.eachCount().toList().sortedByDescending { it.second }
            val rows = if (query.isBlank()) current.sortedByDescending { it.id }.take(200).map { it to null }
            else e.recall(query, k = 20).map { it.memory to it.score }
            MemoriesUi(ready = true, total = current.size, sources = sources, rows = rows)
        }
    }
    MemoriesScreen(ui, query, { query = it }, onOpen, onNew)
}

@Composable
private fun MemoryHost(id: Long, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val changes by ctx.brain.changes.collectAsState()
    val data by produceState<Pair<Memory, List<Memory>>?>(null, id, changes) {
        value = ctx.brain.read { e -> e.get(id)?.let { it to e.history(id) } }
    }
    var asking by remember { mutableStateOf(false) }
    val (m, history) = data ?: return
    fun update(block: suspend () -> Unit) {
        scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Toast.makeText(ctx, e.message ?: "Couldn’t update memory. Try again.", Toast.LENGTH_LONG).show()
            }
        }
    }
    MemoryScreen(m, history, onBack,
        onCopy = { copy(ctx, m.text); Toast.makeText(ctx, "Copied", Toast.LENGTH_SHORT).show() },
        onForget = { asking = true },
        onConfirm = if (m.current && (m.tentative || m.contestedBy != null)) {
            { update { ctx.brain.write { it.confirm(m.id, expect = m.contestedBy) } } }
        } else null)
    if (asking) AlertDialog(
        onDismissRequest = { asking = false },
        title = { Text("Forget this memory?", style = Type.strong) },
        text = { Text("It is deleted from this phone, with no copy kept.", style = Type.small) },
        confirmButton = { TextButton({ asking = false; update { ctx.brain.write { it.forget(m.id) }; onBack() } }) {
            Text("Forget", color = Q.c.danger) } },
        dismissButton = { TextButton({ asking = false }) { Text("Keep", color = Q.c.ink) } },
    )
}

/** write a memory, then show what it's close to. Also used by the share sheet and the Remember text action. */
@Composable
fun NewMemoryHost(source: String, initial: String = "", scrollInApp: Boolean = false, onDone: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var text by rememberSaveable { mutableStateOf(initial) }
    var kind by rememberSaveable { mutableStateOf(Kind.SEMANTIC) }
    var saving by remember { mutableStateOf(false) }
    var saved by remember { mutableStateOf<Saved?>(null) }
    val s = saved
    key(s != null) {
        val modifier = if (scrollInApp) Modifier.fillMaxSize().verticalScroll(rememberScrollState()) else Modifier
        Box(modifier) {
            if (s == null) {
                Editor(text, { text = it }, kind, { kind = it }, source, saving, onSave = {
                    saving = true
                    scope.launch {
                        saved = runCatching { ctx.brain.write { it.remember(text, kind, agent = source) } }
                            .onFailure { Toast.makeText(ctx, it.message ?: "Couldn't save it", Toast.LENGTH_LONG).show() }.getOrNull()
                        saving = false
                    }
                }, onCancel = onDone)
            } else {
                SavedScreen(s, onReplace = { old ->
                    scope.launch {
                        // the same text again with replaces: links the two, and the old one leaves search (store.remember)
                        runCatching { ctx.brain.write { it.remember(s.memory.text, s.memory.kind, agent = source, replaces = old.id) } }
                            .onSuccess { Toast.makeText(ctx, "Replaced", Toast.LENGTH_SHORT).show(); onDone() }
                            .onFailure { Toast.makeText(ctx, it.message ?: "Couldn't replace it", Toast.LENGTH_LONG).show() }
                    }
                }, onDone = onDone)
            }
        }
    }
}

@Composable
private fun AppsHost(onBubble: (Boolean) -> Unit) {
    val ctx = LocalContext.current
    var bubbleOn by remember { mutableStateOf(bubbleEnabled(ctx)) }
    // read again when coming back from Accessibility settings
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) bubbleOn = bubbleEnabled(ctx) }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
    val rows = remember { Sources.apps.map { AppRow(it, Sources.installed(ctx, it)) } }
    AppsScreen(rows, bubbleOn, { onBubble(bubbleOn) }) { pkg -> Sources.launch(ctx, pkg) }
}

@Composable
private fun ProfileHost(onOpen: (Memory) -> Unit) {
    val ctx = LocalContext.current
    val changes by ctx.brain.changes.collectAsState()
    val about by produceState(emptyList<Memory>(), changes) {
        value = ctx.brain.read { it.recent(100, kind = Kind.LONG_TERM).filter { m -> !m.tentative } }
    }
    val rows = remember { Sources.apps.map { AppRow(it, Sources.installed(ctx, it)) } }
    ProfileScreen(about, rows, onCopy = { r ->
        copy(ctx, profileText(about))
        Toast.makeText(ctx, "Copied. Paste it in ${r.app.personalization}.", Toast.LENGTH_LONG).show()
        r.installed?.let { Sources.launch(ctx, it) }
    }, onOpen = onOpen, onUpdates = { openUpdatePage(ctx, false) }, onSubscribe = { openUpdatePage(ctx, true) })
}

private const val REPO = "https://github.com/a3ro-dev/qenlo-memory"

private fun openUpdatePage(ctx: Context, subscribe: Boolean) {
    val url = if (subscribe) "obtainium://add/${Uri.encode(REPO)}" else "$REPO/releases"
    val targets = if (subscribe) listOf("dev.imranr.obtainium", "dev.imranr.obtainium.fdroid") else listOf(null)
    for (target in targets) {
        try {
            ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).setPackage(target))
            return
        } catch (_: ActivityNotFoundException) {
            // Try the F-Droid edition if the standard Obtainium package is absent.
        }
    }
    val message = if (subscribe) "Install Obtainium first or use View releases." else "No browser found."
    Toast.makeText(ctx, message, Toast.LENGTH_LONG).show()
}

fun copy(ctx: Context, text: String) {
    val cm = ctx.getSystemService(ClipboardManager::class.java)
    cm.setPrimaryClip(ClipData.newPlainText("qenlo-memory", text))
}

fun bubbleEnabled(ctx: Context): Boolean {
    val me = ComponentName(ctx, BubbleService::class.java).flattenToString()
    val on = Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
    return on.split(':').any { it.equals(me, ignoreCase = true) }
}
