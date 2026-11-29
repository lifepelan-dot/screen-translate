package com.example.screentranslate

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {

    private val reqCapture = 100

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.gravity = Gravity.CENTER_HORIZONTAL
        root.setPadding(48, 120, 48, 48)

        val info = TextView(this)
        info.text = "مترجم صفحه (شخصی)\n\n" +
                "۱) دکمه «شروع» را بزنید و مجوزها را بدهید.\n" +
                "۲) به هر برنامه‌ای بروید و روی دکمه شناور «ترجمه» بزنید.\n" +
                "۳) برای بستن ترجمه، روی صفحه بزنید.\n" +
                "۴) برای خاموش کردن، دکمه شناور را نگه دارید."
        info.textSize = 16f
        info.textDirection = View.TEXT_DIRECTION_RTL
        info.layoutDirection = View.LAYOUT_DIRECTION_RTL

        val start = Button(this)
        start.text = "شروع"
        start.setOnClickListener { begin() }

        val stop = Button(this)
        stop.text = "توقف"
        stop.setOnClickListener {
            stopService(Intent(this, OverlayService::class.java))
        }

        root.addView(info)
        root.addView(start)
        root.addView(stop)
        setContentView(root)
    }

    private fun begin() {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "اجازه «نمایش روی سایر برنامه‌ها» را روشن کنید و برگردید", Toast.LENGTH_LONG).show()
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            return
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
            return
        }
        val mpm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        @Suppress("DEPRECATION")
        startActivityForResult(mpm.createScreenCaptureIntent(), reqCapture)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        begin()
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == reqCapture && resultCode == RESULT_OK && data != null) {
            val i = Intent(this, OverlayService::class.java)
            i.putExtra("code", resultCode)
            i.putExtra("data", data)
            startForegroundService(i)
            Toast.makeText(this, "دکمه شناور فعال شد", Toast.LENGTH_SHORT).show()
            moveTaskToBack(true)
        }
    }
}
