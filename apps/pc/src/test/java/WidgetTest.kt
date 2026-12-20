package ua.olex.pc

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.widget.FrameLayout
import org.robolectric.RuntimeEnvironment
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The scenes widget in both sizes, light and dark, rendered from its RemoteViews into the gallery folder. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class WidgetTest {
    private val scenes = listOf(
        Scene("g1", "Game night", listOf(Step.Wake, Step.SignIn, Step.Launch("a1b2c3d4e5f6", "Dota 2"))),
        Scene("b1", "Bedtime", listOf(Step.Power(PowerAction.SLEEP))),
        Scene("m1", "Music", listOf(Step.Volume(30), Step.Media(MediaAction.PLAY_PAUSE))),
        Scene("h1", "Hidden", listOf(Step.Wake), pinned = false),
        Scene("e1", "Empty", emptyList()),
    )

    private fun render(name: String, layout: Int, rows: Int, list: List<Scene>, wDp: Int, hDp: Int, pc: String? = "DESKTOP 7800X3D") {
        val context = RuntimeEnvironment.getApplication()
        val parent = FrameLayout(context)
        val view = SceneWidget.one(context, layout, list, pc, rows).apply(context, parent)
        val d = context.resources.displayMetrics.density
        val w = (wDp * d).toInt(); val h = (hDp * d).toInt()
        view.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, w, h)
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap))
        val folder = File("build/reports/ui-previews").apply { mkdirs() }
        folder.resolve("$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun all(variant: String) {
        render("widget-tall-$variant", R.layout.widget_scenes, 4, scenes, 250, 240)
        render("widget-row-$variant", R.layout.widget_scenes_row, 3, scenes, 330, 64)
        render("widget-empty-$variant", R.layout.widget_scenes, 4, emptyList(), 250, 180)
        render("widget-row-empty-$variant", R.layout.widget_scenes_row, 3, emptyList(), 250, 64, pc = null)
    }

    @Test fun light() = all("light")
    @Config(qualifiers = "night") @Test fun dark() = all("dark")

    @Test fun onlyPinnedScenesWithStepsGoOutside() {
        assertEquals(listOf("g1", "b1", "m1"), Outside.shown(scenes).map { it.id })
        assertEquals(4, Outside.shown(List(6) { Scene("s$it", "S$it", listOf(Step.Wake)) }).size)
    }
}
