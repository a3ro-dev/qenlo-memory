package dev.a3ro.qenlomemory

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import dev.a3ro.qenlomemory.ui.MainActivity
import java.util.UUID
import org.junit.Rule
import org.junit.Test

class SaveRecallTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun savesAndRecallsThroughTheApp() {
        val query = "Cedar greenhouse " + UUID.randomUUID()
        val note = "$query opens at seven in the morning."

        compose.onNodeWithText("New").performClick()
        compose.onNode(hasSetTextAction()).performTextInput(note)
        compose.onNodeWithText("Remember").performScrollTo().performClick()
        waitForText("Remembered")
        compose.onNodeWithText("Done").performScrollTo().performClick()

        compose.onNode(hasSetTextAction()).performTextInput(query)
        waitForText("Best match first")
        waitForText(note)
        compose.onNodeWithText(note).assertIsDisplayed().performClick()

        waitForText("Memory")
        compose.onNodeWithText(note).assertIsDisplayed()
    }

    private fun waitForText(text: String) {
        compose.waitUntil(timeoutMillis = 30_000) {
            compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        }
    }
}
