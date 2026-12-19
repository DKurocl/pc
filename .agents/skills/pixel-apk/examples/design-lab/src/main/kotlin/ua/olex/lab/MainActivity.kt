@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)

package ua.olex.lab

import android.content.Context
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import ua.olex.family.FamilyChip
import ua.olex.family.FamilyNavBar
import ua.olex.family.FamilyTheme
import ua.olex.family.Glyph
import ua.olex.family.HeaderAction
import ua.olex.family.LocalPowerSave
import ua.olex.family.MotionGlyph
import ua.olex.family.NavItem
import ua.olex.family.PageScaffold
import ua.olex.family.RevealState
import ua.olex.family.SplashHandoff
import ua.olex.family.splashReveal

/** What the lab itself is set to, so every part can be judged in light, dark, large type, the other cut of the font and Battery Saver. */
class LabSettings(context: Context) {
    private val prefs = context.getSharedPreferences("lab", Context.MODE_PRIVATE)
    var theme by mutableStateOf(prefs.getString("theme", "System")!!)
    var fontScale by mutableStateOf(prefs.getFloat("fontScale", 1f))
    var rond by mutableStateOf(prefs.getFloat("rond", 0f))
    var motion by mutableStateOf(prefs.getString("motion", "Expressive")!!)
    var powerSave by mutableStateOf(prefs.getBoolean("powerSave", false))
    var floatingBar by mutableStateOf(prefs.getBoolean("floatingBar", false))
    fun save() { prefs.edit().putString("theme", theme).putFloat("fontScale", fontScale).putFloat("rond", rond).putString("motion", motion).putBoolean("powerSave", powerSave).putBoolean("floatingBar", floatingBar).apply() }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val reveal = RevealState(start = if (savedInstanceState == null) 0f else 1f)
        SplashHandoff.install(this, reveal)
        // A start without the splash animation never calls the handoff; show the page after a moment.
        window.decorView.postDelayed({ if (reveal.value < 1f) reveal.value = 1f }, 1500)
        setContent {
            val context = androidx.compose.ui.platform.LocalContext.current
            val settings = remember { LabSettings(context) }
            val verdict = remember { Verdict(context) }
            val topics = remember { round2Topics() + loadingTopics() + settingsTopics() + controlTopics() + contentTopics() + motionTopics() + typeTopics() }
            val dark = when (settings.theme) { "Dark" -> true; "Light" -> false; else -> androidx.compose.foundation.isSystemInDarkTheme() }
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, density.fontScale * settings.fontScale)) {
                FamilyTheme(round = settings.rond, motion = if (settings.motion == "Expressive") MotionScheme.expressive() else MotionScheme.standard(), dark = dark) {
                    CompositionLocalProvider(LocalPowerSave provides settings.powerSave) {
                        if (intent.getBooleanExtra("theme_continuity", false)) ThemeContinuityGallery()
                        else LabRoot(settings, verdict, topics, Modifier.splashReveal(reveal))
                    }
                }
            }
        }
    }
}

private val tabs = listOf(NavItem("Parts", "widgets"), NavItem("Motion", "sync"), NavItem("Type", "description"), NavItem("Screens", "apps"), NavItem("Verdict", "star"))

@Composable
private fun LabRoot(settings: LabSettings, verdict: Verdict, topics: List<Topic>, modifier: Modifier) {
    var tab by remember { mutableIntStateOf(0) }
    var showSettings by remember { mutableStateOf(false) }
    val titles = listOf("Parts", "Motion", "Type and colour", "Screens", "Verdict")
    PageScaffold(titles[tab], null, modifier, actions = { HeaderAction(Glyph.TUNE, "Lab settings", { showSettings = true }) },
        bottomBar = { FamilyNavBar(tabs, tab, { tab = it }, floating = settings.floatingBar) }) {
        when (tab) {
            0 -> TopicList(topics.filter { it.category !in setOf("Motion", "Type and colour") }, verdict)
            1 -> { MorphGallery(verdict); GlyphGallery(); HapticsLab(); TopicList(topics.filter { it.category == "Motion" }, verdict) }
            2 -> { TypeSpecimenCard(); TopicList(topics.filter { it.category == "Type and colour" }, verdict) }
            3 -> ScreensPage(verdict)
            else -> VerdictPage(topics, verdict, settings)
        }
    }
    if (showSettings) SettingsDialog(settings) { showSettings = false }
}

@Composable
private fun TypeSpecimenCard() {
    androidx.compose.material3.Surface(shape = androidx.compose.foundation.shape.RoundedCornerShape(28.dp), color = ua.olex.family.Surfaces.card) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Type scale, as it is now", style = androidx.compose.material3.MaterialTheme.typography.titleMedium); TypeSpecimen()
            Text("Colour roles, from your wallpaper", style = androidx.compose.material3.MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp)); ColourRoles()
        }
    }
}

@Composable
private fun SettingsDialog(s: LabSettings, onDismiss: () -> Unit) {
    AlertDialog(onDismissRequest = { s.save(); onDismiss() }, confirmButton = { ua.olex.family.FamilyButton("Done", { s.save(); onDismiss() }, kind = ua.olex.family.ButtonKind.TEXT) }, title = { Text("Judge it in...") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Theme"); FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { listOf("System", "Light", "Dark").forEach { FamilyChip(it, s.theme == it, { s.theme = it }) } }
            Text("Font size  x${"%.2f".format(s.fontScale)}"); Slider(s.fontScale, { s.fontScale = it }, valueRange = 0.85f..2f)
            Text("Font cut"); FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { FamilyChip("Standard", s.rond == 0f, { s.rond = 0f }); FamilyChip("Rounded", s.rond == 100f, { s.rond = 100f }) }
            Text("Motion"); FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { listOf("Expressive", "Standard").forEach { FamilyChip(it, s.motion == it, { s.motion = it }) } }
            Text("Bottom bar"); FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { FamilyChip("Full width", !s.floatingBar, { s.floatingBar = false }); FamilyChip("Floating", s.floatingBar, { s.floatingBar = true }) }
            Text("Battery Saver"); FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { FamilyChip("Off", !s.powerSave, { s.powerSave = false }); FamilyChip("Simulate on", s.powerSave, { s.powerSave = true }) }
        }
    })
}
