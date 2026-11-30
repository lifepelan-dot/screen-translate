package com.example.screentranslate

import android.animation.ValueAnimator
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.SharedPreferences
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
import android.util.LruCache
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
import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

class OverlayService : Service() {

    private lateinit var wm: WindowManager
    private val handler = Handler(Looper.getMainLooper())
    private val pool: ExecutorService = Executors.newFixedThreadPool(4)

    private var projection: MediaProjection? = null
    private var reader: ImageReader? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var lastImage: Image? = null

    private var ball: TextView? = null
    private var ballLp: WindowManager.LayoutParams? = null
    private var resultView: FrameLayout? = null

    private var sw = 0
    private var sh = 0
    private var busy = false
    private var destroyed = false

    private var docked = false
    private var posX = 0
    private var posY = 0
    private var dockAnim: ValueAnimator? = null
    private val dockRunnable = Runnable { dockBall() }

    private val translators = HashMap<String, Translator>()
    private val langId by lazy { LanguageIdentification.getClient() }

    // موتورهای خواندن متن فقط وقتی لازم شدند ساخته می‌شوند و بعد از ۶۰ ثانیه بیکاری آزاد می‌شوند
    private val recs = arrayOfNulls<TextRecognizer>(5)
    private var currentBmp: Bitmap? = null
    private val cache = LruCache<String, String>(300)

    private fun rec(i: Int): TextRecognizer {
        var r = recs[i]
        if (r == null) {
            r = when (i) {
                0 -> TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
                1 -> TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
                2 -> TextRecognition.getClient(JapaneseTextRecognizerOptions.Builder().build())
                3 -> TextRecognition.getClient(KoreanTextRecognizerOptions.Builder().build())
                else -> TextRecognition.getClient(DevanagariTextRecognizerOptions.Builder().build())
            }
            recs[i] = r
        }
        return r
    }

    private fun freeRecognizers() {
        for (i in recs.indices) {
            try { recs[i]?.close() } catch (e: Exception) {}
            recs[i] = null
        }
    }

    private val freeRunnable = object : Runnable {
        override fun run() {
            if (busy) {
                handler.postDelayed(this, 30000)
                return
            }
            freeRecognizers()
        }
    }

    private val rtlLangs = setOf("fa", "ar", "ur")
    private val ballKeys = setOf("ballSize", "ballColor", "idleSec", "idleAlpha", "autoHide")

    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key != null && ballKeys.contains(key)) {
            handler.post { if (!destroyed && ball != null) rebuildBall() }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
    }

    @Suppress("DEPRECATION")
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null || intent.action == "STOP") {
            stopSelf()
            return START_NOT_STICKY
        }
        startForegroundNotification()
        if (projection != null) return START_NOT_STICKY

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
        Cfg.sp(this).registerOnSharedPreferenceChangeListener(prefListener)
        showBall()
        scheduleDock()
        return START_NOT_STICKY
    }

    @Suppress("DEPRECATION")
    private fun startForegroundNotification() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel("translate", "Screen Translate", NotificationManager.IMPORTANCE_LOW)
        )
        val stopIntent = Intent(this, OverlayService::class.java)
        stopIntent.action = "STOP"
        val stopPi = PendingIntent.getService(
            this, 0, stopIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val n = Notification.Builder(this, "translate")
            .setContentTitle("مترجم صفحه فعال است")
            .setContentText("برای خاموش کردن، «خاموش کردن» را بزنید")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .addAction(Notification.Action.Builder(0, "خاموش کردن", stopPi).build())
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
        posY = sh / 3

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
        // تا وقتی ترجمه نمی‌خواهید، ضبط صفحه خاموش است تا گوشی کند نشود
        handler.post { detachCapture() }
    }

    private fun attachCapture() {
        try {
            virtualDisplay?.surface = reader?.surface
        } catch (e: Exception) {
        }
    }

    private fun detachCapture() {
        try {
            virtualDisplay?.surface = null
        } catch (e: Exception) {
        }
        try {
            lastImage?.close()
        } catch (e: Exception) {
        }
        lastImage = null
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    // ------------------------------------------------------------------
    // دکمه شناور
    // ------------------------------------------------------------------

    private fun showBall() {
        val sp = Cfg.sp(this)
        val ballDp = sp.getInt("ballSize", 40)
        val size = dp(ballDp)
        val colorIdx = sp.getInt("ballColor", 0).coerceIn(0, Cfg.ballColors.size - 1)

        val b = TextView(this)
        b.text = "文A"
        b.setTextColor(Color.WHITE)
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, ballDp * 0.34f)
        b.includeFontPadding = false
        b.gravity = Gravity.CENTER
        val bg = GradientDrawable()
        bg.shape = GradientDrawable.OVAL
        bg.setColor(Color.parseColor(Cfg.ballColors[colorIdx]))
        bg.setStroke(dp(1), Color.parseColor("#66FFFFFF"))
        b.background = bg

        val lp = WindowManager.LayoutParams(
            size, size,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        )
        lp.gravity = Gravity.TOP or Gravity.START
        posX = posX.coerceIn(0, maxOf(0, sw - size))
        posY = posY.coerceIn(0, maxOf(0, sh - size))
        lp.x = posX
        lp.y = posY

        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var moved = false
        var downTime = 0L
        var wasDocked = false

        b.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    handler.removeCallbacks(dockRunnable)
                    dockAnim?.cancel()
                    wasDocked = docked
                    if (docked) {
                        docked = false
                        lp.x = posX
                        try {
                            wm.updateViewLayout(b, lp)
                        } catch (ex: Exception) {
                        }
                    }
                    b.animate().alpha(1f).setDuration(120).start()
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
                        lp.x = (startX + mx).coerceIn(0, maxOf(0, sw - size))
                        lp.y = (startY + my).coerceIn(0, maxOf(0, sh - size))
                        try {
                            wm.updateViewLayout(b, lp)
                        } catch (ex: Exception) {
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved && !wasDocked) {
                        if (e.eventTime - downTime > 800) stopSelf() else onBallTap()
                    }
                    posX = lp.x
                    posY = lp.y
                    scheduleDock()
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    scheduleDock()
                    true
                }
                else -> false
            }
        }

        wm.addView(b, lp)
        ball = b
        ballLp = lp
    }

    private fun rebuildBall() {
        handler.removeCallbacks(dockRunnable)
        dockAnim?.cancel()
        ball?.let {
            try {
                wm.removeView(it)
            } catch (e: Exception) {
            }
        }
        ball = null
        ballLp = null
        docked = false
        showBall()
        if (busy) ball?.visibility = View.INVISIBLE else scheduleDock()
    }

    private fun scheduleDock() {
        handler.removeCallbacks(dockRunnable)
        val sec = Cfg.sp(this).getInt("idleSec", 5)
        handler.postDelayed(dockRunnable, sec * 1000L)
    }

    private fun dockBall() {
        val b = ball ?: return
        val lp = ballLp ?: return
        if (busy || docked || destroyed) return
        val sp = Cfg.sp(this)
        val size = lp.width
        b.animate().alpha(sp.getInt("idleAlpha", 35) / 100f).setDuration(400).start()
        if (sp.getBoolean("autoHide", true)) {
            val left = lp.x + size / 2 < sw / 2
            val target = if (left) -size / 2 else sw - size / 2
            posX = if (left) 0 else sw - size
            docked = true
            val anim = ValueAnimator.ofInt(lp.x, target)
            anim.duration = 300
            anim.addUpdateListener {
                lp.x = it.animatedValue as Int
                try {
                    wm.updateViewLayout(b, lp)
                } catch (e: Exception) {
                }
            }
            dockAnim = anim
            anim.start()
        }
    }

    private fun onBallTap() {
        if (busy) return
        busy = true
        handler.removeCallbacks(dockRunnable)
        attachCapture()
        handler.postDelayed({ ball?.visibility = View.INVISIBLE }, 120)
        handler.postDelayed({ capture(0) }, 470)
    }

    // ------------------------------------------------------------------
    // گرفتن تصویر و خواندن متن
    // ------------------------------------------------------------------

    private fun capture(retry: Int) {
        if (destroyed) return
        val img = lastImage
        if (img == null) {
            if (retry < 2) {
                handler.postDelayed({ capture(retry + 1) }, 300)
                return
            }
            detachCapture()
            fail("تصویری گرفته نشد، دوباره امتحان کنید")
            return
        }
        val bmp = try {
            imageToBitmap(img)
        } catch (e: Exception) {
            detachCapture()
            fail("خطا در گرفتن تصویر")
            return
        }
        detachCapture()
        currentBmp = bmp
        val source = Cfg.sp(this).getString("source", "auto") ?: "auto"
        val order = when (source) {
            "auto" -> listOf(0, 1, 2, 3, 4)
            "zh" -> listOf(1)
            "ja" -> listOf(2)
            "ko" -> listOf(3)
            "hi" -> listOf(4)
            else -> listOf(0)
        }
        Toast.makeText(this, "در حال خواندن متن...", Toast.LENGTH_SHORT).show()
        runRecognizers(InputImage.fromBitmap(bmp, 0), order, 0, ArrayList())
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

    private fun runRecognizers(input: InputImage, order: List<Int>, k: Int, results: ArrayList<Text>) {
        if (k >= order.size) {
            pickBest(results)
            return
        }
        rec(order[k]).process(input)
            .addOnSuccessListener { t ->
                results.add(t)
                // اگر متن لاتین کافی بود، سراغ موتورهای سنگین‌تر نمی‌رویم
                if (k == 0 && order.size > 1 && t.text.count { ch -> ch.isLetter() } >= 25) {
                    pickBest(results)
                } else {
                    runRecognizers(input, order, k + 1, results)
                }
            }
            .addOnFailureListener {
                runRecognizers(input, order, k + 1, results)
            }
    }

    private fun pickBest(results: List<Text>) {
        try { currentBmp?.recycle() } catch (e: Exception) {}
        currentBmp = null
        handler.removeCallbacks(freeRunnable)
        handler.postDelayed(freeRunnable, 60000)
        if (results.isEmpty()) {
            fail("خطا در تشخیص متن")
            return
        }
        val first = results[0]
        var best = first
        for (r in results) {
            if (r.text.length > best.text.length) best = r
        }
        if (best !== first && best.text.length < first.text.length * 1.3) best = first

        val blocks = best.textBlocks.filter { blk ->
            blk.boundingBox != null && blk.text.count { ch -> ch.isLetter() } >= 2
        }.take(60)
        if (blocks.isEmpty()) {
            fail("متنی پیدا نشد")
            return
        }
        val sp = Cfg.sp(this)
        val target = sp.getString("target", "fa") ?: "fa"
        val source = sp.getString("source", "auto") ?: "auto"
        val mode = sp.getString("mode", "online") ?: "online"
        Toast.makeText(this, "در حال ترجمه...", Toast.LENGTH_SHORT).show()
        detectAll(blocks, target, source, mode)
    }

    // ------------------------------------------------------------------
    // تشخیص زبان
    // ------------------------------------------------------------------

    private fun detectAll(blocks: List<Text.TextBlock>, target: String, source: String, mode: String) {
        if (source != "auto") {
            if (source == target) {
                fail("زبان مبدأ و مقصد یکی است")
                return
            }
            translateAll(blocks, blocks.map { source }, target, mode)
            return
        }
        val all = blocks.joinToString(" ") { it.text.replace("\n", " ") }.take(1500)
        langId.identifyLanguage(all)
            .addOnSuccessListener { pageTag ->
                detectBlocks(blocks, 0, pageTag, ArrayList(), ArrayList(), target, mode)
            }
            .addOnFailureListener {
                detectBlocks(blocks, 0, "und", ArrayList(), ArrayList(), target, mode)
            }
    }

    private fun keepBlock(
        b: Text.TextBlock,
        tag: String,
        target: String,
        keptB: ArrayList<Text.TextBlock>,
        keptS: ArrayList<String>
    ) {
        if (tag == "und" || tag.substringBefore("-") == target) return
        keptB.add(b)
        keptS.add(tag)
    }

    private fun detectBlocks(
        blocks: List<Text.TextBlock>,
        i: Int,
        pageTag: String,
        keptB: ArrayList<Text.TextBlock>,
        keptS: ArrayList<String>,
        target: String,
        mode: String
    ) {
        if (i >= blocks.size) {
            if (keptB.isEmpty()) {
                fail("متنی برای ترجمه نبود یا از قبل به زبان مقصد است")
            } else {
                translateAll(keptB, keptS, target, mode)
            }
            return
        }
        val b = blocks[i]
        val raw = b.text.replace("\n", " ")
        langId.identifyLanguage(raw)
            .addOnSuccessListener { tag ->
                keepBlock(b, if (tag == "und") pageTag else tag, target, keptB, keptS)
                detectBlocks(blocks, i + 1, pageTag, keptB, keptS, target, mode)
            }
            .addOnFailureListener {
                keepBlock(b, pageTag, target, keptB, keptS)
                detectBlocks(blocks, i + 1, pageTag, keptB, keptS, target, mode)
            }
    }

    // ------------------------------------------------------------------
    // ترجمه
    // ------------------------------------------------------------------

    private fun translateAll(blocks: List<Text.TextBlock>, srcs: List<String>, target: String, mode: String) {
        if (mode == "offline") {
            translateOffline(blocks, srcs, 0, target, ArrayList())
        } else {
            translateOnline(blocks, srcs, target)
        }
    }

    private fun gLang(code: String): String {
        if (code.contains("-Latn")) return "auto"
        return when (val base = code.substringBefore("-")) {
            "zh" -> "zh-CN"
            "he" -> "iw"
            else -> base
        }
    }

    private fun googleTranslate(text: String, sl: String, tl: String): String? {
        val key = "$sl|$tl|$text"
        val hit = cache.get(key)
        if (hit != null) return hit
        var conn: HttpURLConnection? = null
        try {
            val query = "client=gtx&dt=t&sl=" + URLEncoder.encode(sl, "UTF-8") +
                    "&tl=" + URLEncoder.encode(tl, "UTF-8")
            val url = URL("https://translate.googleapis.com/translate_a/single?$query")
            conn = url.openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.connectTimeout = 8000
            conn.readTimeout = 12000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
            conn.setRequestProperty("User-Agent", "Mozilla/5.0")
            val body = "q=" + URLEncoder.encode(text, "UTF-8")
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            if (conn.responseCode != 200) return null
            val resp = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val parts = JSONArray(resp).getJSONArray(0)
            val sb = StringBuilder()
            for (i in 0 until parts.length()) {
                val p = parts.optJSONArray(i)
                if (p != null) sb.append(p.optString(0))
            }
            val res = sb.toString()
            if (res.isNotBlank()) cache.put(key, res)
            return res
        } catch (e: Exception) {
            return null
        } finally {
            conn?.disconnect()
        }
    }

    private fun translateOnline(blocks: List<Text.TextBlock>, srcs: List<String>, target: String) {
        val n = blocks.size
        val results = arrayOfNulls<String>(n)
        val remaining = AtomicInteger(n)
        val tl = gLang(target)
        for (i in 0 until n) {
            val raw = blocks[i].text.replace("\n", " ")
            val sl = gLang(srcs[i])
            try {
                pool.execute {
                    val t = googleTranslate(raw, sl, tl)
                    if (t != null && t.trim().equals(raw.trim(), ignoreCase = true)) {
                        results[i] = null
                    } else {
                        results[i] = t
                    }
                    if (remaining.decrementAndGet() == 0) {
                        handler.post { finishOnline(blocks, srcs, results, target) }
                    }
                }
            } catch (e: Exception) {
                if (remaining.decrementAndGet() == 0) {
                    handler.post { finishOnline(blocks, srcs, results, target) }
                }
            }
        }
    }

    private fun finishOnline(
        blocks: List<Text.TextBlock>,
        srcs: List<String>,
        results: Array<String?>,
        target: String
    ) {
        if (destroyed) return
        val out = ArrayList<Pair<Rect, String>>()
        for (i in blocks.indices) {
            val t = results[i]
            if (!t.isNullOrBlank()) out.add(Pair(blocks[i].boundingBox!!, t))
        }
        if (out.isNotEmpty()) {
            showResult(out, target)
            return
        }
        // اگر هیچ نتیجه‌ای نیامد، احتمالاً اینترنت نیست؛ تلاش با حالت آفلاین
        Toast.makeText(this, "ترجمه آنلاین انجام نشد، تلاش با حالت آفلاین...", Toast.LENGTH_SHORT).show()
        translateOffline(blocks, srcs, 0, target, ArrayList())
    }

    private fun translateOffline(
        blocks: List<Text.TextBlock>,
        srcs: List<String>,
        i: Int,
        target: String,
        out: ArrayList<Pair<Rect, String>>
    ) {
        if (destroyed) return
        if (i >= blocks.size) {
            if (out.isEmpty()) fail("ترجمه انجام نشد") else showResult(out, target)
            return
        }
        val tag = srcs[i]
        val src = if (tag.contains("-Latn")) null else TranslateLanguage.fromLanguageTag(tag.substringBefore("-"))
        if (src == null || src == target) {
            translateOffline(blocks, srcs, i + 1, target, out)
            return
        }
        val tr = translators.getOrPut("$src>$target") {
            Translation.getClient(
                TranslatorOptions.Builder()
                    .setSourceLanguage(src)
                    .setTargetLanguage(target)
                    .build()
            )
        }
        val raw = blocks[i].text.replace("\n", " ")
        tr.downloadModelIfNeeded()
            .addOnSuccessListener {
                tr.translate(raw)
                    .addOnSuccessListener { t ->
                        out.add(Pair(blocks[i].boundingBox!!, t))
                        translateOffline(blocks, srcs, i + 1, target, out)
                    }
                    .addOnFailureListener { translateOffline(blocks, srcs, i + 1, target, out) }
            }
            .addOnFailureListener {
                fail("دانلود مدل ترجمه ناموفق بود (بار اول اینترنت لازم است)")
            }
    }

    // ------------------------------------------------------------------
    // نمایش نتیجه
    // ------------------------------------------------------------------

    private fun showResult(items: List<Pair<Rect, String>>, target: String) {
        if (destroyed) return
        val sp = Cfg.sp(this)
        val rtl = rtlLangs.contains(target)
        val textColor = Color.parseColor(
            Cfg.textColors[sp.getInt("textColor", 0).coerceIn(0, Cfg.textColors.size - 1)]
        )
        val baseBg = Color.parseColor(
            Cfg.bgColors[sp.getInt("bgColor", 0).coerceIn(0, Cfg.bgColors.size - 1)]
        )
        val alpha = sp.getInt("bgAlpha", 95) * 255 / 100
        val bgColor = (baseBg and 0x00FFFFFF) or (alpha shl 24)
        val maxText = sp.getInt("maxText", 22)

        val root = FrameLayout(this)
        for ((r, t) in items) {
            val tv = TextView(this)
            tv.text = t
            tv.setTextColor(textColor)
            val g = GradientDrawable()
            g.cornerRadius = dp(6).toFloat()
            g.setColor(bgColor)
            tv.background = g
            tv.layoutDirection = if (rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
            tv.textDirection = View.TEXT_DIRECTION_FIRST_STRONG
            tv.gravity = Gravity.CENTER_VERTICAL or Gravity.START
            tv.setPadding(8, 2, 8, 2)
            tv.setAutoSizeTextTypeUniformWithConfiguration(8, maxText, 1, TypedValue.COMPLEX_UNIT_SP)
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
        try {
            wm.addView(root, lp)
            resultView = root
        } catch (e: Exception) {
            fail("نمایش ترجمه ممکن نشد؛ مجوز نمایش روی برنامه‌ها را بررسی کنید")
        }
    }

    private fun removeResult() {
        resultView?.let {
            try {
                wm.removeView(it)
            } catch (e: Exception) {
            }
        }
        resultView = null
        ball?.alpha = 1f
        ball?.visibility = View.VISIBLE
        busy = false
        scheduleDock()
    }

    private fun fail(msg: String) {
        if (destroyed) return
        detachCapture()
        try { currentBmp?.recycle() } catch (e: Exception) {}
        currentBmp = null
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        ball?.alpha = 1f
        ball?.visibility = View.VISIBLE
        busy = false
        scheduleDock()
    }

    override fun onDestroy() {
        destroyed = true
        handler.removeCallbacksAndMessages(null)
        try { Cfg.sp(this).unregisterOnSharedPreferenceChangeListener(prefListener) } catch (e: Exception) {}
        try { dockAnim?.cancel() } catch (e: Exception) {}
        try { resultView?.let { wm.removeView(it) } } catch (e: Exception) {}
        try { ball?.let { wm.removeView(it) } } catch (e: Exception) {}
        try { virtualDisplay?.release() } catch (e: Exception) {}
        try { lastImage?.close() } catch (e: Exception) {}
        try { reader?.close() } catch (e: Exception) {}
        try { projection?.stop() } catch (e: Exception) {}
        try { pool.shutdownNow() } catch (e: Exception) {}
        freeRecognizers()
        try { currentBmp?.recycle() } catch (e: Exception) {}
        for (t in translators.values) {
            try { t.close() } catch (e: Exception) {}
        }
        super.onDestroy()
    }
}
