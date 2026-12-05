package com.example.autominingai

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {
    private val captureRequest = 4102

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildScreen()
    }

    private fun buildScreen() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(28, 32, 28, 24)
            setBackgroundColor(0xFF101827.toInt())
        }
        fun text(value: String, size: Float, color: Int = 0xFFFFFFFF.toInt()) = TextView(this).apply {
            text = value; textSize = size; setTextColor(color); gravity = Gravity.CENTER
        }
        root.addView(text("AUTO MINING AI", 25f))
        root.addView(text("Tự quét màn hình và hỗ trợ chạm quặng", 14f, 0xFFB8C4D8.toInt()))
        root.addView(text("\n1. Cấp quyền hiển thị trên ứng dụng khác.\n2. Bật dịch vụ Trợ năng.\n3. Cấp quyền chia sẻ màn hình.\n4. Mở game rồi nhấn START trên nút nổi.", 15f))
        addButton(root, "CẤP QUYỀN NÚT NỔI") {
            if (!Settings.canDrawOverlays(this)) {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            } else Toast.makeText(this, "Đã có quyền nút nổi", Toast.LENGTH_SHORT).show()
        }
        addButton(root, "BẬT TRỢ NĂNG") { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        addButton(root, "BẮT ĐẦU / CẤP QUYỀN MÀN HÌNH") {
            if (!Settings.canDrawOverlays(this)) {
                Toast.makeText(this, "Hãy cấp quyền nút nổi trước", Toast.LENGTH_LONG).show(); return@addButton
            }
            val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            startActivityForResult(manager.createScreenCaptureIntent(), captureRequest)
        }
        addButton(root, "KIỂM TRA TRỢ NĂNG") {
            if (MiningAccessibilityService.instance == null) Toast.makeText(this, "Chưa bật Trợ năng Auto Mining AI", Toast.LENGTH_LONG).show()
            else Toast.makeText(this, "Trợ năng đã sẵn sàng", Toast.LENGTH_SHORT).show()
        }
        setContentView(root)
    }

    private fun addButton(root: LinearLayout, label: String, action: () -> Unit) {
        val button = Button(this).apply { text = label; isAllCaps = false; setOnClickListener { action() } }
        root.addView(button, LinearLayout.LayoutParams(-1, -2).apply { topMargin = 12 })
    }

    @Deprecated("Deprecated in Android API, retained for broad device compatibility")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == captureRequest && resultCode == RESULT_OK && data != null) {
            val service = Intent(this, MiningService::class.java).apply {
                action = MiningService.ACTION_START
                putExtra(MiningService.EXTRA_RESULT_CODE, resultCode)
                putExtra(MiningService.EXTRA_RESULT_DATA, data)
            }
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(service) else startService(service)
            Toast.makeText(this, "Đã bật nút nổi. Mở game để thử.", Toast.LENGTH_LONG).show()
        }
    }
}
