package ua.olex.pc

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToLong
import org.json.JSONObject
import ua.olex.family.*

const val HEALTH_AGENT = "1.17.0"

enum class Reading(val key: String, val label: String, val unit: String = "%") {
    CPU("cpu", "CPU"), MEMORY("ram", "RAM"), GPU("gpu", "GPU"), VIDEO("vram", "VRAM"),
    TEMPERATURE("temperature", "Temperature", "°C"), POWER("watts", "GPU power", "W"),
    DOWNLOAD("down", "Download", ""), UPLOAD("up", "Upload", "");

    fun format(value: Long) = if (unit.isEmpty()) bits(value) else "$value $unit"
}

data class HealthMinute(val at: Long, val values: Map<Reading, Long>)
data class PcDrive(val index: Int, val model: String, val warning: Boolean?, val temperature: Int?, val wear: Int?, val hours: Long?) {
    val title get() = "Disk $index" + if (model.isBlank()) "" else " · $model"
    val summary get() = listOfNotNull(
        when (warning) {
            true -> "SMART warning"
            false -> "No SMART warning"
            null -> "SMART unavailable"
        },
        temperature?.let { "$it °C" }, wear?.let { "$it % endurance used" }, hours?.let { "$it h powered on" },
    ).joinToString(" · ")
}

data class HealthEvent(val at: Long, val source: String, val id: Int, val reason: String?) {
    val summary get() = listOfNotNull(reason, "$source · Event $id", healthTime(at)).joinToString("\n")
}

data class HealthReport(
    val at: Long, val points: List<HealthMinute>, val drives: List<PcDrive>, val error: HealthEvent?, val shutdown: HealthEvent?,
) {
    /** One slot per minute for the hour or per 24 minutes for the day. A missing sample is never a zero. */
    fun series(reading: Reading, day: Boolean): List<Long?> {
        val bins = List(60) { mutableListOf<Long>() }
        for (point in points) {
            val value = point.values[reading] ?: continue
            val ago = at / 60 - point.at / 60
            if (ago in 0 until (if (day) 1440L else 60L)) bins[59 - ago.toInt() / (if (day) 24 else 1)] += value
        }
        return bins.map { if (it.isEmpty()) null else it.average().roundToLong() }
    }
}

internal fun healthReport(json: String): HealthReport {
    val data = JSONObject(json)
    fun JSONObject.number(key: String) = if (isNull(key)) null else getLong(key)
    fun event(key: String) = data.optJSONObject(key)?.let {
        HealthEvent(it.getLong("at"), it.getString("source"), it.getInt("id"),
            if (it.isNull("reason")) null else it.getString("reason"))
    }
    val points = data.getJSONArray("points")
    val drives = data.getJSONArray("drives")
    require(points.length() <= 1440 && drives.length() <= 32)
    return HealthReport(data.getLong("at"), List(points.length()) { i ->
        val p = points.getJSONObject(i)
        HealthMinute(p.getLong("at"), buildMap {
            for (r in Reading.entries) p.number(r.key)?.let { put(r, it) }
        })
    }, List(drives.length()) { i ->
        val d = drives.getJSONObject(i)
        PcDrive(d.getInt("index"), d.getString("model"), if (d.isNull("warning")) null else d.getBoolean("warning"),
            d.number("temperature")?.toInt(), d.number("wear")?.toInt(), d.number("hours"))
    }, event("error"), event("shutdown"))
}

private fun healthTime(at: Long): String = Instant.ofEpochSecond(at).atZone(ZoneId.systemDefault())
    .format(DateTimeFormatter.ofPattern("MMM d, HH:mm", Locale.ENGLISH))

internal fun estimatedGpuCost(watts: Long, price: Double, days: Int) = watts * 24.0 * days / 1000 * price

internal fun healthIssue(state: PcState?) = when {
    state == null -> "The PC is not answering"
    !agentAtLeast(state.version, HEALTH_AGENT) -> "Update PC Agent to $HEALTH_AGENT or later"
    else -> null
}

/** Alert once per episode. Losing the connection is not evidence that Windows is asleep. */
internal class HealthAlerts {
    private var reachable: Boolean? = null
    private var mains: Boolean? = null
    private val active = mutableSetOf<String>()

    fun reset() {
        reachable = null
        mains = null
        active.clear()
    }

    fun accept(link: Link): List<String> = buildList {
        val now = when (link) {
            is Link.Online, Link.AwayUp -> true
            Link.Asleep -> false
            else -> return@buildList
        }
        if (reachable != null && reachable != now) add(if (now) "PC is reachable again" else "PC is no longer reachable")
        reachable = now
        val state = (link as? Link.Online)?.state ?: return@buildList
        if (healthIssue(state) != null) return@buildList
        val live = state.monitor ?: return@buildList
        live.mains?.let { incoming ->
            if (mains != null && mains != incoming) add(if (incoming) "PC mains power restored" else "PC switched to battery power")
            mains = incoming
        }
        val conditions = buildMap {
            val gpu = live.gpu
            if (gpu != null && gpu.temp >= 85) put("gpu", "GPU temperature is ${gpu.temp} °C")
            if (gpu?.throttled == true) put("limit", "GPU is slowing down due to heat")
            for (drive in live.disks) {
                if (drive.total > 0 && (drive.total - drive.used) * 100.0 / drive.total < 5) {
                    put("disk-${drive.name}", "Less than 5 % free on ${drive.name}")
                }
            }
        }
        active.retainAll(conditions.keys)
        for ((key, text) in conditions) if (active.add(key)) add(text)
    }

    fun observe(context: Context, store: Store, link: Link) {
        if (!store.healthAlerts()) { reset(); return }
        accept(link).forEach { notify(context, it) }
    }

    companion object {
        private const val CHANNEL = "pc-health"
        fun notify(context: Context, text: String) {
            val notes = context.getSystemService(NotificationManager::class.java) ?: return
            if (context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
            runCatching {
                notes.createNotificationChannel(NotificationChannel(CHANNEL, "PC health", NotificationManager.IMPORTANCE_DEFAULT))
                val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
                notes.notify(CHANNEL, text.hashCode(), Notification.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_tile)
                    .setContentTitle("PC").setContentText(text).setContentIntent(open).setAutoCancel(true)
                    .setVisibility(Notification.VISIBILITY_PRIVATE).build())
            }
        }
    }
}

@Composable
private fun HealthGraph(report: HealthReport) {
    var day by rememberSaveable { mutableStateOf(false) }
    var reading by rememberSaveable { mutableStateOf(Reading.CPU) }
    val shown = remember(report, day, reading) { report.series(reading, day) }
    val valid = shown.filterNotNull()
    val color = MaterialTheme.colorScheme.primary
    val grid = MaterialTheme.colorScheme.outlineVariant
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FamilyChip("Last hour", !day, { day = false })
        FamilyChip("Last day", day, { day = true })
    }
    HeroCard(container = Surfaces.card) {
        Text(reading.label, style = MaterialTheme.typography.titleMedium)
        if (valid.isEmpty()) Text("No samples in this period", style = MaterialTheme.typography.bodyMedium)
        else {
            val peak = valid.max()
            val scale = maxOf(peak, if (reading.unit == "%") 100L else 1L)
            val label = "Low ${reading.format(valid.min())} · High ${reading.format(peak)}"
            Text(label, style = MaterialTheme.typography.bodyLarge)
            Canvas(Modifier.fillMaxWidth().height(116.dp).semantics { contentDescription = label }) {
                val step = size.width / shown.size
                for (i in 0..2) {
                    val y = size.height * i / 2
                    drawLine(grid, Offset(0f, y), Offset(size.width, y), 1.dp.toPx())
                }
                shown.forEachIndexed { i, value ->
                    if (value != null) {
                        val x = (i + 0.5f) * step
                        val y = size.height * (1 - value.toFloat() / scale)
                        drawLine(color, Offset(x, size.height), Offset(x, y), step * 0.64f, StrokeCap.Round)
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(if (day) "24 h ago" else "1 h ago", style = MaterialTheme.typography.labelMedium)
                Text(healthTime(report.at), style = MaterialTheme.typography.labelMedium)
            }
        }
        Text("Averages while connected. Gaps mean no readings.", style = MaterialTheme.typography.bodySmall)
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        for (item in Reading.entries) {
            if (item == reading || report.points.any { item in it.values }) {
                FamilyChip(item.label, reading == item, { reading = item })
            }
        }
    }
}

@Composable
private fun LiveHealth(m: Monitor) {
    val gpu = m.gpu
    val watts = gpu?.milliwatts?.let { (it + 500) / 1000 }
    val facts = buildList {
        add("Windows uptime" to uptime(m.uptime))
        m.mains?.let { add("Power source" to if (it) "Mains" else "Battery") }
        add("CPU load" to "${m.cpuLoad} %")
        add("Memory" to share(m.memoryUsed, m.memoryTotal))
        if (gpu != null) {
            add("GPU load" to "${gpu.load} %")
            add("GPU temperature" to "${gpu.temp} °C")
            add("Video memory" to share(gpu.vramUsed, gpu.vramTotal))
            gpu.fan?.let { add("GPU fan target" to "$it %") }
            watts?.let { add("GPU power" to "$it W") }
            gpu.throttled?.let { add("Thermal slowdown" to if (it) "Yes" else "No") }
        }
        add("Download" to bits(m.netDown))
        add("Upload" to bits(m.netUp))
    }
    GroupTitle("Live sensors")
    StatGrid(facts, alert = if (gpu?.throttled == true) "Thermal slowdown" else if ((gpu?.temp ?: 0) >= 85) "GPU temperature" else null)
    if (watts != null) {
        var rate by remember { mutableStateOf(TextFieldValue("")) }
        FamilyGroup("GPU cost estimate", listOf({ p ->
            FamilyRow(p, "At the current GPU power", "GPU only, assuming the same draw for 24 hours a day")
        }))
        FamilyTextField(rate, { rate = it }, "Electricity price in UAH per kWh", singleLine = true, autoCorrect = false)
        val cost = rate.text.replace(',', '.').toDoubleOrNull()?.takeIf { it in 0.0..100000.0 }
        if (cost != null) {
            fun amount(days: Int) = "%.2f UAH".format(Locale.ROOT, estimatedGpuCost(watts, cost, days))
            StatGrid("One day" to amount(1), "30 days" to amount(30))
        } else if (rate.text.isNotBlank()) Text("Enter a price from 0 to 100000", color = MaterialTheme.colorScheme.error)
    }
    if (m.disks.isNotEmpty()) FamilyGroup("Free space", m.disks.map { disk ->
        @Composable { p: RowPlace -> FamilyRow(p, disk.name, "${bytes(disk.total - disk.used)} free of ${bytes(disk.total)}") }
    })
}

@Composable
private fun AlertSwitch(ui: Ui, actions: Actions) {
    val context = LocalContext.current
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { actions.healthAlerts(it) }
    FamilyGroup("Notifications", listOf({ p ->
        SwitchRow(p, "PC alerts", "While PC is open, report GPU heat from 85 °C, thermal slowdown, under 5 % disk space, file transfers, power source and connection changes", ui.healthAlerts) {
            if (it && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
                permission.launch(Manifest.permission.POST_NOTIFICATIONS)
            else actions.healthAlerts(it)
        }
    }))
}

@Composable
internal fun HealthPage(ui: Ui, actions: Actions, back: () -> Unit) {
    val state = (ui.link as? Link.Online)?.state
    val issue = healthIssue(state)
    val health = ui.health
    LaunchedEffect(issue) { if (issue == null) actions.loadHealth() }
    PageScaffold("PC health", back, actions = {
        if (issue == null && health != Fetch.Loading) HeaderAction(Glyph.REFRESH, "Refresh PC health", actions::loadHealth)
    }) {
        if (issue != null) {
            EmptyState(Glyph.SPEED, "PC health unavailable", issue)
            return@PageScaffold
        }
        when (health) {
            Fetch.Loading, Fetch.Off -> HeroCard(container = Surfaces.card) { Text("Reading PC health") }
            is Fetch.Failed -> HeroCard(container = Surfaces.card) {
                Text(health.message)
                FamilyButton("Try again", actions::loadHealth, glyph = Glyph.REFRESH)
            }
            is Fetch.Ready -> HealthGraph(health.value)
        }
        AlertSwitch(ui, actions)
        state?.monitor?.let { LiveHealth(it) }
        if (health is Fetch.Ready) {
            val report = health.value
            FamilyGroup("Physical disks", report.drives.map { drive ->
                @Composable { p: RowPlace -> FamilyRow(p, drive.title, drive.summary, leading = { EntryIcon(Glyph.STORAGE) }) }
            }.ifEmpty { listOf(@Composable { p: RowPlace -> FamilyRow(p, "No physical disk data", "Windows did not report any devices") }) })
            FamilyGroup("Windows system log", listOf(
                { p -> FamilyRow(p, "Last system error", report.error?.summary ?: "No event available") },
                { p -> FamilyRow(p, "Last shutdown or restart", report.shutdown?.summary ?: "No event available") },
            ))
            Text("Graphs, physical disks and events updated at ${healthTime(report.at)}. Refresh to read them again.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
