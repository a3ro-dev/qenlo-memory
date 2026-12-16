package dev.a3ro.qenlomemory.capture

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.a3ro.qenlomemory.brain
import dev.a3ro.qenlomemory.data.Sources
import dev.a3ro.qenlomemory.engine.Hit
import dev.a3ro.qenlomemory.ui.Empty
import dev.a3ro.qenlomemory.ui.Label
import dev.a3ro.qenlomemory.ui.Line
import dev.a3ro.qenlomemory.ui.MemoryRow
import dev.a3ro.qenlomemory.ui.NewMemoryHost
import dev.a3ro.qenlomemory.ui.PrimaryButton
import dev.a3ro.qenlomemory.ui.Q
import dev.a3ro.qenlomemory.ui.QenloTheme
import dev.a3ro.qenlomemory.ui.QuietButton
import dev.a3ro.qenlomemory.ui.Type
import dev.a3ro.qenlomemory.ui.contextBlock
import dev.a3ro.qenlomemory.ui.copy

/*
 * The ways in from other apps. Each opens as a sheet over the app you came from and closes when done.
 * Which app it came from is read from Android (the calling package, or the referrer for a share), never guessed
 * from the text.
 */

/** the AI app that opened us, as a memory's agent id; "you" when it's not one qenlo-memory knows. */
fun Activity.sourceApp(): String {
    val pkg = callingPackage ?: referrer?.takeIf { it.scheme == "android-app" }?.host
    return Sources.byPackage(pkg)?.id ?: "you"
}

/** a bottom sheet over the calling app; tapping above it closes it. */
@Composable
fun Sheet(onDismiss: () -> Unit, content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize().clickable(remember { MutableInteractionSource() }, null, onClick = onDismiss).imePadding(),
        contentAlignment = Alignment.BottomCenter) {
        Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp)).background(Q.c.canvas)
            .clickable(remember { MutableInteractionSource() }, null) {} // taps inside stay inside
            .navigationBarsPadding().heightIn(max = 640.dp).verticalScroll(rememberScrollState())) { content() }
    }
}

/** Share to qenlo-memory: shared text becomes a memory, after you've seen and maybe edited it. */
class ShareActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val text = listOfNotNull(intent.getStringExtra(Intent.EXTRA_SUBJECT), intent.getStringExtra(Intent.EXTRA_TEXT))
            .distinct().joinToString("\n").trim()
        val source = sourceApp()
        setContent { QenloTheme { Sheet(::finish) { NewMemoryHost(source, text, onDone = ::finish) } } }
    }
}

/** "Remember" in the text selection menu. Leaves the selected text as it is. */
class RememberTextActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val text = intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString().orEmpty().trim()
        val source = sourceApp()
        setResult(RESULT_CANCELED)
        setContent { QenloTheme { Sheet(::finish) { NewMemoryHost(source, text, onDone = ::finish) } } }
    }
}

/**
 * "Recall" in the text selection menu: the selected text is the question. You tick the memories to use, and they
 * are added under your text (where the app allows changing it) or copied.
 */
class RecallTextActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val query = intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString().orEmpty()
        val readOnly = intent.getBooleanExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, false)
        setResult(RESULT_CANCELED)
        setContent {
            QenloTheme {
                Sheet(::finish) {
                    RecallSheet(query, readOnly, onUse = { block ->
                        if (readOnly) {
                            copy(this, block)
                        } else {
                            setResult(RESULT_OK, Intent().putExtra(Intent.EXTRA_PROCESS_TEXT, query.trimEnd() + "\n\n" + block))
                        }
                        finish()
                    }, onCancel = ::finish)
                }
            }
        }
    }
}

@Composable
fun RecallSheet(query: String, readOnly: Boolean, onUse: (String) -> Unit, onCancel: () -> Unit) {
    val ctx = LocalContext.current
    val hits by produceState<List<Hit>?>(null, query) { value = ctx.brain.read { it.recall(query, k = 5) } }
    val picked = remember { mutableStateListOf<Long>() }
    Column(Modifier.padding(vertical = 20.dp)) {
        Text("Recall", Modifier.padding(horizontal = 20.dp), style = Type.title, color = Q.c.ink)
        Label("For \"${query.take(80)}\"", Modifier.padding(horizontal = 20.dp))
        Spacer(Modifier.height(12.dp))
        val list = hits
        when {
            list == null -> Empty("Searching.")
            list.isEmpty() -> Empty("Nothing saved yet.")
            else -> list.forEach { h ->
                Line()
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Tick(h.memory.id in picked, Modifier.padding(start = 20.dp))
                    MemoryRow(h.memory, h.score) {
                        if (h.memory.id in picked) picked.remove(h.memory.id) else picked.add(h.memory.id)
                    }
                }
            }
        }
        if (!list.isNullOrEmpty()) Line()
        Spacer(Modifier.height(16.dp))
        Row(Modifier.padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            val chosen = list.orEmpty().filter { it.memory.id in picked }.map { it.memory }
            PrimaryButton(if (readOnly) "Copy ${chosen.size}" else "Add ${chosen.size} to my text",
                { onUse(contextBlock(chosen)) }, enabled = chosen.isNotEmpty())
            QuietButton("Cancel", onCancel)
        }
    }
}

@Composable
fun Tick(on: Boolean, modifier: Modifier = Modifier) {
    Box(modifier.size(20.dp).clip(RoundedCornerShape(5.dp)).background(if (on) Q.c.ink else Q.c.surface)
        .border(1.dp, if (on) Q.c.ink else Q.c.line, RoundedCornerShape(5.dp)), contentAlignment = Alignment.Center) {
        if (on) Box(Modifier.size(8.dp).clip(RoundedCornerShape(2.dp)).background(Q.c.surface))
    }
}

