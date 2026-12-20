package ua.olex.pc.relay

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter

/**
 * The relay's one screen: whether it can serve, and while it is open, the QR code PC scans to pair. Pairing is
 * open only while this screen is in front.
 */
class MainActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var qr: ImageView
    private lateinit var battery: Button
    private lateinit var forget: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (24 * resources.displayMetrics.density).toInt()
        status = TextView(this).apply { textSize = 18f; setPadding(0, 0, 0, pad / 2) }
        qr = ImageView(this).apply { adjustViewBounds = true; setBackgroundColor(Color.WHITE) }
        battery = Button(this).apply { text = "Let the relay run in the background"; setOnClickListener { askBattery() } }
        forget = Button(this).apply {
            text = "Forget the paired phone"
            setOnClickListener { Relay.pairing(this@MainActivity).forget(); refresh() }
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(pad, pad * 2, pad, pad)
            addView(TextView(context).apply { text = "PC Relay"; textSize = 28f; setPadding(0, 0, 0, pad / 2) })
            addView(status)
            addView(qr, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            addView(battery)
            addView(forget)
        })
        RelayService.start(this)
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    override fun onPause() {
        Relay.pairing(this).close()
        super.onPause()
    }

    private fun refresh() {
        val pairing = Relay.pairing(this)
        val tailscale = Networks.tailscale()
        val phone = pairing.phone()
        val lines = mutableListOf(
            if (tailscale != null) "On Tailscale at $tailscale" else "Tailscale is off. Turn it on, then come back here.",
            if (phone != null) "Paired with $phone" else "Not paired yet",
        )
        if (tailscale != null) {
            val code = RelayCode.format(Relay.name(), tailscale, PORT, Tls.fingerprint(), pairing.open())
            qr.setImageBitmap(qrBitmap(code))
            qr.visibility = View.VISIBLE
            lines += "In PC, open Settings, Relay, and scan this code."
        } else {
            pairing.close()
            qr.visibility = View.GONE
        }
        status.text = lines.joinToString("\n")
        battery.visibility = if (ignoresBattery()) View.GONE else View.VISIBLE
        forget.visibility = if (phone != null) View.VISIBLE else View.GONE
    }

    private fun ignoresBattery() = getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)

    @SuppressLint("BatteryLife")
    private fun askBattery() {
        startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
    }

    private fun qrBitmap(text: String): Bitmap {
        val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.MARGIN to 4))
        val scale = 8
        val bmp = Bitmap.createBitmap(m.width * scale, m.height * scale, Bitmap.Config.RGB_565)
        for (y in 0 until m.height) for (x in 0 until m.width) {
            val c = if (m.get(x, y)) Color.BLACK else Color.WHITE
            for (dy in 0 until scale) for (dx in 0 until scale) bmp.setPixel(x * scale + dx, y * scale + dy, c)
        }
        return bmp
    }
}
