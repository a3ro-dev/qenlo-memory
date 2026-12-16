package dev.a3ro.qenlomemory

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.captureRoboImage
import dev.a3ro.qenlomemory.capture.Sheet
import dev.a3ro.qenlomemory.data.Sources
import dev.a3ro.qenlomemory.engine.Kind
import dev.a3ro.qenlomemory.engine.Memory
import dev.a3ro.qenlomemory.engine.Related
import dev.a3ro.qenlomemory.engine.Saved
import dev.a3ro.qenlomemory.ui.AppRow
import dev.a3ro.qenlomemory.ui.AppsScreen
import dev.a3ro.qenlomemory.ui.BubbleDisclosure
import dev.a3ro.qenlomemory.ui.MemoriesScreen
import dev.a3ro.qenlomemory.ui.MemoriesUi
import dev.a3ro.qenlomemory.ui.MemoryScreen
import dev.a3ro.qenlomemory.ui.NewMemoryHost
import dev.a3ro.qenlomemory.ui.ProfileScreen
import dev.a3ro.qenlomemory.ui.Q
import dev.a3ro.qenlomemory.ui.QenloTheme
import dev.a3ro.qenlomemory.ui.SavedScreen
import dev.a3ro.qenlomemory.ui.Tab
import dev.a3ro.qenlomemory.ui.TopBar
import dev.a3ro.qenlomemory.ui.profileText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Pictures of every screen with sample data, written to app/build/outputs/roborazzi/ (CI uploads them). They are
 * for looking at, not for comparing: run `gradle :app:recordRoborazziDebug` and open the PNGs.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w393dp-h852dp-xxhdpi")
class ScreensTest {
    @get:Rule val compose = createComposeRule()

    private val day = 86_400_000L
    private val now = System.currentTimeMillis()
    private fun m(id: Long, text: String, agent: String, ago: Int, kind: Kind = Kind.SEMANTIC, contested: Long? = null) =
        Memory(id, kind, text, agent, created = now - ago * day, contestedBy = contested)

    private val sample = listOf(
        m(9, "Switched the home server's backups from nightly to every 6 hours", "chatgpt", 0),
        m(8, "Prefers answers short, with the command first", "you", 1, Kind.LONG_TERM),
        m(7, "Gundam RG Nu kit: bought on 2 Dec, half built, missing the fin funnels decal sheet", "gemini", 3, Kind.EPISODIC),
        m(6, "Flat in Pune: rent is due on the 5th, landlord prefers UPI", "claude", 9, contested = 10),
        m(5, "To reset the router: hold the back button 10 s, then wait for the blue light", "perplexity", 30, Kind.PROCEDURAL),
    )

    private fun shot(name: String, dark: Boolean = false, content: @Composable () -> Unit) {
        compose.setContent {
            QenloTheme(dark = dark) { Box(Modifier.fillMaxSize().background(Q.c.canvas)) { content() } }
        }
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/$name.png")
    }

    private val ui = MemoriesUi(ready = true, total = 83,
        sources = listOf("chatgpt" to 41, "you" to 19, "gemini" to 12, "claude" to 8, "perplexity" to 3),
        rows = sample.map { it to null })

    @Test fun profileOffersBothUpdatePaths() {
        var action = ""
        compose.setContent {
            QenloTheme(dark = false) {
                ProfileScreen(emptyList(), emptyList(), {}, {}, { action = "apk" }, { action = "subscribe" })
            }
        }
        compose.onNodeWithText("View releases").performScrollTo().performClick()
        compose.runOnIdle { assertEquals("apk", action) }
        compose.onNodeWithText("Add to Obtainium").performScrollTo().performClick()
        compose.runOnIdle { assertEquals("subscribe", action) }
    }

    @Test fun memories() = shot("1-memories") {
        Column { TopBar(Tab.MEMORIES) {}; MemoriesScreen(ui, "", {}, {}, {}) }
    }

    @Test fun memoriesSearch() = shot("2-memories-search") {
        Column { TopBar(Tab.MEMORIES) {}; MemoriesScreen(ui.copy(rows = sample.take(3).zip(listOf(0.91, 0.64, 0.38))), "backups", {}, {}, {}) }
    }

    @Test fun memoriesDark() = shot("3-memories-dark", dark = true) {
        Column { TopBar(Tab.MEMORIES) {}; MemoriesScreen(ui, "", {}, {}, {}) }
    }

    @Test fun empty() = shot("4-memories-empty") {
        Column { TopBar(Tab.MEMORIES) {}; MemoriesScreen(MemoriesUi(ready = true), "", {}, {}, {}) }
    }

    @Test fun memory() = shot("5-memory") {
        val old = m(4, "Flat in Pune: rent is due on the 1st", "claude", 60).copy(supersededBy = 6)
        MemoryScreen(sample[3], listOf(old, sample[3]), {}, {}, {}, {})
    }

    @Test fun saved() = shot("6-share-saved") {
        Sheet({}) {
            SavedScreen(Saved(m(11, "The staging database listens on port 6543", "chatgpt", 0), false, null,
                listOf(Related(m(3, "The staging database listens on port 5432", "you", 20), 0.87, "port: 5432 -> 6543"))), {}, {})
        }
    }

    @Test fun apps() = shot("7-apps") {
        Column {
            TopBar(Tab.APPS) {}
            AppsScreen(Sources.apps.mapIndexed { i, a -> AppRow(a, if (i < 3) a.packages[0] else null) }, false, {}, {})
        }
    }

    @Test fun disclosure() = shot("8-bubble-disclosure") { BubbleDisclosure({}, {}) }

    @Test fun profile() = shot("9-profile") {
        Column {
            TopBar(Tab.PROFILE) {}
            ProfileScreen(listOf(sample[1], m(2, "Lives in Pune; works in IST, mornings are for deep work", "chatgpt", 40, Kind.LONG_TERM)),
                Sources.apps.take(3).map { AppRow(it, it.packages[0]) }, {}, {}, {}, {})
        }
    }

    @Test fun allTabsStayVisibleAndClickable() {
        var selected by mutableStateOf(Tab.MEMORIES)
        compose.setContent { QenloTheme(dark = false) { TopBar(selected) { selected = it } } }
        compose.onNodeWithText("qenlo-memory").assertIsDisplayed()

        for (tab in Tab.entries) {
            compose.onNodeWithText(tab.title).assertIsDisplayed().performClick()
            compose.runOnIdle { assertEquals(tab, selected) }
        }
        compose.onNodeWithText(Tab.MEMORIES.title).assertIsDisplayed()
    }

    @Test fun inAppEditorScrollsToActionsInShortViewport() {
        var canceled = false
        compose.setContent {
            QenloTheme(dark = false) {
                Box(Modifier.height(180.dp)) {
                    NewMemoryHost(source = "you", scrollInApp = true) { canceled = true }
                }
            }
        }

        compose.onNode(hasSetTextAction()).performTextInput((1..12).joinToString("\n") { "Line $it" })
        compose.onNodeWithText("Remember").performScrollTo().assertIsDisplayed().assertIsEnabled()
        compose.onNodeWithText("Cancel").assertIsDisplayed().performClick()
        compose.runOnIdle { assertTrue(canceled) }
    }

    @Test fun profileTextFitsChatGpt() {
        val many = (1..200).map { m(it.toLong(), "fact number $it about me, with some words", "you", 1, Kind.LONG_TERM) }
        assertTrue(profileText(many).length <= 1500)
    }
}
