package ua.olex.lab

import android.app.Activity
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.VideoView
import java.io.File

/** Offline review. The staged directory holds opaque pair numbers. The key stays on the host. */
class BlindActivity : Activity() {
    private val media by lazy { File(filesDir, "blind") }
    private val session by lazy { File(media, "session.txt").takeIf { it.isFile }?.readText()?.trim().orEmpty() }
    private val answers by lazy { getSharedPreferences("blind-" + session, MODE_PRIVATE) }
    private lateinit var body: LinearLayout
    private lateinit var video: VideoView
    private var pair = 1
    private var generation = 0
    private var cover: android.view.View? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(20, 22, 26))
            setPadding(dp(16), dp(12), dp(16), dp(12))
            fitsSystemWindows = true
        }
        setContentView(body)
        pair = answers.getInt("pair", 1).coerceIn(1, 10)
        drawPair()
    }

    private fun dp(n: Int) = (resources.displayMetrics.density * n + .5f).toInt()
    private fun label(value: String, size: Float) = TextView(this).also {
        it.text = value
        it.textSize = size
        it.setTextColor(Color.WHITE)
        it.gravity = Gravity.CENTER
        body.addView(it)
    }

    private fun button(row: LinearLayout, name: String, action: () -> Unit): Button =
        Button(this).also {
            it.text = name
            it.isAllCaps = false
            it.setOnClickListener { action() }
            row.addView(it, LinearLayout.LayoutParams(0, -2, 1f))
        }

    private fun row() = LinearLayout(this).also { body.addView(it) }
    private fun prefix() = pair.toString().padStart(2, '0')
    private fun clip(side: String) = File(media, prefix() + "-" + side.lowercase() + ".mp4")

    private fun drawPair() {
        generation++
        if (::video.isInitialized) video.stopPlayback()
        body.removeAllViews()
        if (session.isEmpty() || !(1..10).all { i ->
                listOf("a", "b").all { File(media, i.toString().padStart(2, '0') + "-" + it + ".mp4").isFile }
            }) {
            label("Waiting for the ten pairs", 22f)
            button(row(), "Check again") { recreate() }
            return
        }
        if (answers.getBoolean("submitted", false)) {
            label("Review complete", 26f)
            label("Your ten choices have been saved.", 18f)
            return
        }
        label("Pair " + pair + " of 10", 24f)
        val status = label("Watch both clips. Which one is Google?", 16f)
        val frame = android.widget.FrameLayout(this)
        body.addView(frame, LinearLayout.LayoutParams(-1, 0, 1f))
        video = VideoView(this)
        frame.addView(video, android.widget.FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))
        val curtain = android.view.View(this).apply { setBackgroundColor(Color.rgb(20, 22, 26)) }
        frame.addView(curtain, android.widget.FrameLayout.LayoutParams(-1, -1))
        cover = curtain
        val playRow = row()
        val choices = row()
        for (side in listOf("A", "B")) {
            button(playRow, "Play " + side) {
                val token = ++generation
                curtain.visibility = android.view.View.VISIBLE
                video.stopPlayback()
                video.setOnInfoListener { _, what, _ ->
                    if (token == generation && what == android.media.MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) {
                        curtain.visibility = android.view.View.INVISIBLE
                    }
                    false
                }
                video.setOnCompletionListener {
                    if (token == generation) curtain.visibility = android.view.View.VISIBLE
                }
                // Playback never changes the answer controls, prompt or clip framing.
                video.setOnErrorListener { _, _, _ ->
                    if (token == generation) status.text = "Playback failed. Tap Play to retry."
                    true
                }
                video.setVideoURI(Uri.fromFile(clip(side)))
                video.start()
            }
            button(choices, "Google is " + side) {
                answers.edit().putString("choice" + pair, side).apply()
                pair = (pair + 1).coerceAtMost(10)
                answers.edit().putInt("pair", pair).apply()
                drawPair()
            }
        }
        val nav = row()
        button(nav, "Previous") {
            pair--
            answers.edit().putInt("pair", pair).apply()
            drawPair()
        }.isEnabled = pair > 1
        if (pair == 10 && (1..10).all { answers.contains("choice" + it) }) {
            val selection = answers.getString("choice10", "")
            status.text = "Pair 10 saved as " + selection + ". Submit when ready."
            button(nav, "Submit all") {
                val result = org.json.JSONObject().put("session", session)
                val picks = org.json.JSONArray()
                for (i in 1..10) picks.put(answers.getString("choice" + i, null))
                result.put("picks", picks)
                val target = android.util.AtomicFile(File(media, "submitted.json"))
                val stream = target.startWrite()
                try {
                    stream.write(result.toString().toByteArray(Charsets.UTF_8))
                    target.finishWrite(stream)
                } catch (failure: Exception) {
                    target.failWrite(stream)
                    status.text = "Could not save. Try Submit again."
                    return@button
                }
                answers.edit().putBoolean("submitted", true).apply()
                drawPair()
            }
        }
    }

    override fun onStop() {
        generation++
        cover?.visibility = android.view.View.VISIBLE
        if (::video.isInitialized) video.stopPlayback()
        super.onStop()
    }
}
