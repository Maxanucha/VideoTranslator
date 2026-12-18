package com.example.vt

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.*

object Cfg {
    const val PREF = "vt"
    // w = ความกว้าง % ของจอ, h = ความสูง dp, font = sp, alpha = ความทึบ %, pos = ตำแหน่งแนวตั้ง 0 ล่าง - 100 บน
    val DEF = mapOf("w" to 90, "h" to 100, "font" to 18, "alpha" to 80, "pos" to 8)
}

class MainActivity : Activity() {
    private var lang = "en"
    private lateinit var prefs: SharedPreferences

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        prefs = getSharedPreferences(Cfg.PREF, MODE_PRIVATE)
        lang = prefs.getString("lang", "en") ?: "en"

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(48, 96, 48, 48) }
        root.addView(TextView(this).apply { text = "ภาษาของคลิป"; textSize = 16f })
        val group = RadioGroup(this)
        listOf("en" to "อังกฤษ", "zh" to "จีน", "ja" to "ญี่ปุ่น").forEach { (code, label) ->
            val r = RadioButton(this).apply { text = label; id = android.view.View.generateViewId() }
            r.setOnClickListener { lang = code; prefs.edit().putString("lang", code).apply() }
            group.addView(r)
            if (code == lang) group.check(r.id)
        }
        root.addView(group)
        root.addView(Button(this).apply { text = "เริ่มแปล"; setOnClickListener { start() } })
        root.addView(Button(this).apply {
            text = "หยุด"
            setOnClickListener { stopService(Intent(this@MainActivity, CaptureService::class.java)) }
        })

        root.addView(TextView(this).apply {
            text = "\nปรับกรอบซับ (เห็นผลทันทีขณะกำลังแปล)"; textSize = 16f
        })
        slider(root, "ความกว้าง (% ของจอ)", "w", 20, 100)
        slider(root, "ความสูง (dp)", "h", 50, 300)
        slider(root, "ขนาดตัวอักษร", "font", 12, 40)
        slider(root, "ความทึบ (%)", "alpha", 10, 80)
        slider(root, "ตำแหน่งแนวตั้ง (0 = ล่าง, 100 = บน)", "pos", 0, 100)
        root.addView(CheckBox(this).apply {
            text = "พื้นหลังโปร่งใส (เหลือแต่ตัวอักษร)"
            isChecked = prefs.getBoolean("clear", false)
            setOnCheckedChangeListener { _, on -> prefs.edit().putBoolean("clear", on).apply() }
        })
        root.addView(Button(this).apply {
            text = "รีเซ็ตค่ากรอบ"
            setOnClickListener {
                val e = prefs.edit()
                Cfg.DEF.forEach { (k, v) -> e.putInt(k, v) }
                e.putBoolean("clear", false).apply()
                recreate()
            }
        })
        setContentView(ScrollView(this).apply { addView(root) })
    }

    private fun slider(parent: LinearLayout, label: String, key: String, lo: Int, hi: Int) {
        val value = prefs.getInt(key, Cfg.DEF[key]!!)
        val tv = TextView(this).apply { text = "$label: $value"; setPadding(0, 24, 0, 0) }
        val sb = SeekBar(this)
        sb.max = hi
        sb.min = lo
        sb.progress = value
        sb.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar, p: Int, fromUser: Boolean) {
                tv.text = "$label: $p"
                prefs.edit().putInt(key, p).apply()
            }
            override fun onStartTrackingTouch(s: SeekBar) {}
            override fun onStopTrackingTouch(s: SeekBar) {}
        })
        parent.addView(tv)
        parent.addView(sb)
    }

    private fun start() {
        if (!Settings.canDrawOverlays(this)) {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            return
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS), 1)
            return
        }
        val mpm = getSystemService(MediaProjectionManager::class.java)
        startActivityForResult(mpm.createScreenCaptureIntent(), 2)
    }

    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        super.onActivityResult(req, res, data)
        if (req == 2 && res == RESULT_OK && data != null) {
            startForegroundService(Intent(this, CaptureService::class.java)
                .putExtra("code", res).putExtra("data", data).putExtra("lang", lang))
            moveTaskToBack(true)
        }
    }
}
