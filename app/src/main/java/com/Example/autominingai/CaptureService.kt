package com.example.autominingai

import android.app.Service
import android.content.Intent
import android.graphics.PixelFormat
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.Toast

class CaptureService : Service() {
    private var windowManager: WindowManager? = null
    private var panel: LinearLayout? = null
    private var running = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Hãy cấp quyền cửa sổ nổi trước.", Toast.LENGTH_LONG).show()
            stopSelf()
            return START_NOT_STICKY
        }
        showPanel()
        return START_STICKY
    }

    private fun showPanel() {
        if (panel != null) return
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(12, 8, 12, 8)
            setBackgroundColor(0xDD202020.toInt())
        }
        val start = Button(this).apply {
            text = "BẮT ĐẦU"
            setOnClickListener {
                running = true
                text = "ĐANG CHẠY"
                Toast.makeText(this@CaptureService,
                    "Bản thử nghiệm: chưa bật tự nhận diện quặng.", Toast.LENGTH_SHORT).show()
            }
        }
        val stop = Button(this).apply {
            text = "DỪNG"
            setOnClickListener {
                running = false
                start.text = "BẮT ĐẦU"
            }
        }
        val close = Button(this).apply {
            text = "ĐÓNG"
            setOnClickListener { stopSelf() }
        }
        box.addView(start); box.addView(stop); box.addView(close)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.END; x = 20; y = 180 }
        windowManager?.addView(box, params)
        panel = box
    }

    override fun onDestroy() {
        running = false
        panel?.let { windowManager?.removeView(it) }
        panel = null
        super.onDestroy()
    }
}
