package com.example.screentranslate

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.DisplayMetrics
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import com.google.mlkit.nl.languageid.LanguageIdentification
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.google.mlkit.vision.text.devanagari.DevanagariTextRecognizerOptions
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlin.math.abs

class OverlayService : Service() {

    private lateinit var wm: WindowManager
    private val handler = Handler(Looper.getMainLooper())

    private var projection: MediaProjection? = null
    private var reader: ImageReader? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var lastImage: Image? = null

    private var ball: TextView? = null
    private var resultView: FrameLayout? = null

    private var sw = 0
    private var sh = 0
    private var busy = false

    private val translators = HashMap<String, Translator>()
    private val langId by lazy { LanguageIdentification.getClient() }

    // اولی لاتین است، بعد چینی، ژاپنی، کره‌ای، هندی
    private val recognizers: List<TextRecognizer> by lazy {
        listOf(
            TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS),
            TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build()),
            TextRecognition.getClient(JapaneseTextRecognizerOptions.Builder().build()),
            TextRecognition.getClient(KoreanTextRecognizerOptions.Builder().build()),
            TextRecognition.getClient(DevanagariTextRecognizerOptions.Builder().build())
        )
    }

    private val rtlLangs = setOf("fa", "ar", "ur")

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
    }

    @Suppress("DEPRECATION")
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        startForegroundNotification()

        val code = intent.getIntExtra("code", 0)
        val data = intent.getParcelableExtra<Intent>("data")
        if (data == null) {
            stopSelf()
            return START_NOT_STICKY
        }

        val mpm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val p = mpm.getMediaProjection(code, data)
        projection = p
        p.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                stopSelf()
            }
        }, handler)

        setupCapture(p)
        showBall()
        return START_NOT_STICKY
    }

    private fun startForegroundNotification() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel("translate", "Screen Translate", NotificationManager.IMPORTANCE_LOW)
        )
        val n = Notification.Builder(this, "translate")
            .setContentTitle("مترجم صفحه فعال است")
            .setContentText("برای خاموش کردن، دکمه شناور را نگه دارید")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(1, n)
        }
    }

    @Suppress("DEPRECATION")
    private fun setupCapture(p: MediaProjection) {
        val dm = DisplayMetrics()
        wm.defaultDisplay.getRealMetrics(dm)
        sw = dm.widthPixels
        sh = dm.heightPixels

        val r = ImageReader.newInstance(sw, sh, PixelFormat.RGBA_8888, 3)
        r.setOnImageAvailableListener({ rd ->
            val img = try {
                rd.acquireLatestImage()
            } catch (e: Exception) {
                null
            }
            if (img != null) {
                lastImage?.close()
                lastImage = img
            }
        }, handler)
        reader = r

        virtualDisplay = p.createVirtualDisplay(
            "screen-translate", sw, sh, dm.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            r.surface, null, handler
        )
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun showBall() {
        val size = dp(56)
        val b = TextView(this)
        b.text = "ترجمه"
        b.setTextColor(Color.WHITE)
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        b.gravity = Gravity.CENTER
        val bg = GradientDrawable()
        bg.shape = GradientDrawable.OVAL
        bg.setColor(Color.parseColor("#CC2196F3"))
        b.background = bg

        val lp = WindowManager.LayoutParams(
            size, size,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        )
        lp.gravity = Gravity.TOP or Gravity.START
        lp.x = 0
        lp.y = sh / 3

        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var moved = false
        var downTime = 0L

        b.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    startX = lp.x
                    startY = lp.y
                    downX = e.rawX
                    downY = e.rawY
                    moved = false
                    downTime = e.eventTime
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val mx = (e.rawX - downX).toInt()
                    val my = (e.rawY - downY).toInt()
                    if (abs(mx) > 15 || abs(my) > 15) moved = true
                    if (moved) {
                        lp.x = startX + mx
                        lp.y = startY + my
                        wm.updateViewLayout(b, lp)
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        if (e.eventTime - downTime > 800) stopSelf() else onBallTap()
                    }
                    true
                }
                else -> false
            }
        }

        wm.addView(b, lp)
        ball = b
    }

    private fun onBallTap() {
        if (busy) return
        busy = true
        ball?.visibility = View.INVISIBLE
        handler.postDelayed({ capture() }, 350)
    }

    private fun capture() {
        val img = lastImage
        if (img == null) {
            fail("تصویری گرفته نشد، دوباره امتحان کنید")
            return
        }
        val bmp = try {
            imageToBitmap(img)
        } catch (e: Exception) {
            fail("خطا در گرفتن تصویر")
            return
        }
        Toast.makeText(this, "در حال خواندن متن...", Toast.LENGTH_SHORT).show()
        runRecognizers(InputImage.fromBitmap(bmp, 0), 0, ArrayList())
    }

    private fun imageToBitmap(img: Image): Bitmap {
        val plane = img.planes[0]
        val buffer = plane.buffer
        buffer.rewind()
        val rowPadding = plane.rowStride - plane.pixelStride * sw
        val tmp = Bitmap.createBitmap(sw + rowPadding / plane.pixelStride, sh, Bitmap.Config.ARGB_8888)
        tmp.copyPixelsFromBuffer(buffer)
        return if (tmp.width != sw) Bitmap.createBitmap(tmp, 0, 0, sw, sh) else tmp
    }

    // همه موتورهای خواندن متن را یکی‌یکی اجرا می‌کند و بهترین نتیجه را برمی‌دارد
    private fun runRecognizers(input: InputImage, idx: Int, results: ArrayList<Text>) {
        if (idx >= recognizers.size) {
            pickBest(results)
            return
        }
        recognizers[idx].process(input)
            .addOnSuccessListener { t ->
                results.add(t)
                runRecognizers(input, idx + 1, results)
            }
            .addOnFailureListener {
                runRecognizers(input, idx + 1, results)
            }
    }

    private fun pickBest(results: List<Text>) {
        if (results.isEmpty()) {
            fail("خطا در تشخیص متن")
            return
        }
        val first = results[0]
        var best = first
        for (r in results) {
            if (r.text.length > best.text.length) best = r
        }
        // اگر تفاوت زیاد نبود، لاتین (اولی) ترجیح داده می‌شود
        if (best !== first && best.text.length < first.text.length * 1.3) best = first

        val blocks = best.textBlocks.filter { it.boundingBox != null && it.text.isNotBlank() }
        if (blocks.isEmpty()) {
            fail("متنی پیدا نشد")
            return
        }
        val target = getSharedPreferences("prefs", MODE_PRIVATE).getString("target", "fa") ?: "fa"
        Toast.makeText(this, "در حال ترجمه...", Toast.LENGTH_SHORT).show()
        processBlock(blocks, 0, target, ArrayList())
    }

    // هر بلوک متن جداگانه زبانش تشخیص داده و ترجمه می‌شود
    private fun processBlock(
        blocks: List<Text.TextBlock>,
        i: Int,
        target: String,
        out: ArrayList<Pair<Rect, String>>
    ) {
        if (i >= blocks.size) {
            if (out.isEmpty()) {
                fail("متنی برای ترجمه نبود یا از قبل به زبان مقصد است")
            } else {
                showResult(out, target)
            }
            return
        }
        val b = blocks[i]
        val raw = b.text.replace("\n", " ")

        langId.identifyLanguage(raw)
            .addOnSuccessListener { tag ->
                val src = if (tag == "und") null else TranslateLanguage.fromLanguageTag(tag)
                if (src == null || src == target) {
                    processBlock(blocks, i + 1, target, out)
                    return@addOnSuccessListener
                }
                val tr = translators.getOrPut("$src>$target") {
                    Translation.getClient(
                        TranslatorOptions.Builder()
                            .setSourceLanguage(src)
                            .setTargetLanguage(target)
                            .build()
                    )
                }
                tr.downloadModelIfNeeded()
                    .addOnSuccessListener {
                        tr.translate(raw)
                            .addOnSuccessListener { t ->
                                out.add(Pair(b.boundingBox!!, t))
                                processBlock(blocks, i + 1, target, out)
                            }
                            .addOnFailureListener { processBlock(blocks, i + 1, target, out) }
                    }
                    .addOnFailureListener {
                        fail("دانلود مدل ترجمه ناموفق بود (بار اول اینترنت لازم است)")
                    }
            }
            .addOnFailureListener { processBlock(blocks, i + 1, target, out) }
    }

    private fun showResult(items: List<Pair<Rect, String>>, target: String) {
        val rtl = rtlLangs.contains(target)
        val root = FrameLayout(this)
        for ((r, t) in items) {
            val tv = TextView(this)
            tv.text = t
            tv.setTextColor(Color.BLACK)
            tv.setBackgroundColor(Color.parseColor("#F2FFFFFF"))
            tv.layoutDirection = if (rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
            tv.textDirection = View.TEXT_DIRECTION_FIRST_STRONG
            tv.gravity = Gravity.CENTER_VERTICAL or Gravity.START
            tv.setPadding(6, 2, 6, 2)
            tv.setAutoSizeTextTypeUniformWithConfiguration(8, 22, 1, TypedValue.COMPLEX_UNIT_SP)
            val lp = FrameLayout.LayoutParams(
                maxOf(r.width(), dp(24)),
                maxOf(r.height(), dp(20))
            )
            lp.leftMargin = r.left
            lp.topMargin = r.top
            root.addView(tv, lp)
        }
        root.setOnClickListener { removeResult() }

        val lp = WindowManager.LayoutParams(
            sw, sh,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        )
        lp.gravity = Gravity.TOP or Gravity.START
        wm.addView(root, lp)
        resultView = root
    }

    private fun removeResult() {
        resultView?.let {
            try {
                wm.removeView(it)
            } catch (e: Exception) {
            }
        }
        resultView = null
        ball?.visibility = View.VISIBLE
        busy = false
    }

    private fun fail(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        ball?.visibility = View.VISIBLE
        busy = false
    }

    override fun onDestroy() {
        try { resultView?.let { wm.removeView(it) } } catch (e: Exception) {}
        try { ball?.let { wm.removeView(it) } } catch (e: Exception) {}
        try { virtualDisplay?.release() } catch (e: Exception) {}
        try { lastImage?.close() } catch (e: Exception) {}
        try { reader?.close() } catch (e: Exception) {}
        try { projection?.stop() } catch (e: Exception) {}
        for (t in translators.values) {
            try { t.close() } catch (e: Exception) {}
        }
        super.onDestroy()
    }
}
