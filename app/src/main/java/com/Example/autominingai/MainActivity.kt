package com.example.autominingai

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.view.Gravity

class MainActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(28, 28, 28, 28)
        }
        val title = TextView(this).apply {
            text = "AUTO MINING AI\n\nBản thử nghiệm"
            textSize = 24f
            gravity = Gravity.CENTER
        }
        val info = TextView(this).apply {
            text = "\n1. Cấp quyền Trợ năng để app có thể chạm màn hình.\n" +
                "2. Bật quyền hiển thị trên ứng dụng khác.\n" +
                "3. Mở game rồi dùng nút nổi.\n\n" +
                "Lưu ý: bản này mới có khung điều khiển và bộ đọc chữ OCR. " +
                "Chưa tự nhận diện hình quặng để tránh chạm nhầm."
            textSize = 16f
        }
        val accessibility = Button(this).apply {
            text = "Mở cài đặt Trợ năng"
            setOnClickListener { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        }
        val overlay = Button(this).apply {
            text = "Cấp quyền cửa sổ nổi"
            setOnClickListener {
                if (!Settings.canDrawOverlays(this@MainActivity)) {
                    startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:$packageName")))
                }
            }
        }
        val launch = Button(this).apply {
            text = "Hiện nút điều khiển"
            setOnClickListener { startService(Intent(this@MainActivity, CaptureService::class.java)) }
        }
        layout.addView(title)
        layout.addView(info)
        layout.addView(accessibility)
        layout.addView(overlay)
        layout.addView(launch)
        setContentView(layout)
    }
}
