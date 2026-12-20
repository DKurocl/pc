package ua.olex.pc

import android.graphics.RectF
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MirrorRecordingTest {
    @Test fun videoPreservesAspectAndFitsChangesWithoutCropping() {
        val landscape = MovieSize.forFrame(2560, 1440)
        assertEquals(MovieSize(1280, 720), landscape)
        assertEquals(RectF(0f, 0f, 1280f, 720f), landscape.fit(2560, 1440))
        assertEquals(RectF(460f, 0f, 820f, 720f), landscape.fit(320, 640))
        val portrait = MovieSize.forFrame(720, 1280)
        assertEquals(MovieSize(720, 1280), portrait)
        assertEquals(RectF(0f, 280f, 720f, 1000f), portrait.fit(400, 400))
    }

    @Test(timeout = 3000) fun slowEncoderKeepsOnlyTheLatestAndStopRejectsLateFrames() {
        val frames = MovieFrames<Int>()
        repeat(100) { frames.offer(it) }
        assertEquals(99, frames.next())
        frames.offer(100)
        frames.stop()
        frames.stop()
        frames.offer(101)
        assertNull(frames.next())
    }

    @Test(timeout = 3000) fun canStopWhileWaitingForTheNextFrame() {
        val frames = MovieFrames<Int>()
        val worker = java.util.concurrent.FutureTask { frames.next() }
        Thread(worker).start()
        frames.stop()
        assertNull(worker.get())
    }
}
