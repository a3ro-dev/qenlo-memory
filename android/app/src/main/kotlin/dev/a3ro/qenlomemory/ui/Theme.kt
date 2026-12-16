@file:OptIn(ExperimentalTextApi::class)

package dev.a3ro.qenlomemory.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import dev.a3ro.qenlomemory.R
import dev.a3ro.qenlomemory.data.Sources

/*
 * The look, following the taste skill's app-screen rules: flat surfaces split by 1px lines, colour only on data
 * (scores, a source's tint) and on the one primary button, near-black primary, one typeface (Public Sans, bundled,
 * so it really loads) with tabular figures for numbers, 24sp noun titles, 12sp sentence-case grey labels.
 */

@Immutable
data class Palette(
    val canvas: Color, val surface: Color, val line: Color,
    val ink: Color, val inkSoft: Color, val inkFaint: Color,
    val accent: Color,             // the one accent: scores and the active tab, nothing else
    val primary: Color, val onPrimary: Color,
    val danger: Color,
    val tints: List<Color>,        // pale identity tints for sources; a source keeps its tint everywhere
)

private val Light = Palette(
    canvas = Color(0xFFF6F7F8), surface = Color(0xFFFFFFFF), line = Color(0xFFE3E5E8),
    ink = Color(0xFF111214), inkSoft = Color(0xFF5D6168), inkFaint = Color(0xFF8A8F96),
    accent = Color(0xFF0E7C66), primary = Color(0xFF111214), onPrimary = Color(0xFFFFFFFF), danger = Color(0xFFB42318),
    tints = listOf(0xFFCFEBDD, 0xFFD3E4F6, 0xFFF3DEC9, 0xFFF4D7DD, 0xFFDDE8CF, 0xFFCDEDEE, 0xFFF1EBC4, 0xFFDDE2E8, 0xFFE9DDD3)
        .map { Color(it) },
)

private val Dark = Palette(
    canvas = Color(0xFF0F1012), surface = Color(0xFF17181B), line = Color(0xFF2A2C30),
    ink = Color(0xFFF2F3F4), inkSoft = Color(0xFFA3A7AD), inkFaint = Color(0xFF767A80),
    accent = Color(0xFF3DDC97), primary = Color(0xFFF2F3F4), onPrimary = Color(0xFF111214), danger = Color(0xFFFF8A80),
    tints = listOf(0xFF2E5A47, 0xFF2D4A68, 0xFF684A30, 0xFF66384A, 0xFF46582F, 0xFF285B5E, 0xFF5E5626, 0xFF3D4550, 0xFF5A4A3D)
        .map { Color(it) },
)

val PublicSans = FontFamily(
    Font(R.font.public_sans, FontWeight.Normal, variationSettings = FontVariation.Settings(FontVariation.weight(400))),
    Font(R.font.public_sans, FontWeight.Medium, variationSettings = FontVariation.Settings(FontVariation.weight(500))),
    Font(R.font.public_sans, FontWeight.SemiBold, variationSettings = FontVariation.Settings(FontVariation.weight(600))),
)

object Type {
    val title = TextStyle(fontFamily = PublicSans, fontWeight = FontWeight.SemiBold, fontSize = 24.sp, lineHeight = 30.sp)
    val body = TextStyle(fontFamily = PublicSans, fontWeight = FontWeight.Normal, fontSize = 16.sp, lineHeight = 23.sp)
    val strong = body.copy(fontWeight = FontWeight.Medium)
    val small = TextStyle(fontFamily = PublicSans, fontWeight = FontWeight.Normal, fontSize = 14.sp, lineHeight = 20.sp)
    val label = TextStyle(fontFamily = PublicSans, fontWeight = FontWeight.Medium, fontSize = 12.sp, lineHeight = 16.sp)
    val figure = TextStyle(fontFamily = PublicSans, fontWeight = FontWeight.Medium, fontSize = 14.sp, fontFeatureSettings = "tnum")
    val big = TextStyle(fontFamily = PublicSans, fontWeight = FontWeight.SemiBold, fontSize = 24.sp, fontFeatureSettings = "tnum")
}

val LocalPalette = staticCompositionLocalOf { Light }

object Q {
    val c: Palette @Composable get() = LocalPalette.current
}

/** the tint a source always gets: the known apps by their place in the list, anything else by its name. */
@Composable
fun tintFor(agent: String): Color {
    val tints = Q.c.tints
    val i = Sources.apps.indexOfFirst { it.id == agent }
    return when {
        i >= 0 -> tints[i % tints.size]
        agent == "you" -> tints[7]
        else -> tints[Math.floorMod(agent.hashCode(), tints.size)]
    }
}

@Composable
fun QenloTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalPalette provides if (dark) Dark else Light, content = content)
}
