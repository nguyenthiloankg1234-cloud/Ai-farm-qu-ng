package com.example.autominingai

import android.app.*
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.*
import android.provider.Settings
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.Locale
import kotlin.math.roundToInt

class CaptureService : Service() {
    companion object {
        const val ACTION_START = "com.example.autominingai.START"
        const val EXTRA_CODE = "result_code"
        const val EXTRA_DATA = "result_data"
        private const val CHANNEL = "ore_scan"
    }
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private var wm: WindowManager? = null
    private var panel: LinearLayout? = null
    private var status: TextView? = null
    private var scanning = false
    private var busy = false
    private var widthPx = 0
    private var heightPx = 0
    private val tapped = mutableSetOf<String>()
    private val absent = mutableMapOf<String, Int>()
    private val ocr by lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }

    override fun onBind(intent: Intent?): IBinder? = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_START) {
            if (!Settings.canDrawOverlays(this)) { Toast.makeText(this, "Hãy cấp quyền cửa sổ nổi.", Toast.LENGTH_LONG).show(); stopSelf(); return START_NOT_STICKY }
            foreground()
            beginProjection(intent)
            showPanel()
        }
        return START_NOT_STICKY
    }
    private fun foreground() {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel(CHANNEL, "Auto Mining AI", NotificationManager.IMPORTANCE_LOW))
        val n = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL) else Notification.Builder(this)
        startForeground(41, n.setContentTitle("Auto Mining AI").setContentText("Đang sẵn sàng quét màn hình").setSmallIcon(android.R.drawable.ic_menu_search).build())
    }
    private fun beginProjection(i: Intent) {
        val code = i.getIntExtra(EXTRA_CODE, 0)
        @Suppress("DEPRECATION")
        val data: Intent? = if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(EXTRA_DATA, Intent::class.java) else i.getParcelableExtra(EXTRA_DATA)
        if (data == null) { stopSelf(); return }
        val dm = DisplayMetrics()
        @Suppress("DEPRECATION") (getSystemService(WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealMetrics(dm)
        widthPx = dm.widthPixels; heightPx = dm.heightPixels
        thread = HandlerThread("continuous-ocr").also { it.start() }; handler = Handler(thread!!.looper)
        projection = (getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager).getMediaProjection(code, data)
        reader = ImageReader.newInstance(widthPx, heightPx, PixelFormat.RGBA_8888, 2)
        display = projection?.createVirtualDisplay("MiningOCR", widthPx, heightPx, dm.densityDpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader?.surface, null, handler)
    }
    private fun showPanel() {
        if (panel != null) return
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(10, 8, 10, 8); setBackgroundColor(0xE8202020.toInt()) }
        status = TextView(this).apply { text = "SẴN SÀNG"; textSize = 13f; setTextColor(-1); setPadding(8, 4, 8, 4) }
        val start = Button(this).apply { text = "BẮT ĐẦU"; setOnClickListener { startScan(); text = "ĐANG QUÉT" } }
        val stop = Button(this).apply { text = "DỪNG"; setOnClickListener { stopScan(); start.text = "BẮT ĐẦU" } }
        val close = Button(this).apply { text = "ĐÓNG"; setOnClickListener { stopSelf() } }
        box.addView(status); box.addView(start); box.addView(stop); box.addView(close)
        val lp = WindowManager.LayoutParams(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT).apply { gravity = Gravity.TOP or Gravity.END; x = 18; y = 170 }
        wm?.addView(box, lp); panel = box
    }
    private fun startScan() { if (reader == null) { status?.text = "CHƯA CÓ QUYỀN MÀN HÌNH"; return }; scanning = true; status?.text = "ĐANG QUÉT..."; scheduleScan() }
    private fun scheduleScan() {
        handler?.post(object : Runnable { override fun run() { if (!scanning) return; scanFrame(); if (scanning) handler?.postDelayed(this, 550) } })
    }
    private fun stopScan() { scanning = false; status?.text = "ĐÃ DỪNG" }
    private fun scanFrame() {
        if (busy || !scanning) return
        val image = reader?.acquireLatestImage() ?: return
        busy = true
        val bmp = toBitmap(image); image.close()
        if (bmp == null) { busy = false; return }
        ocr.process(InputImage.fromBitmap(bmp, 0)).addOnSuccessListener { result ->
            if (!scanning) return@addOnSuccessListener
            val visible = mutableSetOf<String>(); var taps = 0
            for (block in result.textBlocks) for (line in block.lines) {
                val label = line.text.trim(); val rect = line.boundingBox ?: continue
                if (!looksLikeLabel(label)) continue
                val x = rect.centerX().toFloat() * widthPx / bmp.width
                val y = rect.centerY().toFloat() * heightPx / bmp.height
                val key = "${label.uppercase(Locale.ROOT)}@${(x / widthPx * 100).roundToInt()}:${(y / heightPx * 100).roundToInt()}"
                visible.add(key)
                if (key !in tapped) {
                    val a11y = MiningAccessibilityService.instance
                    if (a11y != null) { tapped.add(key); a11y.tap(x, y); taps++ }
                }
            }
            for (key in tapped.toList()) {
                if (key !in visible) { val n = (absent[key] ?: 0) + 1; absent[key] = n; if (n >= 3) { tapped.remove(key); absent.remove(key) } }
                else absent[key] = 0
            }
            status?.post { status?.text = "OCR ${visible.size} TÊN • CHẠM MỚI $taps" }
        }.addOnFailureListener { status?.post { status?.text = "OCR LỖI – THỬ LẠI" } }.addOnCompleteListener { bmp.recycle(); busy = false }
    }
    private fun looksLikeLabel(raw: String): Boolean {
        val s = raw.uppercase(Locale.ROOT).replace(Regex("[^A-Z0-9 ]"), " ").trim()
        if (s.length !in 2..32 || s.none { it in 'A'..'Z' }) return false
        val excluded = listOf("MINED", "MINING", "ORE DEPOSIT", "MINE THE ORE", "FPS", "LOSS", "PING", "BETA", "INVENTORY", "BACK", "CLOSE", "SETTINGS", "STOP", "START")
        return excluded.none { s.contains(it) }
    }
    private fun toBitmap(image: Image): Bitmap? = try {
        val plane = image.planes[0]; val pixel = plane.pixelStride; val row = plane.rowStride
        val padded = Bitmap.createBitmap(image.width + (row - pixel * image.width) / pixel, image.height, Bitmap.Config.ARGB_8888)
        padded.copyPixelsFromBuffer(plane.buffer)
        val crop = Bitmap.createBitmap(padded, 0, 0, image.width, image.height); padded.recycle(); crop
    } catch (_: Exception) { null }
    override fun onDestroy() {
        stopScan(); try { panel?.let { wm?.removeView(it) } } catch (_: Exception) {}
        display?.release(); reader?.close(); projection?.stop(); thread?.quitSafely(); ocr.close(); super.onDestroy()
    }
}
