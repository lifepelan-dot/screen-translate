package com.example.screentranslate

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.TranslateRemoteModel

object Cfg {
    val langNames = arrayOf(
        "فارسی", "English", "العربية", "Türkçe", "Русский", "Français", "Deutsch",
        "Español", "中文", "日本語", "한국어", "हिन्दी", "اردو", "Italiano"
    )
    val langCodes = arrayOf(
        "fa", "en", "ar", "tr", "ru", "fr", "de",
        "es", "zh", "ja", "ko", "hi", "ur", "it"
    )
    val modeNames = arrayOf("آنلاین (دقیق‌تر)", "آفلاین (بدون اینترنت)")
    val modeCodes = arrayOf("online", "offline")

    val textColorNames = arrayOf("سیاه", "سفید", "آبی تیره", "قرمز تیره", "سبز تیره")
    val textColors = arrayOf("#000000", "#FFFFFF", "#0D2B6B", "#8B0000", "#0B5D1E")

    val bgColorNames = arrayOf("سفید", "مشکی", "زرد ملایم", "آبی ملایم", "سبز ملایم", "خاکستری")
    val bgColors = arrayOf("#FFFFFF", "#000000", "#FFF3C4", "#DCEBFF", "#DDF5E1", "#E6E6E6")

    val ballColorNames = arrayOf("آبی", "بنفش", "سبز", "نارنجی", "قرمز", "مشکی")
    val ballColors = arrayOf("#2196F3", "#7C4DFF", "#2EAD5A", "#FF8A00", "#E53935", "#222222")

    fun sp(c: Context): SharedPreferences = c.getSharedPreferences("prefs", Context.MODE_PRIVATE)
}

class MainActivity : Activity() {

    private val reqCapture = 100
    private lateinit var sp: SharedPreferences

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun bg(color: String, radiusDp: Int): GradientDrawable {
        val g = GradientDrawable()
        g.cornerRadius = dp(radiusDp).toFloat()
        g.setColor(Color.parseColor(color))
        return g
    }

    private fun lpTop(top: Int, h: Int = ViewGroup.LayoutParams.WRAP_CONTENT): LinearLayout.LayoutParams {
        val p = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, h)
        p.topMargin = dp(top)
        return p
    }

    private fun makeCard(): LinearLayout {
        val l = LinearLayout(this)
        l.orientation = LinearLayout.VERTICAL
        l.setPadding(dp(18), dp(16), dp(18), dp(18))
        l.background = bg("#1A1F3A", 20)
        return l
    }

    private fun header(t: String): TextView {
        val v = TextView(this)
        v.text = t
        v.textSize = 18f
        v.typeface = Typeface.DEFAULT_BOLD
        v.setTextColor(Color.WHITE)
        return v
    }

    private fun label(t: String): TextView {
        val v = TextView(this)
        v.text = t
        v.textSize = 14f
        v.setTextColor(Color.parseColor("#9AA5D1"))
        return v
    }

    private fun idx(arr: Array<String>, v: String?): Int = maxOf(0, arr.indexOf(v))

    private fun styleButton(b: Button, color: String) {
        b.background = bg(color, 28)
        b.setTextColor(Color.WHITE)
        b.textSize = 18f
        b.isAllCaps = false
        b.typeface = Typeface.DEFAULT_BOLD
    }

    private fun spinnerRow(
        parent: LinearLayout,
        title: String,
        names: Array<String>,
        selected: Int,
        onPick: (Int) -> Unit
    ) {
        parent.addView(label(title), lpTop(14))

        val adapter = object : ArrayAdapter<String>(this, android.R.layout.simple_spinner_item, names) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val v = super.getView(position, convertView, parent) as TextView
                v.setTextColor(Color.WHITE)
                v.textSize = 16f
                return v
            }

            override fun getDropDownView(position: Int, convertView: View?, parent: ViewGroup): View {
                val v = super.getDropDownView(position, convertView, parent) as TextView
                v.setTextColor(Color.WHITE)
                v.setBackgroundColor(Color.parseColor("#1E2340"))
                v.setPadding(dp(16), dp(14), dp(16), dp(14))
                return v
            }
        }
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)

        val s = Spinner(this)
        s.adapter = adapter
        s.setSelection(selected)
        s.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                onPick(pos)
            }

            override fun onNothingSelected(p: AdapterView<*>?) {}
        }

        val box = LinearLayout(this)
        box.setPadding(dp(12), dp(2), dp(12), dp(2))
        box.background = bg("#242A4A", 14)
        box.addView(s, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)))
        parent.addView(box, lpTop(6))
    }

    private fun seekRow(
        parent: LinearLayout,
        title: String,
        min: Int,
        max: Int,
        key: String,
        def: Int,
        unit: String
    ) {
        val value = sp.getInt(key, def).coerceIn(min, max)
        val lab = label("$title: $value$unit")
        parent.addView(lab, lpTop(14))

        val sb = SeekBar(this)
        sb.max = max - min
        sb.progress = value - min
        sb.progressTintList = ColorStateList.valueOf(Color.parseColor("#4DA3FF"))
        sb.thumbTintList = ColorStateList.valueOf(Color.parseColor("#4DA3FF"))
        sb.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                lab.text = "$title: ${p + min}$unit"
            }

            override fun onStartTrackingTouch(s: SeekBar?) {}

            override fun onStopTrackingTouch(s: SeekBar?) {
                val v = (s?.progress ?: 0) + min
                sp.edit().putInt(key, v).apply()
            }
        })
        parent.addView(sb, lpTop(4))
    }

    private fun switchRow(parent: LinearLayout, title: String, key: String, def: Boolean) {
        val s = Switch(this)
        s.text = title
        s.textSize = 15f
        s.setTextColor(Color.WHITE)
        s.isChecked = sp.getBoolean(key, def)
        s.setOnCheckedChangeListener { _, c -> sp.edit().putBoolean(key, c).apply() }
        parent.addView(s, lpTop(16))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        sp = Cfg.sp(this)

        window.statusBarColor = Color.parseColor("#0F1220")
        window.navigationBarColor = Color.parseColor("#0F1220")

        val scroll = ScrollView(this)
        scroll.setBackgroundColor(Color.parseColor("#0F1220"))

        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.layoutDirection = View.LAYOUT_DIRECTION_RTL
        root.setPadding(dp(20), dp(44), dp(20), dp(32))
        scroll.addView(root)

        val title = TextView(this)
        title.text = "مترجم صفحه"
        title.textSize = 30f
        title.typeface = Typeface.DEFAULT_BOLD
        title.setTextColor(Color.WHITE)
        title.gravity = Gravity.CENTER
        root.addView(title, lpTop(0))

        val sub = TextView(this)
        sub.text = "هر زبانی را با یک لمس ترجمه کن"
        sub.textSize = 14f
        sub.setTextColor(Color.parseColor("#8F9BC9"))
        sub.gravity = Gravity.CENTER
        root.addView(sub, lpTop(6))

        val start = Button(this)
        start.text = "شروع"
        styleButton(start, "#2196F3")
        start.setOnClickListener { begin() }
        root.addView(start, lpTop(24, dp(54)))

        val stop = Button(this)
        stop.text = "توقف"
        styleButton(stop, "#3A3F5C")
        stop.setOnClickListener { stopService(Intent(this, OverlayService::class.java)) }
        root.addView(stop, lpTop(10, dp(54)))

        // ---- کارت ترجمه
        val c1 = makeCard()
        c1.addView(header("ترجمه"))
        spinnerRow(c1, "حالت ترجمه", Cfg.modeNames, idx(Cfg.modeCodes, sp.getString("mode", "online"))) {
            sp.edit().putString("mode", Cfg.modeCodes[it]).apply()
        }
        val srcNames = arrayOf("تشخیص خودکار") + Cfg.langNames
        val srcCodes = arrayOf("auto") + Cfg.langCodes
        spinnerRow(c1, "زبان متن روی صفحه (مبدأ)", srcNames, idx(srcCodes, sp.getString("source", "auto"))) {
            sp.edit().putString("source", srcCodes[it]).apply()
        }
        spinnerRow(c1, "ترجمه به (مقصد)", Cfg.langNames, idx(Cfg.langCodes, sp.getString("target", "fa"))) {
            sp.edit().putString("target", Cfg.langCodes[it]).apply()
        }
        val dl = Button(this)
        dl.text = "دانلود مدل‌های آفلاین"
        styleButton(dl, "#3A3F5C")
        dl.textSize = 15f
        dl.setOnClickListener { showDownloadDialog() }
        c1.addView(dl, lpTop(18, dp(48)))
        root.addView(c1, lpTop(22))

        // ---- کارت نمایش
        val c2 = makeCard()
        c2.addView(header("نمایش ترجمه"))
        spinnerRow(c2, "رنگ متن", Cfg.textColorNames, sp.getInt("textColor", 0).coerceIn(0, Cfg.textColors.size - 1)) {
            sp.edit().putInt("textColor", it).apply()
        }
        spinnerRow(c2, "رنگ پس‌زمینه", Cfg.bgColorNames, sp.getInt("bgColor", 0).coerceIn(0, Cfg.bgColors.size - 1)) {
            sp.edit().putInt("bgColor", it).apply()
        }
        seekRow(c2, "شفافیت پس‌زمینه", 40, 100, "bgAlpha", 95, "٪")
        seekRow(c2, "حداکثر اندازه متن", 12, 32, "maxText", 22, "")
        root.addView(c2, lpTop(16))

        // ---- کارت دکمه شناور
        val c3 = makeCard()
        c3.addView(header("دکمه شناور"))
        seekRow(c3, "اندازه دکمه", 28, 64, "ballSize", 40, "dp")
        spinnerRow(c3, "رنگ دکمه", Cfg.ballColorNames, sp.getInt("ballColor", 0).coerceIn(0, Cfg.ballColors.size - 1)) {
            sp.edit().putInt("ballColor", it).apply()
        }
        seekRow(c3, "کمرنگ شدن بعد از", 2, 20, "idleSec", 5, " ثانیه")
        seekRow(c3, "میزان کمرنگی", 10, 80, "idleAlpha", 35, "٪")
        switchRow(c3, "چسبیدن نصفه به لبه صفحه", "autoHide", true)
        root.addView(c3, lpTop(16))

        val help = TextView(this)
        help.text = "راهنما:\n" +
                "• روی دکمه شناور بزنید تا صفحه ترجمه شود.\n" +
                "• برای بستن ترجمه روی صفحه بزنید.\n" +
                "• وقتی دکمه کنار صفحه رفته، اولین لمس فقط آن را بیدار می‌کند.\n" +
                "• دکمه را نگه دارید یا از اعلان «خاموش کردن» را بزنید تا برنامه بسته شود.\n" +
                "• تنظیمات دکمه فوراً اعمال می‌شود؛ تنظیمات نمایش از ترجمه بعدی.\n" +
                "• اگر زبان صفحه را می‌دانید (مثلاً چینی)، زبان مبدأ را دستی انتخاب کنید تا سریع‌تر و دقیق‌تر شود.\n" +
                "• برای استفاده بدون اینترنت، یک‌بار «دانلود مدل‌های آفلاین» را بزنید و حالت ترجمه را آفلاین کنید."
        help.textSize = 13f
        help.setLineSpacing(0f, 1.3f)
        help.setTextColor(Color.parseColor("#8F9BC9"))
        help.setPadding(dp(6), 0, dp(6), 0)
        root.addView(help, lpTop(20))

        setContentView(scroll)
    }

    private fun showDownloadDialog() {
        val checked = BooleanArray(Cfg.langCodes.size)
        checked[Cfg.langCodes.indexOf("en")] = true
        checked[Cfg.langCodes.indexOf("fa")] = true
        AlertDialog.Builder(this)
            .setTitle("زبان‌های موردنیاز برای حالت آفلاین")
            .setMultiChoiceItems(Cfg.langNames, checked) { _, i, c -> checked[i] = c }
            .setPositiveButton("دانلود") { _, _ -> downloadModels(checked) }
            .setNegativeButton("لغو", null)
            .show()
    }

    private fun reportDownload(ok: Int, bad: Int, total: Int) {
        if (ok + bad >= total) {
            Toast.makeText(this, "دانلود تمام شد. موفق: $ok، ناموفق: $bad", Toast.LENGTH_LONG).show()
        }
    }

    private fun downloadModels(checked: BooleanArray) {
        val codes = ArrayList<String>()
        for (i in checked.indices) {
            if (checked[i]) codes.add(Cfg.langCodes[i])
        }
        if (codes.isEmpty()) return
        val total = codes.size
        var ok = 0
        var bad = 0
        Toast.makeText(this, "دانلود شروع شد؛ ممکن است چند دقیقه طول بکشد", Toast.LENGTH_LONG).show()
        val mgr = RemoteModelManager.getInstance()
        for (code in codes) {
            val lang = TranslateLanguage.fromLanguageTag(code)
            if (lang == null) {
                bad++
                reportDownload(ok, bad, total)
                continue
            }
            mgr.download(TranslateRemoteModel.Builder(lang).build(), DownloadConditions.Builder().build())
                .addOnSuccessListener {
                    ok++
                    reportDownload(ok, bad, total)
                }
                .addOnFailureListener {
                    bad++
                    reportDownload(ok, bad, total)
                }
        }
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
