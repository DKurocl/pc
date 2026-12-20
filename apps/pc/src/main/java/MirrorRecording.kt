package ua.olex.pc

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.media.MediaRecorder
import android.os.Environment
import android.os.SystemClock
import android.provider.MediaStore
import android.view.Surface
import java.util.concurrent.ArrayBlockingQueue

/** Keep a single fresh frame while the encoder works. Stop wakes a blocked consumer, even with no new picture. */
internal class MovieFrames<T : Any> {
    private class Entry<T>(val value: T?)
    private val queue = ArrayBlockingQueue<Entry<T>>(1)
    private var stopped = false

    @Synchronized fun offer(frame: T) {
        if (stopped) return
        queue.poll()
        queue.add(Entry(frame))
    }

    @Synchronized fun stop() {
        if (stopped) return
        stopped = true
        queue.poll()
        queue.add(Entry(null))
    }

    fun next(): T? = queue.take().value
}

/** Keep the encoded dimensions constant if the PC rotates or a mirrored window changes shape. */
internal data class MovieSize(val width: Int, val height: Int) {
    fun fit(w: Int, h: Int): RectF {
        val scale = minOf(width.toFloat() / w, height.toFloat() / h)
        val left = (width - w * scale) / 2
        val top = (height - h * scale) / 2
        return RectF(left, top, width - left, height - top)
    }

    companion object {
        fun forFrame(w: Int, h: Int) = if (w >= h) MovieSize(1280, 720) else MovieSize(720, 1280)
    }
}

/** Runs off the main thread. Only the mirror images enter the video, never phone UI or audio. */
internal fun recordMirror(context: Context, first: Bitmap, frames: MovieFrames<Bitmap>) {
    val resolver = context.contentResolver
    val values = ContentValues().apply {
        put(MediaStore.Video.Media.DISPLAY_NAME, "PC-${System.currentTimeMillis()}.mp4")
        put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
        put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/PC")
        put(MediaStore.Video.Media.IS_PENDING, 1)
    }
    val uri = checkNotNull(resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values))
    var published = false
    try {
        checkNotNull(resolver.openFileDescriptor(uri, "rw")).use { output ->
            val recorder = MediaRecorder(context)
            var input: Surface? = null
            try {
                val size = MovieSize.forFrame(first.width, first.height)
                recorder.setVideoSource(MediaRecorder.VideoSource.SURFACE)
                recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                recorder.setVideoEncoder(MediaRecorder.VideoEncoder.H264)
                recorder.setVideoSize(size.width, size.height)
                recorder.setVideoFrameRate(10)
                recorder.setVideoEncodingBitRate(4_000_000)
                recorder.setOutputFile(output.fileDescriptor)
                recorder.setOnErrorListener { _, _, _ -> frames.stop() }
                recorder.prepare()
                val surface = recorder.surface
                input = surface
                recorder.start()
                val paint = Paint(Paint.FILTER_BITMAP_FLAG)
                fun draw(bitmap: Bitmap) {
                    val canvas = surface.lockHardwareCanvas()
                    try {
                        canvas.drawColor(Color.BLACK)
                        canvas.drawBitmap(bitmap, null, size.fit(bitmap.width, bitmap.height), paint)
                    } finally {
                        surface.unlockCanvasAndPost(canvas)
                    }
                }
                val started = SystemClock.elapsedRealtime()
                var frame = first
                while (true) {
                    draw(frame)
                    frame = frames.next() ?: break
                }
                // Give even a very short recording a second sample and end the timeline at Stop.
                val wait = started + 200 - SystemClock.elapsedRealtime()
                if (wait > 0) SystemClock.sleep(wait)
                draw(frame)
                recorder.stop()
            } finally {
                input?.release()
                recorder.release()
            }
        }
        values.clear()
        values.put(MediaStore.Video.Media.IS_PENDING, 0)
        check(resolver.update(uri, values, null, null) == 1)
        published = true
    } finally {
        if (!published) resolver.delete(uri, null, null)
    }
}
