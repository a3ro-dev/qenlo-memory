package dev.a3ro.qenlomemory.data

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager

/**
 * The AI apps qenlo-memory knows by name. A memory's "agent" is the id here ("chatgpt"), the same field qenlo-memory on
 * the desktop fills with "claude-code" or "codex", so the two stores read the same way.
 * Package names were checked against each app's Play Store listing on 13 Dec 2026.
 */
data class AiApp(val id: String, val name: String, val packages: List<String>, val personalization: String)

object Sources {
    val apps = listOf(
        AiApp("chatgpt", "ChatGPT", listOf("com.openai.chatgpt"), "Settings, Personalization, Custom instructions"),
        AiApp("gemini", "Gemini", listOf("com.google.android.apps.bard", "com.google.android.googlequicksearchbox"),
            "Settings, Saved info"),
        AiApp("claude", "Claude", listOf("com.anthropic.claude"), "Settings, Profile, personal preferences"),
        AiApp("perplexity", "Perplexity", listOf("ai.perplexity.app.android"), "Settings, Personalize"),
        AiApp("copilot", "Copilot", listOf("com.microsoft.copilot", "com.microsoft.office.officehubrow"), "Settings, Personalization"),
        AiApp("meta-ai", "Meta AI", listOf("com.facebook.stella"), "Settings, memory"),
        AiApp("deepseek", "DeepSeek", listOf("com.deepseek.chat"), ""),
        AiApp("grok", "Grok", listOf("ai.x.grok"), "Settings, Customize"),
        AiApp("mistral", "Mistral", listOf("ai.mistral.chat"), "Settings, Instructions"),
    )

    /** every package the bubble may appear over. Gemini's Google app package counts only for the bubble's
     * reading rule, never for anything else the Google app does. */
    val packages: Set<String> = apps.flatMap { it.packages }.toSet()

    fun byPackage(pkg: String?): AiApp? = apps.firstOrNull { pkg != null && pkg in it.packages }

    /** a readable name for a memory's agent: "chatgpt" -> "ChatGPT", "you" -> "You", other ids as they are. */
    fun label(agent: String): String = when (agent) {
        "you" -> "You"
        "import" -> "Imported"
        else -> apps.firstOrNull { it.id == agent }?.name ?: agent
    }

    /** the installed package for an app, or null. */
    fun installed(context: Context, app: AiApp): String? = app.packages.firstOrNull { pkg ->
        try { context.packageManager.getPackageInfo(pkg, 0); true } catch (_: PackageManager.NameNotFoundException) { false }
    }

    fun launch(context: Context, pkg: String): Boolean {
        val intent = context.packageManager.getLaunchIntentForPackage(pkg) ?: return false
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        return true
    }
}
