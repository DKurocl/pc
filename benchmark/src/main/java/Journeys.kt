package owner.performance.benchmark

import android.content.Intent
import androidx.benchmark.macro.*
import androidx.benchmark.macro.junit4.*
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import org.junit.Rule
import org.junit.Test

private val app get() = requireNotNull(InstrumentationRegistry.getArguments().getString("targetPackage"))
private fun MacrobenchmarkScope.openGallery() {
    startActivityAndWait(Intent().setClassName(app, "owner.performance.gallery.PerformanceGallery").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
    check(device.wait(Until.hasObject(By.text("Open item")), 5000))
}
private fun MacrobenchmarkScope.tap(label: String) {
    requireNotNull(device.wait(Until.findObject(By.text(label)),5000)) { label }.click()
    device.waitForIdle()
}
private fun MacrobenchmarkScope.exercise(name: String) {
    when(name) {
        "scroll" -> {
            device.swipe(device.displayWidth/2,device.displayHeight*3/4,device.displayWidth/2,device.displayHeight/4,25)
            device.waitForIdle()
            check(!device.hasObject(By.text("Entry 0")))
        }
        "tab" -> { tap("Recent"); check(device.wait(Until.hasObject(By.text("Recent entry 0")),5000)) }
        "sheet" -> { tap("Edit item"); check(device.wait(Until.hasObject(By.text("Close editor")),5000)) }
        "page" -> { tap("Open item"); check(device.wait(Until.hasObject(By.text("Item details")),5000)) }
        else -> error(name)
    }
}
class Timing {
    @get:Rule val rule = MacrobenchmarkRule()
    @Test fun coldStart() = rule.measureRepeated(app,listOf(StartupTimingMetric()),compilationMode=CompilationMode.None(),
        startupMode=StartupMode.COLD,iterations=5,setupBlock={pressHome()}) { startActivityAndWait() }
    private fun frames(name:String) = rule.measureRepeated(app,listOf(FrameTimingMetric()),
        compilationMode=CompilationMode.None(),iterations=5,setupBlock={ openGallery() }) { exercise(name) }
    @Test fun scroll() = frames("scroll")
    @Test fun tab() = frames("tab")
    @Test fun sheet() = frames("sheet")
    @Test fun page() = frames("page")
}
class Profile {
    @get:Rule val profile = BaselineProfileRule()
    @Test fun startup() = profile.collect(app, includeInStartupProfile = true) { pressHome(); startActivityAndWait() }
    @Test fun journeys() = profile.collect(app) { for(name in listOf("scroll","tab","sheet","page")) { openGallery(); exercise(name) } }
}
