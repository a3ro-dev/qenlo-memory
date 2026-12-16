package dev.a3ro.qenlomemory.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import dev.a3ro.qenlomemory.data.AiApp
import dev.a3ro.qenlomemory.data.Sources
import dev.a3ro.qenlomemory.engine.Kind
import dev.a3ro.qenlomemory.engine.Memory
import dev.a3ro.qenlomemory.engine.Saved

/*
 * Every screen here is stateless: it draws what it is given and reports taps. MainActivity feeds them from the
 * engine; the screenshot tests feed them sample data. Each screen answers one question, and its biggest block
 * answers it.
 */

enum class Tab(val title: String) { MEMORIES("Memories"), APPS("Apps"), PROFILE("Profile") }

/** Keep navigation reachable on narrow screens and at larger font sizes. */
@Composable
fun TopBar(tab: Tab, onTab: (Tab) -> Unit) {
    Column {
        Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(start = 20.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Mark()
            Spacer(Modifier.width(8.dp))
            Text("qenlo-memory", style = Type.strong, color = Q.c.ink)
        }
        Row(Modifier.fillMaxWidth()) {
            Tab.entries.forEach { t ->
                val on = t == tab
                Box(Modifier.weight(1f).heightIn(min = 48.dp).clickable { onTab(t) }, contentAlignment = Alignment.Center) {
                    Text(t.title, Modifier.padding(vertical = 8.dp), style = Type.small.copy(fontWeight = if (on) Type.strong.fontWeight else null),
                        color = if (on) Q.c.ink else Q.c.inkSoft)
                    if (on) Box(Modifier.matchParentSize(), contentAlignment = Alignment.BottomCenter) {
                        Box(Modifier.fillMaxWidth().height(2.dp).background(Q.c.accent))
                    }
                }
            }
        }
        Line()
    }
}

// ------------------------------------------------------------------ Memories: "what do I know about this?"

data class MemoriesUi(
    val ready: Boolean,
    val total: Int = 0,
    val sources: List<Pair<String, Int>> = emptyList(), // agent id -> how many memories came from it
    val rows: List<Pair<Memory, Double?>> = emptyList(), // with a score when they answer a search
)

@Composable
fun MemoriesScreen(ui: MemoriesUi, query: String, onQuery: (String) -> Unit, onOpen: (Memory) -> Unit, onNew: () -> Unit) {
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 20.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Memories", Modifier.weight(1f), style = Type.title, color = Q.c.ink)
                    PrimaryButton("New", onNew)
                }
                Spacer(Modifier.height(12.dp))
                // the element only this product has: where your memories came from, app by app
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text("${ui.total}", style = Type.big, color = Q.c.ink)
                    Label(if (ui.total == 1) "memory, on this phone" else "memories, on this phone")
                    ui.sources.forEach { (agent, n) ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(8.dp).clip(CircleShape).background(tintFor(agent)))
                            Spacer(Modifier.width(6.dp))
                            Text(Sources.label(agent), style = Type.small, color = Q.c.inkSoft)
                            Spacer(Modifier.width(4.dp))
                            Text("$n", style = Type.figure, color = Q.c.ink)
                        }
                    }
                }
                Spacer(Modifier.height(16.dp))
                Field(query, onQuery, "Search everything you've told your AI apps")
                Spacer(Modifier.height(8.dp))
            }
        }
        when {
            !ui.ready -> item { Empty("Loading the on-device model.") }
            ui.total == 0 -> item {
                Empty("Nothing saved yet. Share a reply from ChatGPT or Gemini to qenlo-memory, select text in any app and tap " +
                    "Remember, or write one with New.")
            }
            ui.rows.isEmpty() -> item { Empty("No memory matches \"$query\".") }
            else -> {
                item { Label(if (query.isBlank()) "Newest first" else "Best match first", Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) }
                items(ui.rows, key = { it.first.id }) { (m, s) -> Line(); MemoryRow(m, s) { onOpen(m) } }
                item { Line(); Spacer(Modifier.height(32.dp)) }
            }
        }
    }
}

@Composable
fun Empty(text: String) = Text(text, Modifier.padding(20.dp), style = Type.body, color = Q.c.inkSoft)

// ------------------------------------------------------------------ one memory: "is this still true?"

@Composable
fun MemoryScreen(m: Memory, history: List<Memory>, onBack: () -> Unit, onCopy: () -> Unit, onForget: () -> Unit,
                 onConfirm: (() -> Unit)?) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp)) {
        Text("Back", Modifier.clickable(onClick = onBack).padding(vertical = 8.dp), style = Type.strong, color = Q.c.ink)
        Spacer(Modifier.height(8.dp))
        Text("Memory", style = Type.title, color = Q.c.ink)
        Spacer(Modifier.height(16.dp))
        SelectionContainer { Text(m.text, style = Type.body, color = Q.c.ink) }
        Spacer(Modifier.height(20.dp))
        Facts(listOf("From" to Sources.label(m.agent), "Saved" to day(m.created), "Kind" to kindWord(m.kind)) +
            listOfNotNull(m.key?.let { "Key" to it }, m.project.takeIf { it.isNotEmpty() }?.let { "Project" to it }))
        if (m.contestedBy != null || m.tentative) {
            Spacer(Modifier.height(20.dp))
            Text(if (m.contestedBy != null) "A newer memory seems to disagree with this one. If this one still holds, say so."
                else "Saved but not confirmed yet.", style = Type.small, color = Q.c.inkSoft)
            onConfirm?.let { Spacer(Modifier.height(10.dp)); QuietButton("It still holds", it) }
        }
        if (history.size > 1) {
            Spacer(Modifier.height(24.dp))
            Label("Versions, oldest first")
            Spacer(Modifier.height(6.dp))
            history.forEach { v ->
                Line()
                Text(v.text, Modifier.padding(vertical = 10.dp), style = Type.small,
                    color = if (v.current) Q.c.ink else Q.c.inkFaint,
                    textDecoration = if (v.current) null else TextDecoration.LineThrough)
            }
            Line()
        }
        Spacer(Modifier.height(28.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            PrimaryButton("Copy", onCopy)
            QuietButton("Forget", onForget, color = Q.c.danger)
        }
    }
}

@Composable
fun Facts(rows: List<Pair<String, String>>) {
    rows.forEach { (k, v) ->
        Line()
        Row(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
            Label(k, Modifier.width(88.dp))
            Text(v, style = Type.small, color = Q.c.ink)
        }
    }
    Line()
}

// ------------------------------------------------------------------ writing one: "what should I keep?"

@Composable
fun Editor(text: String, onText: (String) -> Unit, kind: Kind, onKind: (Kind) -> Unit, source: String,
           saving: Boolean, onSave: () -> Unit, onCancel: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(20.dp)) {
        Text("New memory", style = Type.title, color = Q.c.ink)
        Spacer(Modifier.height(4.dp))
        Row { Label("From "); SourceTag(source) }
        Spacer(Modifier.height(16.dp))
        Field(text, onText, "Something worth remembering", lines = 5)
        Spacer(Modifier.height(16.dp))
        Label("Kind")
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(Kind.SEMANTIC, Kind.LONG_TERM, Kind.EPISODIC, Kind.PROCEDURAL).forEach { k ->
                val on = k == kind
                Box(Modifier.clip(CircleShape).background(if (on) Q.c.ink else Q.c.surface).clickable { onKind(k) }
                    .padding(horizontal = 12.dp, vertical = 8.dp)) {
                    Text(kindWord(k), style = Type.small, color = if (on) Q.c.surface else Q.c.ink)
                }
            }
        }
        Spacer(Modifier.height(24.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            PrimaryButton(if (saving) "Saving" else "Remember", onSave, enabled = text.isNotBlank() && !saving)
            QuietButton("Cancel", onCancel)
        }
    }
}

/** after a save: what was kept, and which existing memories look like the same thing. */
@Composable
fun SavedScreen(saved: Saved, onReplace: (Memory) -> Unit, onDone: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(20.dp)) {
        Text(if (saved.duplicate) "Already saved" else "Remembered", style = Type.title, color = Q.c.ink)
        Spacer(Modifier.height(12.dp))
        Text(saved.memory.text, style = Type.body, color = Q.c.ink, maxLines = 6)
        if (saved.related.isNotEmpty()) {
            Spacer(Modifier.height(20.dp))
            Label("Close to these. If it updates one, replace it so the old one stops coming back.")
            saved.related.forEach { r ->
                Spacer(Modifier.height(8.dp))
                Line()
                Column(Modifier.padding(vertical = 10.dp)) {
                    Text(r.memory.text, style = Type.small, color = Q.c.ink, maxLines = 3)
                    if (r.conflict.isNotEmpty()) Label("seems to disagree: ${r.conflict}", color = Q.c.danger)
                    Spacer(Modifier.height(8.dp))
                    QuietButton("Replace it", { onReplace(r.memory) })
                }
            }
            Line()
        }
        Spacer(Modifier.height(20.dp))
        PrimaryButton("Done", onDone)
    }
}

// ------------------------------------------------------------------ Apps: "which AI apps can use my memory?"

data class AppRow(val app: AiApp, val installed: String?)

@Composable
fun AppsScreen(rows: List<AppRow>, bubbleOn: Boolean, onBubble: () -> Unit, onOpen: (String) -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Text("Apps", Modifier.padding(start = 20.dp, top = 20.dp, end = 20.dp), style = Type.title, color = Q.c.ink)
        Spacer(Modifier.height(16.dp))
        Row(Modifier.padding(horizontal = 20.dp, vertical = 6.dp)) {
            Label("App", Modifier.weight(1f)); Label("On this phone")
        }
        rows.forEach { r ->
            Line()
            Row(Modifier.fillMaxWidth().clickable(enabled = r.installed != null) { onOpen(r.installed!!) }
                .padding(horizontal = 20.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(8.dp).clip(CircleShape).background(tintFor(r.app.id)))
                Spacer(Modifier.width(10.dp))
                Text(r.app.name, Modifier.weight(1f), style = Type.body, color = Q.c.ink)
                Text(if (r.installed != null) "Installed" else "Not installed", style = Type.small,
                    color = if (r.installed != null) Q.c.ink else Q.c.inkFaint)
            }
        }
        Line()
        Column(Modifier.padding(20.dp)) {
            Label("Ways in, for every app above")
            Spacer(Modifier.height(10.dp))
            Way("Share", "Share a reply or your own message to qenlo-memory from the app's share menu. It is saved with the app's name.")
            Way("Select text", "Select text, then Remember or Recall in the menu. Recall adds what you picked to the text " +
                "you're writing. Some apps don't show these menu items.")
            Way("Bubble", "A small bubble over the AI apps. Tap it while typing to add your related memories to the message.")
            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (bubbleOn) "The bubble is on." else "The bubble is off.", Modifier.weight(1f), style = Type.small, color = Q.c.ink)
                QuietButton(if (bubbleOn) "Settings" else "Turn on", onBubble)
            }
            Spacer(Modifier.height(24.dp))
            Label("Direct connection")
            Spacer(Modifier.height(8.dp))
            Text("An app can only read qenlo-memory by itself through a memory server it connects to (MCP). Claude's phone app can " +
                "use one you add on claude.ai. ChatGPT adds them on the web only, and Gemini only in the US. That server " +
                "isn't online yet, so for now the three ways above are how memories move.", style = Type.small, color = Q.c.inkSoft)
        }
    }
}

@Composable
private fun Way(name: String, text: String) {
    Row(Modifier.padding(bottom = 12.dp)) {
        Text(name, Modifier.width(96.dp), style = Type.small.copy(fontWeight = Type.strong.fontWeight), color = Q.c.ink)
        Text(text, style = Type.small, color = Q.c.inkSoft)
    }
}

/** shown before the system settings: Play's rule for accessibility services that aren't accessibility tools. */
@Composable
fun BubbleDisclosure(onAgree: () -> Unit, onCancel: () -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp)) {
        Text("The bubble", style = Type.title, color = Q.c.ink)
        Spacer(Modifier.height(16.dp))
        Text("The bubble uses Android's accessibility service to see which app is open and to read and fill in one text box. " +
            "Read what it does before you turn it on.", style = Type.body, color = Q.c.ink)
        Spacer(Modifier.height(20.dp))
        Facts(listOf(
            "Shows" to "A small bubble while ChatGPT, Gemini, Claude, Perplexity, Copilot, Meta AI, DeepSeek, Grok or Mistral is open.",
            "Reads" to "Only the message you are typing in that app, and only when you tap the bubble.",
            "Writes" to "The memories you tick, added to that message. You send it yourself.",
            "Never" to "Reads your chats or other apps, sends anything, or taps for you. Nothing leaves this phone.",
        ))
        Spacer(Modifier.height(20.dp))
        Text("Next, Android's Accessibility settings open. Find qenlo-memory bubble there and turn it on. You can turn it off there at any time.",
            style = Type.small, color = Q.c.inkSoft)
        Spacer(Modifier.height(24.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            PrimaryButton("Open Accessibility settings", onAgree)
            QuietButton("Not now", onCancel)
        }
    }
}

// ------------------------------------------------------------------ Profile: "what do my AI apps know about me?"

@Composable
fun ProfileScreen(about: List<Memory>, apps: List<AppRow>, onCopy: (AppRow) -> Unit, onOpen: (Memory) -> Unit,
                  onUpdates: () -> Unit, onSubscribe: () -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Text("Profile", Modifier.padding(start = 20.dp, top = 20.dp, end = 20.dp), style = Type.title, color = Q.c.ink)
        Spacer(Modifier.height(6.dp))
        Text("Your About me memories. Copy them into an app's own personal settings, so it knows them in every chat.",
            Modifier.padding(horizontal = 20.dp), style = Type.small, color = Q.c.inkSoft)
        Spacer(Modifier.height(16.dp))
        if (about.isEmpty()) Empty("No About me memories yet. Save one with the kind About me.")
        about.forEach { m -> Line(); MemoryRow(m, null) { onOpen(m) } }
        if (about.isNotEmpty()) Line()
        Spacer(Modifier.height(24.dp))
        Label("Copy to", Modifier.padding(horizontal = 20.dp))
        Spacer(Modifier.height(6.dp))
        apps.filter { it.installed != null && it.app.personalization.isNotEmpty() }.ifEmpty { null }?.forEach { r ->
            Line()
            Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(r.app.name, style = Type.body, color = Q.c.ink)
                    Label("Paste in ${r.app.personalization}")
                }
                QuietButton("Copy and open", { onCopy(r) })
            }
        } ?: Empty("No supported AI apps found on this phone.")
        Spacer(Modifier.height(24.dp))
        Column(Modifier.padding(horizontal = 20.dp)) {
            Label("Updates · qenlo-memory " + dev.a3ro.qenlomemory.BuildConfig.VERSION_NAME)
            Spacer(Modifier.height(6.dp))
            Text("Download the APK from GitHub or use Obtainium for update alerts. Your memories stay on this phone.",
                style = Type.small, color = Q.c.inkSoft)
            Spacer(Modifier.height(12.dp))
            QuietButton("View releases", onUpdates)
            Spacer(Modifier.height(8.dp))
            QuietButton("Add to Obtainium", onSubscribe)
        }
        Spacer(Modifier.height(32.dp))
    }
}

/** the text pasted into an app's personal settings. ChatGPT's custom instructions hold 1,500 characters. */
fun profileText(about: List<Memory>, limit: Int = 1500): String {
    val lines = about.map { "- " + it.text.replace('\n', ' ') }
    val out = StringBuilder("About me:\n")
    for (l in lines) { if (out.length + l.length + 1 > limit) break; out.append(l).append('\n') }
    return out.toString().trimEnd()
}
