package com.example.autominingai

import android.app.Activity
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

class MainActivity : Activity() {
    private val requestCode = 4102
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setPadding(28, 28, 28, 28) }
        root.addView(TextView(this).apply { text = "AUTO MINING AI\n\nQuét tên quặng bằng OCR"; textSize = 23f; gravity = Gravity.CENTER })
        root.addView(TextView(this).apply { text = "\n1. Bật Trợ năng.\n2. Cấp quyền cửa sổ nổi.\n3. Cấp quyền quét màn hình.\n4. Vào game và nhấn BẮT ĐẦU trên bảng nổi.\n\nOCR đọc tên bất kỳ, không cần danh sách quặng cố định."; textSize = 16f })
        root.addView(Button(this).apply { text = "MỞ CÀI ĐẶT TRỢ NĂNG"; setOnClickListener { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) } })
        root.addView(Button(this).apply { text = "CẤP QUYỀN CỬA SỔ NỔI"; setOnClickListener { if (!Settings.canDrawOverlays(this@MainActivity)) startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))) } })
        root.addView(Button(this).apply { text = "CẤP QUYỀN QUÉT MÀN HÌNH"; setOnClickListener {
            if (!Settings.canDrawOverlays(this@MainActivity)) { startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))); return@setOnClickListener }
            val mgr = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            startActivityForResult(mgr.createScreenCaptureIntent(), requestCode)
        } })
        setContentView(root)
    }
    @Deprecated("Compatibility callback")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == this.requestCode && resultCode == RESULT_OK && data != null) {
            val i = Intent(this, CaptureService::class.java).apply { action = CaptureService.ACTION_START; putExtra(CaptureService.EXTRA_CODE, resultCode); putExtra(CaptureService.EXTRA_DATA, data) }
            if (android.os.Build.VERSION.SDK_INT >= 26) startForegroundService(i) else startService(i)
            finish()
        }
    }
}
