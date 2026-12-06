package com.example.autominingai

import android.app.Activity
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.widget.ScrollView
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

class MainActivity : Activity() {
    private val requestCode = 4102

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(28, 28, 28, 28)
        }

        root.addView(TextView(this).apply {
            text = "AUTO MINING AI\n\nTự tìm nút đào và quét nhãn quặng"
            textSize = 22f
            gravity = Gravity.CENTER
        })
        root.addView(TextView(this).apply {
            text = "\nCÁCH DÙNG\n" +
                "1. Bật Trợ năng cho Auto Mining AI.\n" +
                "2. Cấp quyền cửa sổ nổi.\n" +
                "3. Mở game đến màn hình có nút MINE RESOURCES.\n" +
                "4. Cấp quyền quét màn hình.\n" +
                "5. Trên bảng nổi, nhấn BẮT ĐẦU.\n\n" +
                "Ứng dụng sẽ tìm nút MINE RESOURCES ở góc dưới bên phải, " +
                "bấm một lần, chờ ít nhất 5 giây và xác nhận menu đào đã xuất hiện rồi mới quét nhãn quặng. " +
                "Chỉ chạm khi bộ đếm MINED x OF y của menu đào còn hiển thị và nhãn quặng có biểu tượng màu phía trên. " +
                "Khi menu đào đóng hoặc không xác nhận được, AI khóa chạm để tránh bấm nhầm chat.\n\n" +
                "Nút MINE RESOURCES chỉ được chạm khi đồng thời nhận diện đúng dòng chữ và mũi tên xuống; không đoán tọa độ nếu thiếu mũi tên. " +
                "Nhãn quá mờ hoặc không có biểu tượng nhận diện rõ có thể bị bỏ qua."
            textSize = 15f
        })

        root.addView(Button(this).apply {
            text = "MỞ CÀI ĐẶT TRỢ NĂNG"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        })
        root.addView(Button(this).apply {
            text = "CẤP QUYỀN CỬA SỔ NỔI"
            setOnClickListener {
                if (!Settings.canDrawOverlays(this@MainActivity)) {
                    startActivity(
                        Intent(
                            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:$packageName")
                        )
                    )
                }
            }
        })
        root.addView(Button(this).apply {
            text = "CẤP QUYỀN QUÉT MÀN HÌNH"
            setOnClickListener {
                if (!Settings.canDrawOverlays(this@MainActivity)) {
                    startActivity(
                        Intent(
                            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:$packageName")
                        )
                    )
                    return@setOnClickListener
                }
                val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                startActivityForResult(manager.createScreenCaptureIntent(), requestCode)
            }
        })

        val scroll = ScrollView(this).apply {
            isFillViewport = true
            addView(root)
        }
        setContentView(scroll)
    }

    @Deprecated("Compatibility callback")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == this.requestCode && resultCode == RESULT_OK && data != null) {
            val serviceIntent = Intent(this, CaptureService::class.java).apply {
                action = CaptureService.ACTION_START
                putExtra(CaptureService.EXTRA_CODE, resultCode)
                putExtra(CaptureService.EXTRA_DATA, data)
            }
            if (Build.VERSION.SDK_INT >= 26) {
                startForegroundService(serviceIntent)
            } else {
                startService(serviceIntent)
            }
            finish()
        }
    }
}
