package ua.olex.pc

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon
import android.os.Bundle
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.util.SizeF
import android.view.View
import android.widget.RemoteViews

/**
 * Scenes from outside the app (docs/IDEAS.md 73, 74, 76): launcher shortcuts, two Quick Settings tiles and a widget.
 * Each opens the app with the scene to run, so a scene runs the same way wherever it starts, and only while the app
 * is open; nothing runs in the background.
 */
object Outside {
    const val RUN = "ua.olex.pc.RUN_SCENE"
    const val SCENE = "scene"
    /** Launchers show four dynamic shortcuts; the widget and tiles show the first pinned scenes the same way. */
    const val MAX = 4

    fun intent(context: Context, id: String): Intent = Intent(context, MainActivity::class.java).setAction(RUN).putExtra(SCENE, id)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)

    fun pending(context: Context, id: String): PendingIntent =
        PendingIntent.getActivity(context, id.hashCode(), intent(context, id), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    fun openApp(context: Context): PendingIntent = PendingIntent.getActivity(context, 0,
        Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE)

    /** The scenes outside the app shows: the ones on Home, in their order. */
    fun shown(scenes: List<Scene>): List<Scene> = scenes.filter { it.pinned && it.steps.isNotEmpty() }.take(MAX)

    private fun shortcut(context: Context, scene: Scene): ShortcutInfo = ShortcutInfo.Builder(context, scene.id)
        .setShortLabel(scene.name.take(24)).setLongLabel(scene.name)
        .setIcon(Icon.createWithResource(context, R.drawable.ic_shortcut_scene))
        .setIntent(intent(context, scene.id)).build()

    /** Brings every outside place up to date after the scenes changed. */
    fun refresh(context: Context, scenes: List<Scene>) {
        val sm = context.getSystemService(ShortcutManager::class.java)
        if (sm != null) runCatching {
            sm.dynamicShortcuts = shown(scenes).map { shortcut(context, it) }
            val ids = scenes.map { it.id }.toSet()
            val gone = sm.pinnedShortcuts.map { it.id }.filter { it !in ids }
            if (gone.isNotEmpty()) sm.disableShortcuts(gone, "This scene was deleted")
            sm.updateShortcuts(scenes.filter { s -> sm.pinnedShortcuts.any { it.id == s.id } }.map { shortcut(context, it) })
        }
        SceneWidget.update(context)
        for (c in listOf(SceneTile1::class.java, SceneTile2::class.java)) runCatching { TileService.requestListeningState(context, ComponentName(context, c)) }
    }

    /** Asks the launcher to put the scene on the home screen; false when it cannot. */
    fun pin(context: Context, scene: Scene): Boolean {
        val sm = context.getSystemService(ShortcutManager::class.java) ?: return false
        if (!sm.isRequestPinShortcutSupported) return false
        return runCatching { sm.requestPinShortcut(shortcut(context, scene), null) }.getOrDefault(false)
    }

    fun used(context: Context, id: String) { runCatching { context.getSystemService(ShortcutManager::class.java)?.reportShortcutUsed(id) } }
}

/** A Quick Settings tile for the [index]th scene on Home; the tile is never "on", since a scene is a one-off. */
abstract class SceneTile(private val index: Int) : TileService() {
    override fun onStartListening() {
        val tile = qsTile ?: return
        val scene = Outside.shown(Store(this).scenes()).getOrNull(index)
        tile.label = scene?.name ?: "PC scene ${index + 1}"
        tile.subtitle = if (scene == null) "Not set" else "PC scene"
        tile.icon = Icon.createWithResource(this, R.drawable.ic_auto_awesome)
        tile.state = if (scene == null) Tile.STATE_UNAVAILABLE else Tile.STATE_INACTIVE
        tile.updateTile()
    }

    override fun onClick() {
        val scene = Outside.shown(Store(this).scenes()).getOrNull(index) ?: return
        startActivityAndCollapse(Outside.pending(this, scene.id))
    }
}

class SceneTile1 : SceneTile(0)
class SceneTile2 : SceneTile(1)

/** The scenes widget: one row of scenes when small, the PC's name over a list when taller. */
class SceneWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        for (id in ids) manager.updateAppWidget(id, views(context, Store(context).scenes(), Store(context).paired()?.name))
    }

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle) {
        manager.updateAppWidget(id, views(context, Store(context).scenes(), Store(context).paired()?.name))
    }

    companion object {
        private val chips = intArrayOf(R.id.scene1, R.id.scene2, R.id.scene3, R.id.scene4)

        fun update(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, SceneWidget::class.java))
            if (ids.isNotEmpty()) SceneWidget().onUpdate(context, manager, ids)
        }

        /** Both sizes; the launcher picks by the space it gives the widget. */
        fun views(context: Context, scenes: List<Scene>, pc: String?): RemoteViews = RemoteViews(mapOf(
            SizeF(110f, 40f) to one(context, R.layout.widget_scenes_row, scenes, pc, rows = 3),
            SizeF(180f, 160f) to one(context, R.layout.widget_scenes, scenes, pc, rows = 4),
        ))

        fun one(context: Context, layout: Int, scenes: List<Scene>, pc: String?, rows: Int): RemoteViews {
            val v = RemoteViews(context.packageName, layout)
            val shown = Outside.shown(scenes).take(rows)
            v.setTextViewText(R.id.title, pc ?: "PC")
            v.setOnClickPendingIntent(R.id.title, Outside.openApp(context))
            v.setViewVisibility(R.id.empty, if (shown.isEmpty()) View.VISIBLE else View.GONE)
            v.setTextViewText(R.id.empty, if (pc == null) "Pair PC with your computer first" else "Make a scene in PC and show it on Home")
            v.setOnClickPendingIntent(R.id.empty, Outside.openApp(context))
            for ((i, chip) in chips.withIndex()) {
                val s = shown.getOrNull(i)
                v.setViewVisibility(chip, if (s == null) View.GONE else View.VISIBLE)
                if (s != null) {
                    v.setTextViewText(chip, s.name)
                    v.setContentDescription(chip, "Run ${s.name}")
                    v.setOnClickPendingIntent(chip, Outside.pending(context, s.id))
                }
            }
            return v
        }
    }
}
