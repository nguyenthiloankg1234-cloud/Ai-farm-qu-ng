package com.example.autominingai

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import android.widget.Button
import android.widget.Toast
import java.util.concurrent.atomic.AtomicBoolean

class MiningService : Service() {
    private lateinit var wm: WindowManager
    private var overlay: Button? = null
    private var projection: MediaProjection? = null
    private var reader: ImageReader? = null
    private var display: VirtualDisplay? = null
    private var analyzer: ScreenAnalyzer? = null
    private var worker: Handler? = null
    private var running = false
    private var scanBusy = AtomicBoolean(false)
    private var lastTaps = mutableSetOf<String>()
    private var minedLast: Int? = null

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        val thread = HandlerThread("MiningAnalyzer").apply { start() }
        worker = Handler(thread.looper)
        analyzer = ScreenAnalyzer()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_START) {
            val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
            val data = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
                else @Suppress("DEPRECATION") intent.getParcelableExtra(EXTRA_RESULT_DATA)
            if (data == null) { stopSelf(); return START_NOT_STICKY }
            startForegroundCompat()
            val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            projection = manager.getMediaProjection(resultCode, data)
            startCapture()
            showOverlay()
        }
        return START_STICKY
    }

    private fun startForegroundCompat() {
        val channelId = "mining_ai"
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel(channelId, "Auto Mining AI", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
        val notification = if (Build.VERSION.SDK_INT >= 26)
            Notification.Builder(this, channelId).setContentTitle("Auto Mining AI đang sẵn sàng").setContentText("Nhấn nút nổi để bắt đầu hoặc dừng").setSmallIcon(android.R.drawable.ic_media_play).build()
        else @Suppress("DEPRECATION") Notification.Builder(this).setContentTitle("Auto Mining AI").setSmallIcon(android.R.drawable.ic_media_play).build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(7, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        else startForeground(7, notification)
    }

    private fun startCapture() {
        val metrics = resources.displayMetrics
        val width = metrics.widthPixels
        val height = metrics.heightPixels
        reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        display = projection?.createVirtualDisplay("MiningAI-Capture", width, height, metrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader?.surface, null, worker)
    }

    private fun showOverlay() {
        if (!Settings.canDrawOverlays(this) || overlay != null) return
        val button = Button(this).apply {
            text = "START"; textSize = 13f; alpha = 0.92f
            setOnClickListener { if (running) stopMining() else startMining() }
            setOnLongClickListener { stopMining(); true }
        }
        val params = WindowManager.LayoutParams(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT).apply { gravity = Gravity.TOP or Gravity.END; x = 18; y = 240 }
        overlay = button
        wm.addView(button, params)
    }

    private fun startMining() {
        if (MiningAccessibilityService.instance == null) {
            Toast.makeText(this, "Hãy bật Trợ năng Auto Mining AI trước", Toast.LENGTH_LONG).show(); return
        }
        running = true; lastTaps.clear(); minedLast = null
        overlay?.text = "STOP"
        Toast.makeText(this, "Đang quét. Hãy để giao diện đào quặng hiện rõ.", Toast.LENGTH_SHORT).show()
        scanLoop()
    }

    private fun stopMining() {
        running = false; overlay?.text = "START"; scanBusy.set(false)
    }

    private fun scanLoop() {
        if (!running) return
        worker?.postDelayed({
            if (!running) return@postDelayed
            val image = reader?.acquireLatestImage()
            if (image == null) { scanLoop(); return@postDelayed }
            try {
                val plane = image.planes[0]
                val buffer = plane.buffer
                val pixelStride = plane.pixelStride
                val rowStride = plane.rowStride
                val rowPadding = rowStride - pixelStride * image.width
                val padded = Bitmap.createBitmap(image.width + rowPadding / pixelStride, image.height, Bitmap.Config.ARGB_8888)
                padded.copyPixelsFromBuffer(buffer)
                val bitmap = Bitmap.createBitmap(padded, 0, 0, image.width, image.height)
                padded.recycle(); image.close()
                if (scanBusy.compareAndSet(false, true)) {
                    analyzer?.analyze(bitmap, { result ->
                        bitmap.recycle(); scanBusy.set(false)
                        handleScan(result)
                    }, {
                        bitmap.recycle(); scanBusy.set(false)
                    })
                } else bitmap.recycle()
            } catch (_: Exception) { image.close() }
            scanLoop()
        }, 900)
    }

    private fun handleScan(result: ScreenAnalyzer.ScanResult) {
        if (!running) return
        val service = MiningAccessibilityService.instance ?: return
        if (result.mined != null && result.total != null) {
            if (result.mined >= result.total) {
                stopMining(); Toast.makeText(this, "Đã đọc bộ đếm hoàn thành ${result.mined}/${result.total}", Toast.LENGTH_SHORT).show(); return
            }
            if (minedLast != null && result.mined > minedLast!!) lastTaps.clear()
            minedLast = result.mined
        }
        // OCR labels are only provisional targets. Avoid repeated taps at the same location.
        val candidate = result.labels.firstOrNull { label ->
            val b = label.bounds
            val key = "${b.centerX() / 24}:${b.centerY() / 24}"
            val onScreen = b.centerX() > 0 && b.centerY() > 0
            onScreen && !lastTaps.contains(key) && label.text.length >= 2
        }
        if (candidate != null) {
            val b = candidate.bounds
            val key = "${b.centerX() / 24}:${b.centerY() / 24}"
            lastTaps.add(key)
            service.tap(b.centerX().toFloat(), b.centerY().toFloat())
        }
    }

    override fun onDestroy() {
        stopMining()
        try { overlay?.let { wm.removeView(it) } } catch (_: Exception) {}
        overlay = null
        display?.release(); reader?.close(); projection?.stop(); analyzer?.close()
        super.onDestroy()
    }
    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_START = "com.example.autominingai.START"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
    }
}
