package ua.olex.pc

import android.content.Intent
import android.content.pm.PackageManager
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import ua.olex.family.*

/** Read-only Android text processing. Only Android's chooser and the selected handler receive the draft. */
internal fun translationRequest(text: String): Intent {
    require(ClipText.valid(text))
    return Intent(Intent.ACTION_PROCESS_TEXT)
        .setType("text/plain")
        .putExtra(Intent.EXTRA_PROCESS_TEXT, text)
        .putExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, true)
}

@Composable
internal fun TranslateButton(text: String, enabled: Boolean) {
    val context = LocalContext.current
    var message by remember(text) { mutableStateOf<String?>(null) }
    FamilyButton("Translate with", {
        message = runCatching {
            val request = translationRequest(text)
            val handlers = context.packageManager.queryIntentActivities(
                Intent(Intent.ACTION_PROCESS_TEXT).setType("text/plain"),
                PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong()))
            if (handlers.none { it.activityInfo?.exported == true }) "Install a translation app that supports selected text."
            else {
                context.startActivity(Intent.createChooser(request, "Choose a translation app"))
                null
            }
        }.getOrElse { "Could not open a translation app." }
    }, enabled = enabled && ClipText.valid(text), glyph = Glyph.LANGUAGE)
    message?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
}
