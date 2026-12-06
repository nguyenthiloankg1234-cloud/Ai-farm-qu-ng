package com.example.autominingai

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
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
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.text.Normalizer
import java.util.ArrayDeque
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class CaptureService : Service() {
    companion object {
        const val ACTION_START = "com.example.autominingai.START"
        const val EXTRA_CODE = "result_code"
        const val EXTRA_DATA = "result_data"
        private const val CHANNEL = "ore_scan"
        private const val SCAN_INTERVAL_MS = 500L
        private const val ORE_TAP_COOLDOWN_MS = 900L
        private const val MINIGAME_WAIT_MS = 5_000L
        private const val OCR_SCALE = 1.5f
    }

    private enum class ScanPhase { FIND_RESOURCES_BUTTON, WAIT_FOR_MINIGAME, SCAN_ORES }

    private data class OcrLine(val text: String, val bounds: Rect)
    private data class OreCandidate(val label: String, val key: String, val x: Float, val y: Float, val top: Int, val left: Int)

    private var projection: MediaProjection? = null
    private var projectionCallback: MediaProjection.Callback? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private var scanRunnable: Runnable? = null
    private var wm: WindowManager? = null
    private var panel: LinearLayout? = null
    private var collapsedBubble: TextView? = null
    private var panelParams: WindowManager.LayoutParams? = null
    private var status: TextView? = null
    private var lastStatusMessage = "ĐANG KHỞI TẠO..."
    private var startButton: Button? = null
    private var moveButton: Button? = null
    private var editMode = false

    @Volatile private var scanning = false
    @Volatile private var busy = false
    @Volatile private var phase = ScanPhase.FIND_RESOURCES_BUTTON

    private var widthPx = 0
    private var heightPx = 0
    private var scanCount = 0
    private var phaseStartedAt = 0L
    private var lastOreTapAt = 0L
    private var emptyOreFrames = 0
    private var resourceButtonFrames = 0
    private val tapped = mutableSetOf<String>()
    private val absent = mutableMapOf<String, Int>()
    private val candidateStreaks = mutableMapOf<String, Int>()
    private val ocrDelegate = lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }
    private val ocr: TextRecognizer by ocrDelegate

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
        @Suppress("DEPRECATION")
        val notification = if (Build.VERSION.SDK_INT >= 26) {
            Notification.Builder(this, CHANNEL)
        } else {
            Notification.Builder(this)
        }
        startForeground(
            41,
            notification.setContentTitle("Auto Mining AI")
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
            if (widthPx <= 0 || heightPx <= 0) {
                setStatus("KHÔNG ĐỌC ĐƯỢC KÍCH THƯỚC MÀN HÌNH")
                return
            }

            thread?.quitSafely()
            thread = HandlerThread("auto-mining-scan").also { it.start() }
            handler = Handler(thread!!.looper)

            val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            projection = manager.getMediaProjection(code, data)
            val activeProjection = projection
            if (activeProjection == null) {
                setStatus("KHỞI TẠO CHIA SẺ MÀN HÌNH THẤT BẠI")
                return
            }

            projectionCallback = object : MediaProjection.Callback() {
                override fun onStop() {
                    scanning = false
                    scanRunnable?.let { handler?.removeCallbacks(it) }
                    scanRunnable = null
                    display?.release()
                    display = null
                    reader?.close()
                    reader = null
                    projection = null
                    startButton?.post { startButton?.text = "BẮT ĐẦU" }
                    setStatus("CHIA SẺ MÀN HÌNH ĐÃ DỪNG • HÃY CẤP QUYỀN QUÉT LẠI")
                }
            }
            activeProjection.registerCallback(projectionCallback!!, handler)
            reader = ImageReader.newInstance(widthPx, heightPx, PixelFormat.RGBA_8888, 3)
            display = activeProjection.createVirtualDisplay(
                "AutoMiningScreen",
                widthPx,
                heightPx,
                dm.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader!!.surface,
                null,
                handler
            )
            setStatus(if (display != null) "ĐÃ KẾT NỐI MÀN HÌNH • SẴN SÀNG" else "KHÔNG TẠO ĐƯỢC MÀN HÌNH ẢO")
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
            setPadding(dp(5), dp(4), dp(5), dp(4))
            setBackgroundColor(0xE8202020.toInt())
        }
        val heading = TextView(this).apply {
            text = "AUTO MINING AI • GIỮ ĐỂ DI CHUYỂN"
            textSize = 11f
            setTextColor(0xFFFFD54F.toInt())
            setPadding(dp(5), dp(3), dp(5), dp(3))
        }
        installDragHandle(heading)

        status = TextView(this).apply {
            text = lastStatusMessage
            textSize = 11f
            setTextColor(-1)
            setPadding(dp(5), dp(2), dp(5), dp(2))
        }
        startButton = compactButton(if (scanning) "ĐANG QUÉT" else "BẮT ĐẦU") { startScan() }
        val stop = compactButton("DỪNG QUÉT") {
            stopScan()
            startButton?.text = "BẮT ĐẦU"
        }
        val move = compactButton("MỞ KHÓA VỊ TRÍ") {
            editMode = !editMode
            moveButton?.text = if (editMode) "KHÓA VỊ TRÍ" else "MỞ KHÓA VỊ TRÍ"
            setStatus(
                if (editMode) "ĐÃ MỞ KHÓA • KÉO DÒNG TIÊU ĐỀ ĐỂ DI CHUYỂN"
                else "ĐÃ KHÓA VỊ TRÍ"
            )
        }
        moveButton = move
        moveButton?.text = if (editMode) "KHÓA VỊ TRÍ" else "MỞ KHÓA VỊ TRÍ"
        val collapse = compactButton("THU GỌN") { collapsePanel() }
        val close = compactButton("TẮT DỊCH VỤ") { stopSelf() }

        box.addView(heading)
        box.addView(status)
        box.addView(startButton)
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
            x = 12
            y = 90
        }
        panelParams = lp
        try {
            wm?.addView(box, lp)
            panel = box
        } catch (e: Exception) {
            Toast.makeText(this, "Không thể hiện bảng điều khiển: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()

    private fun compactButton(label: String, action: () -> Unit): Button = Button(this).apply {
        text = label
        textSize = 11f
        minimumHeight = dp(34)
        setPadding(dp(5), 0, dp(5), 0)
        setOnClickListener { action() }
    }

    private fun installDragHandle(view: View) {
        var downX = 0f
        var downY = 0f
        var initialX = 0
        var initialY = 0
        view.setOnTouchListener { _, event ->
            val lp = panelParams
            if (!editMode || lp == null) return@setOnTouchListener false
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    initialX = lp.x
                    initialY = lp.y
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downX
                    val dy = event.rawY - downY
                    lp.x = (initialX - dx.roundToInt()).coerceAtLeast(0)
                    lp.y = (initialY + dy.roundToInt()).coerceAtLeast(0)
                    try {
                        wm?.updateViewLayout(panel ?: collapsedBubble ?: view, lp)
                    } catch (_: Exception) {
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> true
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
        if (panel != null) return
        panelParams = lp
        showPanel()
    }

    private fun startScan() {
        if (projection == null || reader == null) {
            setStatus("LỖI: CHƯA KẾT NỐI CHIA SẺ MÀN HÌNH")
            return
        }
        if (MiningAccessibilityService.instance == null) {
            setStatus("CHƯA KẾT NỐI TRỢ NĂNG • HÃY BẬT TRỢ NĂNG")
            return
        }
        if (scanning) {
            setStatus("ĐANG QUÉT...")
            return
        }

        scanning = true
        busy = false
        scanCount = 0
        phase = ScanPhase.FIND_RESOURCES_BUTTON
        phaseStartedAt = 0L
        lastOreTapAt = 0L
        emptyOreFrames = 0
        resourceButtonFrames = 0
        tapped.clear()
        absent.clear()
        candidateStreaks.clear()
        startButton?.text = "ĐANG QUÉT"
        setStatus("ĐANG TÌM NÚT MINE RESOURCES...")
        scheduleScan()
    }

    private fun scheduleScan() {
        val scanHandler = handler ?: return
        scanRunnable?.let { scanHandler.removeCallbacks(it) }
        val runnable = object : Runnable {
            override fun run() {
                if (!scanning) return
                scanFrame()
                if (scanning) scanHandler.postDelayed(this, SCAN_INTERVAL_MS)
            }
        }
        scanRunnable = runnable
        scanHandler.post(runnable)
    }

    private fun stopScan() {
        scanning = false
        scanRunnable?.let { handler?.removeCallbacks(it) }
        scanRunnable = null
        busy = false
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

        val enhancedBitmap = enhanceForOcr(bitmap)
        val imageForOcr = enhancedBitmap ?: bitmap
        try {
            ocr.process(InputImage.fromBitmap(imageForOcr, 0))
                .addOnSuccessListener { result ->
                    if (!scanning) return@addOnSuccessListener
                    scanCount++
                    val lines = result.textBlocks.flatMap { block ->
                        block.lines.mapNotNull { line ->
                            val rect = line.boundingBox ?: return@mapNotNull null
                            OcrLine(
                                line.text.trim(),
                                Rect(
                                    (rect.left / OCR_SCALE).roundToInt(),
                                    (rect.top / OCR_SCALE).roundToInt(),
                                    (rect.right / OCR_SCALE).roundToInt(),
                                    (rect.bottom / OCR_SCALE).roundToInt()
                                )
                            )
                        }
                    }
                    handleRecognizedFrame(bitmap, lines)
                }
                .addOnFailureListener { e ->
                    if (scanning) setStatus("OCR THẤT BẠI: ${e.localizedMessage ?: "ĐANG THỬ LẠI"}")
                }
                .addOnCompleteListener {
                    if (enhancedBitmap != null) enhancedBitmap.recycle()
                    bitmap.recycle()
                    busy = false
                }
        } catch (e: Exception) {
            if (enhancedBitmap != null) enhancedBitmap.recycle()
            bitmap.recycle()
            busy = false
            setStatus("LỖI OCR: ${e.javaClass.simpleName}")
        }
    }

    private fun handleRecognizedFrame(bitmap: Bitmap, lines: List<OcrLine>) {
        val now = System.currentTimeMillis()
        val resourcesButton = findResourcesButton(bitmap, lines)
        val hasCounter = hasMiningCounter(lines, bitmap.width, bitmap.height)

        when (phase) {
            ScanPhase.FIND_RESOURCES_BUTTON -> {
                if (hasCounter) {
                    phase = ScanPhase.SCAN_ORES
                    tapped.clear()
                    absent.clear()
                    candidateStreaks.clear()
                    setStatus("ĐÃ VÀO MÀN HÌNH QUẶNG • BẮT ĐẦU QUÉT")
                    scanOreLabels(bitmap, lines)
                    return
                }

                if (resourcesButton != null) {
                    val accepted = MiningAccessibilityService.instance?.tap(resourcesButton.first, resourcesButton.second) ?: false
                    if (accepted) {
                        phase = ScanPhase.WAIT_FOR_MINIGAME
                        phaseStartedAt = now
                        setStatus("ĐÃ BẤM MŨI TÊN • ĐỢI 5 GIÂY VÀ XÁC NHẬN MENU ĐÀO")
                    } else {
                        setStatus("TÌM THẤY NÚT MINE RESOURCES NHƯNG CHƯA GỬI ĐƯỢC CHẠM")
                    }
                } else {
                    setStatus("ĐANG TÌM NÚT MINE RESOURCES Ở GÓC DƯỚI BÊN PHẢI...")
                }
            }

            ScanPhase.WAIT_FOR_MINIGAME -> {
                val elapsed = now - phaseStartedAt
                if (elapsed < MINIGAME_WAIT_MS) {
                    val remaining = ((MINIGAME_WAIT_MS - elapsed + 999L) / 1_000L).coerceAtLeast(1L)
                    setStatus("ĐANG CHỜ NHÂN VẬT HOÀN TẤT ĐỘNG TÁC • CÒN ${remaining}S")
                    return
                }

                // Five seconds alone is not permission to tap. The mining screen
                // must also be positively identified; otherwise keep waiting safely.
                if (hasCounter) {
                    phase = ScanPhase.SCAN_ORES
                    tapped.clear()
                    absent.clear()
                    candidateStreaks.clear()
                    setStatus("ĐÃ XÁC NHẬN MENU ĐÀO • BẮT ĐẦU QUÉT QUẶNG")
                    scanOreLabels(bitmap, lines)
                } else {
                    setStatus("ĐÃ CHỜ 5 GIÂY • CHƯA XÁC NHẬN MENU ĐÀO, CHƯA CHẠM")
                }
            }

            ScanPhase.SCAN_ORES -> {
                // CRITICAL SAFETY GATE:
                // Only mine while the dedicated "MINED x OF y" counter is visible.
                // When the minigame closes, chat messages/usernames can be read by OCR.
                // Never interpret arbitrary screen text as an ore or send taps without this counter.
                if (!hasCounter) {
                    if (resourcesButton != null) {
                        resourceButtonFrames++
                        if (resourceButtonFrames >= 2) {
                            phase = ScanPhase.FIND_RESOURCES_BUTTON
                            tapped.clear()
                            absent.clear()
                            candidateStreaks.clear()
                            resourceButtonFrames = 0
                            setStatus("MENU ĐÀO ĐÃ ĐÓNG • ĐANG TÌM LẠI NÚT MŨI TÊN")
                        } else {
                            setStatus("MENU ĐÀO ĐANG ĐÓNG • TẠM KHÓA CHẠM")
                        }
                    } else {
                        resourceButtonFrames = 0
                        setStatus("KHÔNG XÁC NHẬN ĐƯỢC MENU ĐÀO • TẠM KHÓA CHẠM ĐỂ TRÁNH CHAT")
                    }
                    return
                }

                // The counter is present: this is still the mining minigame.
                resourceButtonFrames = 0
                val candidates = findOreCandidates(bitmap, lines)
                scanOreLabels(bitmap, lines, candidates)
            }
        }
    }

    private fun findResourcesButton(bitmap: Bitmap, lines: List<OcrLine>): Pair<Float, Float>? {
        val imageWidth = bitmap.width
        val imageHeight = bitmap.height
        val lowerRight = lines.filter { line ->
            val r = line.bounds
            r.centerX() >= imageWidth * 0.52f && r.centerY() >= imageHeight * 0.72f
        }

        // Require BOTH the exact game caption and the nearby downward arrow.
        // Do not estimate a touch point from text alone: a missed arrow must mean no tap.
        val directCaption = lowerRight.firstOrNull { line ->
            normalizeText(line.text).replace(" ", "").contains("MINERESOURCES")
        }

        val captionBounds: Rect = (if (directCaption != null) {
            Rect(directCaption.bounds)
        } else {
            val mine = lowerRight.firstOrNull { line ->
                val text = normalizeText(line.text)
                text == "MINE" || text.startsWith("MINE ")
            }
            val resources = lowerRight.firstOrNull { line ->
                normalizeText(line.text).contains("RESOURCES")
            }
            if (mine == null || resources == null ||
                kotlin.math.abs(mine.bounds.centerY() - resources.bounds.centerY()) > imageHeight * 0.06f
            ) {
                null
            } else {
                Rect(
                    min(mine.bounds.left, resources.bounds.left),
                    min(mine.bounds.top, resources.bounds.top),
                    max(mine.bounds.right, resources.bounds.right),
                    max(mine.bounds.bottom, resources.bounds.bottom)
                )
            }
        }) ?: return null

        val arrow = findDownArrowInCorner(bitmap) ?: return null
        val horizontalGap = arrow.first - captionBounds.right
        val sameRow = kotlin.math.abs(arrow.second - captionBounds.centerY()) < imageHeight * 0.08f
        if (horizontalGap <= 0f || horizontalGap > imageWidth * 0.16f || !sameRow) return null

        return screenPoint(arrow.first, arrow.second, imageWidth, imageHeight)
    }

    private fun findDownArrowInCorner(bitmap: Bitmap): Pair<Float, Float>? {
        val width = bitmap.width
        val height = bitmap.height
        val left = (width * 0.82f).toInt().coerceIn(0, width - 1)
        val top = (height * 0.80f).toInt().coerceIn(0, height - 1)
        val right = (width * 0.99f).toInt().coerceIn(left + 1, width)
        val bottom = (height * 0.99f).toInt().coerceIn(top + 1, height)
        val roiWidth = right - left
        val roiHeight = bottom - top
        val visited = BooleanArray(roiWidth * roiHeight)
        val queue = ArrayDeque<Int>()
        var best: Pair<Float, Float>? = null
        var bestScore = 0f

        fun isBrightWhite(x: Int, y: Int): Boolean {
            val pixel = bitmap.getPixel(x, y)
            val red = (pixel shr 16) and 0xFF
            val green = (pixel shr 8) and 0xFF
            val blue = pixel and 0xFF
            return red >= 185 && green >= 185 && blue >= 185 &&
                kotlin.math.abs(red - green) < 45 && kotlin.math.abs(green - blue) < 45
        }

        for (localY in 0 until roiHeight) {
            for (localX in 0 until roiWidth) {
                val startIndex = localY * roiWidth + localX
                if (visited[startIndex]) continue
                val startX = left + localX
                val startY = top + localY
                if (!isBrightWhite(startX, startY)) {
                    visited[startIndex] = true
                    continue
                }

                queue.clear()
                queue.add(startIndex)
                visited[startIndex] = true
                var minX = localX
                var maxX = localX
                var minY = localY
                var maxY = localY
                var area = 0
                val rowCounts = IntArray(roiHeight)

                while (queue.isNotEmpty()) {
                    val index = queue.removeFirst()
                    val x = index % roiWidth
                    val y = index / roiWidth
                    area++
                    minX = min(minX, x)
                    maxX = max(maxX, x)
                    minY = min(minY, y)
                    maxY = max(maxY, y)
                    if (y < rowCounts.size) rowCounts[y]++

                    for (dy in -1..1) for (dx in -1..1) {
                        if (dx == 0 && dy == 0) continue
                        val nx = x + dx
                        val ny = y + dy
                        if (nx !in 0 until roiWidth || ny !in 0 until roiHeight) continue
                        val nextIndex = ny * roiWidth + nx
                        if (visited[nextIndex]) continue
                        visited[nextIndex] = true
                        if (isBrightWhite(left + nx, top + ny)) queue.add(nextIndex)
                    }
                }

                val componentWidth = maxX - minX + 1
                val componentHeight = maxY - minY + 1
                val centerX = left + (minX + maxX) / 2f
                val centerY = top + (minY + maxY) / 2f
                val minComponentWidth = max(9, (width * 0.009f).toInt())
                val minComponentHeight = max(6, (height * 0.012f).toInt())
                val maxComponentWidth = (width * 0.07f).toInt()
                val maxComponentHeight = (height * 0.08f).toInt()

                if (componentWidth !in minComponentWidth..maxComponentWidth) continue
                if (componentHeight !in minComponentHeight..maxComponentHeight) continue
                if (centerX < width * 0.84f || centerY < height * 0.82f) continue
                val boxArea = componentWidth * componentHeight
                val density = area.toFloat() / boxArea.coerceAtLeast(1)
                if (area < max(35, (width * height * 0.00012f).toInt())) continue
                if (density !in 0.25f..0.90f) continue

                val topRows = (minY..minY + componentHeight / 3).sumOf { row ->
                    if (row < rowCounts.size) rowCounts[row] else 0
                }
                val bottomStart = maxY - componentHeight / 3
                val bottomRows = (bottomStart..maxY).sumOf { row ->
                    if (row < rowCounts.size) rowCounts[row] else 0
                }
                // A downward-pointing triangle is wide at the top and narrows toward its tip.
                if (topRows < bottomRows * 1.35f) continue

                val score = area.toFloat() * density
                if (score > bestScore) {
                    bestScore = score
                    best = Pair(centerX, centerY)
                }
            }
        }
        return best
    }

    private fun hasMiningCounter(lines: List<OcrLine>, imageWidth: Int, imageHeight: Int): Boolean {
        // The counter is a fixed HUD element at the lower-left of the ore minigame.
        // Requiring its text AND location prevents unrelated chat text from opening the tap gate.
        return lines.any { line ->
            val label = normalizeText(line.text).replace(" ", "")
            val hasCounterText = label.startsWith("MINED") &&
                Regex("MINED\\d+OF\\d+").containsMatchIn(label)
            hasCounterText &&
                line.bounds.centerX() in (imageWidth * 0.22f).toInt()..(imageWidth * 0.62f).toInt() &&
                line.bounds.centerY() in (imageHeight * 0.58f).toInt()..(imageHeight * 0.92f).toInt()
        }
    }

    private fun scanOreLabels(
        bitmap: Bitmap,
        lines: List<OcrLine>,
        knownCandidates: List<OreCandidate>? = null
    ) {
        val candidates = knownCandidates ?: findOreCandidates(bitmap, lines)
        val visible = candidates.map { it.key }.toSet()

        for (key in candidateStreaks.keys.toList()) {
            if (key !in visible) candidateStreaks.remove(key)
        }
        for (candidate in candidates) {
            candidateStreaks[candidate.key] = (candidateStreaks[candidate.key] ?: 0) + 1
        }

        for (key in tapped.toList()) {
            if (key !in visible) {
                val count = (absent[key] ?: 0) + 1
                absent[key] = count
                if (count >= 2) {
                    tapped.remove(key)
                    absent.remove(key)
                }
            } else {
                absent[key] = 0
            }
        }

        val now = System.currentTimeMillis()
        val next = candidates.firstOrNull {
            it.key !in tapped && (candidateStreaks[it.key] ?: 0) >= 2
        }
        var sent = 0
        if (next != null && now - lastOreTapAt >= ORE_TAP_COOLDOWN_MS) {
            val accepted = MiningAccessibilityService.instance?.tap(next.x, next.y) ?: false
            if (accepted) {
                tapped.add(next.key)
                absent[next.key] = 0
                lastOreTapAt = now
                sent = 1
            }
        }

        if (candidates.isEmpty()) {
            emptyOreFrames++
            setStatus("ĐANG QUÉT QUẶNG • CHƯA THẤY NHÃN QUẶNG TRONG VÙNG ĐÀO")
        } else {
            emptyOreFrames = 0
            val waiting = candidates.count { it.key in tapped }
            setStatus("QUÉT #$scanCount • THẤY ${candidates.size} NHÃN • ĐÃ CHẠM $waiting • LƯỢT NÀY $sent CHẠM")
        }
    }

    private fun findOreCandidates(bitmap: Bitmap, lines: List<OcrLine>): List<OreCandidate> {
        val w = bitmap.width.toFloat()
        val h = bitmap.height.toFloat()
        val output = mutableListOf<OreCandidate>()
        val unique = mutableSetOf<String>()

        for (line in lines) {
            val rect = line.bounds
            val label = normalizeText(line.text)
            if (!isOreLabel(label)) continue

            // The ore labels in the minigame sit over the central rock field.
            // Ignore the left-side control panel, top chat/feed, and lower HUD strips.
            if (rect.centerX() < w * 0.28f || rect.centerX() > w * 0.88f) continue
            if (rect.centerY() < h * 0.22f || rect.centerY() > h * 0.83f) continue
            if (rect.height() < h * 0.008f || rect.height() > h * 0.075f) continue
            if (rect.width() > w * 0.26f) continue

            // Ore labels have a small colored ore marker immediately above them.
            // Chat names and ordinary UI text do not; require that visual cue as a second check.
            if (!hasOreMarkerAbove(bitmap, rect)) continue

            val xRatio = rect.centerX().toFloat() / w
            val yRatio = rect.centerY().toFloat() / h
            // Track the screen location rather than the spelling so OCR variations do not cause duplicate taps.
            val key = "${(xRatio * 100).roundToInt()}:${(yRatio * 100).roundToInt()}"
            if (!unique.add(key)) continue

            val point = screenPoint(rect.centerX().toFloat(), rect.centerY().toFloat(), bitmap.width, bitmap.height)
            output.add(
                OreCandidate(
                    label = label,
                    key = key,
                    x = point.first,
                    y = point.second,
                    top = rect.top,
                    left = rect.left
                )
            )
        }
        return output.sortedWith(compareBy<OreCandidate> { it.top }.thenBy { it.left })
    }

    private fun hasOreMarkerAbove(bitmap: Bitmap, label: Rect): Boolean {
        val imageWidth = bitmap.width
        val halfWidth = max(6, (label.width() * 0.35f).roundToInt())
        val markerLeft = (label.centerX() - halfWidth).coerceAtLeast(0)
        val markerRight = (label.centerX() + halfWidth).coerceAtMost(imageWidth - 1)
        val markerBottom = (label.top - 2).coerceAtLeast(0)
        val markerTop = (label.top - max(18, (label.height() * 2.1f).roundToInt())).coerceAtLeast(0)
        if (markerBottom <= markerTop || markerRight <= markerLeft) return false

        var coloredPixels = 0
        val patchArea = (markerRight - markerLeft + 1) * (markerBottom - markerTop + 1)
        val requiredPixels = max(3, (patchArea * 0.006f).roundToInt())

        for (y in markerTop..markerBottom) {
            for (x in markerLeft..markerRight) {
                val pixel = bitmap.getPixel(x, y)
                val red = (pixel shr 16) and 0xFF
                val green = (pixel shr 8) and 0xFF
                val blue = pixel and 0xFF
                val maxChannel = max(red, max(green, blue))
                val minChannel = min(red, min(green, blue))
                val saturation = if (maxChannel == 0) 0f else (maxChannel - minChannel).toFloat() / maxChannel

                // Accept different ore colors while rejecting white/gray chat lettering.
                if (maxChannel >= 105 && saturation >= 0.22f) {
                    coloredPixels++
                    if (coloredPixels >= requiredPixels) return true
                }
            }
        }
        return false
    }

    private fun isOreLabel(normalized: String): Boolean {
        if (normalized.length !in 2..32) return false
        if (normalized.count { it in 'A'..'Z' } < 2) return false
        val plain = Normalizer.normalize(normalized, Normalizer.Form.NFD)
            .replace(Regex("\\p{Mn}+"), "")
            .replace("Đ", "D")
            .replace("đ", "D")
            .trim()

        val fixedUi = setOf(
            "MINING", "ORE", "ORE DEPOSIT", "DEPOSIT", "MINED", "FPS", "PING", "BETA",
            "LOSS", "LEFT", "BACK", "CLOSE", "SETTINGS", "START", "STOP", "INVENTORY",
            "MINE", "MINE RESOURCES", "MINE EXTRACTION ZONE", "MINE 4 DEPOSIT", "RESOURCES",
            "BAT DAU", "DUNG QUET", "MO KHOA VI TRI", "THU GON", "TAT DICH VU",
            "CHIA SE MAN HINH DA DUNG", "AUTO MINING AI", "MINING ZONE", "DA DUNG",
            "QUET", "DANG QUET", "THAY", "NHAN", "CHAM"
        )
        if (plain in fixedUi) return false
        if (plain.contains("MINE THE ORE BY HITTING IT")) return false
        if (plain.contains("MINE RESOURCES")) return false
        if (plain.contains("MINED")) return false
        if (plain.contains("ORE DEPOSIT")) return false
        if (plain.contains("DANG TIM") || plain.contains("DA BAM")) return false
        if (plain.contains("DANG CHO") || plain.contains("DA CHUYEN")) return false
        if (plain.contains("CHUA THAY") || plain.contains("DA VAO")) return false
        if (plain.startsWith("LEFT ") || plain.startsWith("DA KET NOI")) return false
        if (plain.contains("SAN SANG") || plain.contains("DANG KHOI TAO")) return false
        if (plain.contains("QUET") || plain.contains("THAY") || plain.contains("NHAN") || plain.contains("CHAM")) return false
        return true
    }

    private fun normalizeText(value: String): String = value.uppercase(Locale.ROOT)
        .replace(Regex("[^A-Z0-9À-Ỹ ]"), " ")
        .replace(Regex("\\s+"), " ")
        .trim()

    private fun screenPoint(x: Float, y: Float, imageWidth: Int, imageHeight: Int): Pair<Float, Float> {
        val scaleX = widthPx.toFloat() / imageWidth.coerceAtLeast(1)
        val scaleY = heightPx.toFloat() / imageHeight.coerceAtLeast(1)
        return Pair(
            (x * scaleX).coerceIn(0f, (widthPx - 1).coerceAtLeast(0).toFloat()),
            (y * scaleY).coerceIn(0f, (heightPx - 1).coerceAtLeast(0).toFloat())
        )
    }

    private fun enhanceForOcr(source: Bitmap): Bitmap? {
        return try {
            val enhancedWidth = (source.width * OCR_SCALE).roundToInt().coerceAtLeast(1)
            val enhancedHeight = (source.height * OCR_SCALE).roundToInt().coerceAtLeast(1)
            val enhanced = Bitmap.createBitmap(enhancedWidth, enhancedHeight, Bitmap.Config.ARGB_8888)
            val contrast = 1.7f
            val brightness = 18f
            val matrix = ColorMatrix(
                floatArrayOf(
                    contrast, 0f, 0f, 0f, brightness,
                    0f, contrast, 0f, 0f, brightness,
                    0f, 0f, contrast, 0f, brightness,
                    0f, 0f, 0f, 1f, 0f
                )
            )
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                colorFilter = ColorMatrixColorFilter(matrix)
            }
            Canvas(enhanced).apply {
                scale(OCR_SCALE, OCR_SCALE)
                drawBitmap(source, 0f, 0f, paint)
            }
            enhanced
        } catch (_: Exception) {
            null
        }
    }

    private fun setStatus(message: String) {
        lastStatusMessage = message
        status?.post { status?.text = message }
    }

    private fun toBitmap(image: Image): Bitmap? {
        return try {
            val plane = image.planes.firstOrNull() ?: return null
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            if (pixelStride <= 0 || rowStride <= 0) return null
            val paddedWidth = image.width + (rowStride - pixelStride * image.width) / pixelStride
            val padded = Bitmap.createBitmap(paddedWidth, image.height, Bitmap.Config.ARGB_8888)
            padded.copyPixelsFromBuffer(plane.buffer)
            val cropped = Bitmap.createBitmap(padded, 0, 0, image.width, image.height)
            padded.recycle()
            cropped
        } catch (_: Exception) {
            null
        }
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
        moveButton = null
        startButton = null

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
        if (ocrDelegate.isInitialized()) ocr.close()
        super.onDestroy()
    }
}
