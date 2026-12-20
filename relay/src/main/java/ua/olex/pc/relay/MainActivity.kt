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
import android.text.InputType
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.view.inputmethod.EditorInfo
import android.widget.LinearLayout
import android.widget.ScrollView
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
    private lateinit var endpoint: EditText

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (24 * resources.displayMetrics.density).toInt()
        status = TextView(this).apply { textSize = 18f; setPadding(0, 0, 0, pad / 2) }
        qr = ImageView(this).apply { adjustViewBounds = true; setBackgroundColor(Color.WHITE) }
        battery = Button(this).apply { text = "Let the relay run in the background"; setOnClickListener { askBattery() } }
        endpoint = EditText(this).apply {
            hint = "Router address and forwarded port, like 203.0.113.7:51234"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine()
            imeOptions = EditorInfo.IME_ACTION_DONE
            setText(Relay.public(this@MainActivity) ?: "")
        }
        val save = Button(this).apply {
            text = "Save the address from outside"
            setOnClickListener {
                val typed = endpoint.text.toString().trim()
                val ok = if (typed.isEmpty()) null else Endpoint.format(typed)
                if (typed.isNotEmpty() && ok == null) endpoint.error = "Type the router's address, a colon and the port"
                else { Relay.public(this@MainActivity, ok); endpoint.setText(ok ?: ""); refresh() }
            }
        }
        endpoint.setOnEditorActionListener { _, action, _ -> (action == EditorInfo.IME_ACTION_DONE).also { if (it) save.performClick() } }
        forget = Button(this).apply {
            text = "Forget the paired phone"
            setOnClickListener { Relay.pairing(this@MainActivity).forget(); refresh() }
        }
        // The QR code fills most of a small screen, so the page scrolls to reach the address and the buttons.
        setContentView(ScrollView(this).apply { addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(pad, pad * 2, pad, pad)
            addView(TextView(context).apply { text = "PC Relay"; textSize = 28f; setPadding(0, 0, 0, pad / 2) })
            addView(status)
            addView(qr, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            addView(endpoint, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            addView(save)
            addView(battery)
            addView(forget)
        }) })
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
        val lan = Networks.lan()
        val public = Relay.public(this)
        val tailscale = Networks.tailscale()
        val phone = pairing.phone()
        val lines = mutableListOf(
            if (lan != null) "At home at $lan" else "Not on the home Wi-Fi. Connect it, then come back here.",
            if (public != null) "From outside at $public" else "From outside: not set. Forward a port on the router to $lan:$PORT, then type the router's address and that port below.",
            if (phone != null) "Paired with $phone" else "Not paired yet",
        )
        if (phone != null) lines += pairing.target()?.let { "PC control at ${it.host}" }
            ?: "Open PC on home Wi-Fi with the PC awake to enable control."
        if (tailscale != null) lines += "Also on Tailscale at $tailscale"
        if (lan != null) {
            val code = RelayCode.format(Relay.name(), lan, PORT, public, tailscale, Tls.fingerprint(), pairing.open())
            qr.setImageBitmap(qrBitmap(code))
            qr.visibility = View.VISIBLE
            lines += "In PC at home, open Settings, Away from home, and scan this code."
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
