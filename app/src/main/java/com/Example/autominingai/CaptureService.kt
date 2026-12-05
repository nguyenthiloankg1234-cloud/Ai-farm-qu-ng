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
import android.view.MotionEvent
import android.view.View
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
    private var projectionCallback: MediaProjection.Callback? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private var wm: WindowManager? = null
    private var panel: LinearLayout? = null
    private var collapsedBubble: TextView? = null
    private var panelParams: WindowManager.LayoutParams? = null
    private var status: TextView? = null
    private var editMode = false
    @Volatile private var scanning = false
    @Volatile private var busy = false
    private var widthPx = 0
    private var heightPx = 0
    private var scanCount = 0
    private val tapped = mutableSetOf<String>()
    private val absent = mutableMapOf<String, Int>()
    private val ocr by lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_START) {
            if (!Settings.canDrawOverlays(this)) {
                Toast.makeText(this, "Hãy cấp quyền cửa sổ nổi.", Toast.LENGTH_LONG).show()
                stopSelf()
                return START_NOT_STICKY
            }
            foreground()
            showPanel()
            beginProjection(intent)
        }
        return START_NOT_STICKY
    }

    private fun foreground() {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "Auto Mining AI", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val n = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL) else Notification.Builder(this)
        startForeground(
            41,
            n.setContentTitle("Auto Mining AI")
                .setContentText("Đang khởi tạo quét màn hình")
                .setSmallIcon(android.R.drawable.ic_menu_search)
                .build()
        )
    }

    private fun beginProjection(intent: Intent) {
        try {
            val code = intent.getIntExtra(EXTRA_CODE, Activity.RESULT_CANCELED)
            @Suppress("DEPRECATION")
            val data: Intent? = if (Build.VERSION.SDK_INT >= 33) {
                intent.getParcelableExtra(EXTRA_DATA, Intent::class.java)
            } else {
                intent.getParcelableExtra(EXTRA_DATA)
            }
            if (data == null || code != Activity.RESULT_OK) {
                setStatus("CHƯA CÓ DỮ LIỆU CHIA SẺ MÀN HÌNH")
                return
            }

            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            (getSystemService(WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealMetrics(dm)
            widthPx = dm.widthPixels
            heightPx = dm.heightPixels

            thread = HandlerThread("continuous-ocr").also { it.start() }
            handler = Handler(thread!!.looper)

            val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            projection = manager.getMediaProjection(code, data)
            val activeProjection = projection
            if (activeProjection == null) {
                setStatus("KHỞI TẠO CHIA SẺ MÀN HÌNH THẤT BẠI")
                return
            }

            // Android 14+ requires registering a callback before createVirtualDisplay().
            projectionCallback = object : MediaProjection.Callback() {
                override fun onStop() {
                    scanning = false
                    display?.release()
                    display = null
                    setStatus("CHIA SẺ MÀN HÌNH ĐÃ DỪNG")
                }
            }
            activeProjection.registerCallback(projectionCallback!!, handler)

            reader = ImageReader.newInstance(widthPx, heightPx, PixelFormat.RGBA_8888, 3)
            display = activeProjection.createVirtualDisplay(
                "MiningOCR",
                widthPx,
                heightPx,
                dm.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader!!.surface,
                null,
                handler
            )
            if (display != null) {
                setStatus("ĐÃ KẾT NỐI MÀN HÌNH • SẴN SÀNG")
            } else {
                setStatus("KHÔNG TẠO ĐƯỢC MÀN HÌNH ẢO")
            }
        } catch (e: SecurityException) {
            setStatus("LỖI QUYỀN MÀN HÌNH: ${e.message ?: "BỊ TỪ CHỐI"}")
        } catch (e: Exception) {
            setStatus("LỖI KHỞI TẠO: ${e.javaClass.simpleName}")
        }
    }

    private fun showPanel() {
        if (panel != null || collapsedBubble != null) return
        wm = getSystemService(WINDOW_SERVICE) as WindowManager

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(10, 8, 10, 8)
            setBackgroundColor(0xE8202020.toInt())
        }
        val heading = TextView(this).apply {
            text = "AUTO MINING AI • GIỮ ĐỂ DI CHUYỂN"
            textSize = 12f
            setTextColor(0xFFFFD54F.toInt())
            setPadding(8, 6, 8, 6)
        }
        installDragHandle(heading)

        status = TextView(this).apply {
            text = "ĐANG KHỞI TẠO..."
            textSize = 13f
            setTextColor(-1)
            setPadding(8, 4, 8, 4)
        }
        val start = Button(this).apply {
            text = "BẮT ĐẦU"
            setOnClickListener {
                startScan()
                if (scanning) text = "ĐANG QUÉT"
            }
        }
        val stop = Button(this).apply {
            text = "DỪNG QUÉT"
            setOnClickListener {
                stopScan()
                start.text = "BẮT ĐẦU"
            }
        }
        val move = Button(this).apply {
            text = "MỞ KHÓA VỊ TRÍ"
            setOnClickListener {
                editMode = !editMode
                text = if (editMode) "KHÓA VỊ TRÍ" else "MỞ KHÓA VỊ TRÍ"
                setStatus(
                    if (editMode) "ĐÃ MỞ KHÓA • KÉO DÒNG TIÊU ĐỀ ĐỂ DI CHUYỂN"
                    else "ĐÃ KHÓA VỊ TRÍ"
                )
            }
        }
        val collapse = Button(this).apply {
            text = "THU GỌN"
            setOnClickListener { collapsePanel() }
        }
        val close = Button(this).apply {
            text = "TẮT DỊCH VỤ"
            setOnClickListener { stopSelf() }
        }

        box.addView(heading)
        box.addView(status)
        box.addView(start)
        box.addView(stop)
        box.addView(move)
        box.addView(collapse)
        box.addView(close)

        val lp = panelParams ?: WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = 18
            y = 170
        }
        panelParams = lp
        try {
            wm?.addView(box, lp)
            panel = box
        } catch (e: Exception) {
            Toast.makeText(this, "Không thể hiện bảng điều khiển: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    // Chỉ kéo được bảng khi người dùng chủ động mở khóa vị trí.
    private fun installDragHandle(view: View) {
        var downX = 0f
        var downY = 0f
        var initialX = 0
        var initialY = 0
        var moved = false

        view.setOnTouchListener { _, event ->
            val lp = panelParams
            if (!editMode || lp == null) {
                return@setOnTouchListener false
            }

            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    initialX = lp.x
                    initialY = lp.y
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downX
                    val dy = event.rawY - downY
                    if (dx * dx + dy * dy > 64f) moved = true
                    // Với gravity END, kéo sang phải thì giá trị x phải giảm.
                    lp.x = (initialX - (event.rawX - downX).roundToInt()).coerceAtLeast(0)
                    lp.y = (initialY + (event.rawY - downY).roundToInt()).coerceAtLeast(0)
                    try {
                        val overlay = panel ?: collapsedBubble ?: view
                        wm?.updateViewLayout(overlay, lp)
                    } catch (_: Exception) {
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (view === collapsedBubble && !moved) expandPanel()
                    true
                }
                MotionEvent.ACTION_CANCEL -> true
                else -> true
            }
        }
    }

    private fun collapsePanel() {
        val current = panel ?: return
        val lp = panelParams ?: return
        try {
            wm?.removeView(current)
        } catch (_: Exception) {
        }
        panel = null

        val bubble = TextView(this).apply {
            text = "AI"
            textSize = 16f
            setTextColor(-1)
            setPadding(18, 14, 18, 14)
            setBackgroundColor(0xEE1565C0.toInt())
            gravity = Gravity.CENTER
            setOnClickListener { expandPanel() }
        }
        // Khi đang mở khóa, có thể kéo cả nút AI đến vị trí khác.
        installDragHandle(bubble)
        try {
            wm?.addView(bubble, lp)
            collapsedBubble = bubble
        } catch (e: Exception) {
            Toast.makeText(this, "Không thể thu gọn bảng: ${e.message}", Toast.LENGTH_SHORT).show()
            showPanel()
        }
    }

    private fun expandPanel() {
        val bubble = collapsedBubble ?: return
        val lp = panelParams ?: return
        try {
            wm?.removeView(bubble)
        } catch (_: Exception) {
        }
        collapsedBubble = null
        val expanded = panel
        if (expanded != null) return
        // showPanel tái sử dụng LayoutParams cũ; trạng thái quét không bị thay đổi.
        panelParams = lp
        showPanel()
    }

    private fun startScan() {
        if (projection == null || reader == null) {
            setStatus("LỖI: CHƯA KẾT NỐI CHIA SẺ MÀN HÌNH")
            return
        }
        if (MiningAccessibilityService.instance == null) {
            setStatus("CHƯA KẾT NỐI TRỢ NĂNG • HÃY TẮT/BẬT LẠI TRỢ NĂNG")
            return
        }
        if (scanning) {
            setStatus("ĐANG QUÉT...")
            return
        }
        scanning = true
        scanCount = 0
        setStatus("ĐANG QUÉT • CHỜ KHUNG HÌNH...")
        scheduleScan()
    }

    private fun scheduleScan() {
        handler?.post(object : Runnable {
            override fun run() {
                if (!scanning) return
                scanFrame()
                if (scanning) handler?.postDelayed(this, 550)
            }
        })
    }

    private fun stopScan() {
        scanning = false
        setStatus("ĐÃ DỪNG")
    }

    private fun scanFrame() {
        if (busy || !scanning) return
        val image = try {
            reader?.acquireLatestImage()
        } catch (e: Exception) {
            setStatus("LỖI ĐỌC KHUNG HÌNH: ${e.javaClass.simpleName}")
            null
        } ?: return

        busy = true
        val bitmap = toBitmap(image)
        image.close()
        if (bitmap == null) {
            busy = false
            setStatus("KHÔNG ĐỌC ĐƯỢC ẢNH MÀN HÌNH")
            return
        }

        try {
            ocr.process(InputImage.fromBitmap(bitmap, 0))
                .addOnSuccessListener { result ->
                    if (!scanning) return@addOnSuccessListener
                    scanCount++
                    val visible = mutableSetOf<String>()
                    var dispatched = 0
                    var recognized = 0

                    for (block in result.textBlocks) {
                        for (line in block.lines) {
                            val label = line.text.trim()
                            val rect = line.boundingBox ?: continue
                            if (!looksLikeLabel(label)) continue
                            recognized++

                            val x = rect.centerX().toFloat() * widthPx / bitmap.width
                            val y = rect.centerY().toFloat() * heightPx / bitmap.height
                            val key = "${label.uppercase(Locale.ROOT)}@${(x / widthPx * 100).roundToInt()}:${(y / heightPx * 100).roundToInt()}"
                            visible.add(key)

                            if (key !in tapped) {
                                val accepted = MiningAccessibilityService.instance?.tap(x, y) ?: false
                                if (accepted) {
                                    tapped.add(key)
                                    dispatched++
                                }
                            }
                        }
                    }

                    for (key in tapped.toList()) {
                        if (key !in visible) {
                            val count = (absent[key] ?: 0) + 1
                            absent[key] = count
                            if (count >= 3) {
                                tapped.remove(key)
                                absent.remove(key)
                            }
                        } else {
                            absent[key] = 0
                        }
                    }

                    setStatus("QUÉT #$scanCount • OCR $recognized TÊN • ĐÃ GỬI $dispatched CHẠM")
                }
                .addOnFailureListener { e ->
                    setStatus("OCR THẤT BẠI: ${e.localizedMessage ?: "THỬ LẠI"}")
                }
                .addOnCompleteListener {
                    bitmap.recycle()
                    busy = false
                }
        } catch (e: Exception) {
            bitmap.recycle()
            busy = false
            setStatus("LỖI OCR: ${e.javaClass.simpleName}")
        }
    }

    private fun setStatus(message: String) {
        status?.post { status?.text = message }
    }

    private fun looksLikeLabel(raw: String): Boolean {
        val value = raw.uppercase(Locale.ROOT)
            .replace(Regex("[^A-Z0-9 ]"), " ")
            .trim()
        if (value.length !in 2..32 || value.none { it in 'A'..'Z' }) return false
        val excluded = listOf(
            "MINED", "MINING", "ORE DEPOSIT", "MINE THE ORE", "FPS", "LOSS",
            "PING", "BETA", "INVENTORY", "BACK", "CLOSE", "SETTINGS", "STOP", "START"
        )
        return excluded.none { value.contains(it) }
    }

    private fun toBitmap(image: Image): Bitmap? = try {
        val plane = image.planes[0]
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        val paddedWidth = image.width + (rowStride - pixelStride * image.width) / pixelStride
        val padded = Bitmap.createBitmap(paddedWidth, image.height, Bitmap.Config.ARGB_8888)
        padded.copyPixelsFromBuffer(plane.buffer)
        val cropped = Bitmap.createBitmap(padded, 0, 0, image.width, image.height)
        padded.recycle()
        cropped
    } catch (_: Exception) {
        null
    }

    override fun onDestroy() {
        stopScan()
        try {
            panel?.let { wm?.removeView(it) }
        } catch (_: Exception) {
        }
        try {
            collapsedBubble?.let { wm?.removeView(it) }
        } catch (_: Exception) {
        }
        panel = null
        collapsedBubble = null
        panelParams = null
        display?.release()
        display = null
        reader?.close()
        reader = null
        try {
            projectionCallback?.let { projection?.unregisterCallback(it) }
            projection?.stop()
        } catch (_: Exception) {
        }
        projectionCallback = null
        projection = null
        thread?.quitSafely()
        thread = null
        ocr.close()
        super.onDestroy()
    }
}
