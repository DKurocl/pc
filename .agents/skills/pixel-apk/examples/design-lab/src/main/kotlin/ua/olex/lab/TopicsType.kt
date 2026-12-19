@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package ua.olex.lab

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import ua.olex.family.FamilyTheme
import ua.olex.family.Surfaces

private val scale: List<Pair<String, @Composable () -> TextStyle>> = listOf(
    "displaySmall" to { MaterialTheme.typography.displaySmall }, "headlineMedium" to { MaterialTheme.typography.headlineMedium },
    "headlineSmall" to { MaterialTheme.typography.headlineSmall }, "titleLarge" to { MaterialTheme.typography.titleLarge },
    "titleMedium" to { MaterialTheme.typography.titleMedium }, "titleSmall" to { MaterialTheme.typography.titleSmall },
    "bodyLarge" to { MaterialTheme.typography.bodyLarge }, "bodyMedium" to { MaterialTheme.typography.bodyMedium },
    "bodySmall" to { MaterialTheme.typography.bodySmall }, "labelLarge" to { MaterialTheme.typography.labelLarge },
)

@Composable
fun TypeSpecimen() {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        scale.forEach { (name, style) -> Text("$name  Midnight Transit 0123456789", style = style(), maxLines = 1) }
    }
}

private val roles: List<Pair<String, @Composable () -> Pair<Color, Color>>> = listOf(
    "primary" to { MaterialTheme.colorScheme.primary to MaterialTheme.colorScheme.onPrimary },
    "primaryContainer" to { MaterialTheme.colorScheme.primaryContainer to MaterialTheme.colorScheme.onPrimaryContainer },
    "secondaryContainer" to { MaterialTheme.colorScheme.secondaryContainer to MaterialTheme.colorScheme.onSecondaryContainer },
    "tertiaryContainer" to { MaterialTheme.colorScheme.tertiaryContainer to MaterialTheme.colorScheme.onTertiaryContainer },
    "errorContainer" to { MaterialTheme.colorScheme.errorContainer to MaterialTheme.colorScheme.onErrorContainer },
    "surfaceContainerHighest" to { MaterialTheme.colorScheme.surfaceContainerHighest to MaterialTheme.colorScheme.onSurface },
    "surfaceContainerHigh" to { MaterialTheme.colorScheme.surfaceContainerHigh to MaterialTheme.colorScheme.onSurface },
    "surfaceContainer" to { MaterialTheme.colorScheme.surfaceContainer to MaterialTheme.colorScheme.onSurface },
    "surfaceBright" to { MaterialTheme.colorScheme.surfaceBright to MaterialTheme.colorScheme.onSurface },
    "surface" to { MaterialTheme.colorScheme.surface to MaterialTheme.colorScheme.onSurface },
)

@Composable
fun ColourRoles() {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        roles.forEach { (name, c) -> val (bg, fg) = c(); Box(Modifier.fillMaxWidth().height(40.dp).background(bg), contentAlignment = Alignment.CenterStart) { Text(name, Modifier.padding(horizontal = 12.dp), color = fg, style = MaterialTheme.typography.labelLarge) } }
    }
}

fun typeTopics(): List<Topic> = listOf(
    Topic("type.cut", "Type and colour", "The letters of the app", listOf(
        Variant("Google Sans Flex, standard cut (family)") { _ -> FamilyTheme(round = 0f) { SampleBlock() } },
        Variant("Google Sans Flex, rounded cut") { _ -> FamilyTheme(round = 100f) { SampleBlock() } },
        Variant("System sans (Roboto Flex)") { _ -> MaterialTheme(typography = androidx.compose.material3.Typography()) { SampleBlock() } },
    )),
    Topic("type.title", "Type and colour", "Page titles", listOf(
        Variant("Regular 28 sp, one weight") { _ -> Text("Settings", style = MaterialTheme.typography.headlineSmall.copy(fontSize = androidx.compose.ui.unit.TextUnit(28f, androidx.compose.ui.unit.TextUnitType.Sp))) },
        Variant("Emphasized 32 sp") { _ -> Text("Settings", style = MaterialTheme.typography.headlineMediumEmphasized) },
        Variant("Large collapsing title (shown big)") { _ -> Text("Settings", style = MaterialTheme.typography.displaySmall) },
        Variant("Weight", listOf(Tune("Weight", 300f, 800f, 400f, ""))) { v -> Text("Settings", style = MaterialTheme.typography.headlineSmall.copy(fontSize = androidx.compose.ui.unit.TextUnit(28f, androidx.compose.ui.unit.TextUnitType.Sp), fontWeight = FontWeight(v["Weight"].toInt()))) },
    )),
    Topic("body.size", "Type and colour", "Body text size", listOf(
        Variant("Material: 16 / 14 / 12") { _ -> Column { Text("Body large 16", style = MaterialTheme.typography.bodyLarge); Text("Body medium 14", style = MaterialTheme.typography.bodyMedium); Text("Body small 12", style = MaterialTheme.typography.bodySmall) } },
        Variant("Larger: 17 / 15 / 13") { _ -> Column { Text("Body large 17", fontSize = androidx.compose.ui.unit.TextUnit(17f, androidx.compose.ui.unit.TextUnitType.Sp)); Text("Body medium 15", fontSize = androidx.compose.ui.unit.TextUnit(15f, androidx.compose.ui.unit.TextUnitType.Sp)); Text("Body small 13", fontSize = androidx.compose.ui.unit.TextUnit(13f, androidx.compose.ui.unit.TextUnitType.Sp)) } },
    )),
    Topic("colour.accent", "Type and colour", "Where does colour come from?", listOf(
        Variant("Wallpaper (Material You)") { _ -> ColourRoles() },
        Variant("Fixed Pixel blue brand") { _ -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { listOf(0xFF1A73E8, 0xFFD2E3FC, 0xFF174EA6).forEach { Box(Modifier.size(56.dp).background(Color(it), RoundedCornerShape(16.dp))) } } },
    )),
    Topic("elevation", "Type and colour", "Separation between layers", listOf(
        Variant("Tone only (no shadows)") { _ -> Surface(shape = RoundedCornerShape(24.dp), color = Surfaces.card, modifier = Modifier.fillMaxWidth().height(72.dp)) {} },
        Variant("Soft shadow") { _ -> Surface(shape = RoundedCornerShape(24.dp), color = Surfaces.card, shadowElevation = 6.dp, modifier = Modifier.fillMaxWidth().height(72.dp)) {} },
        Variant("Hairline outline") { _ -> Surface(shape = RoundedCornerShape(24.dp), color = Surfaces.page, border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant), modifier = Modifier.fillMaxWidth().height(72.dp)) {} },
    )),
)

@Composable
private fun SampleBlock() {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Midnight Transit", style = MaterialTheme.typography.headlineSmall); Text("Still Lines  -  FLAC 24/96  -  3:46", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text("The quick brown fox 0123456789", style = MaterialTheme.typography.bodyLarge)
    }
}
