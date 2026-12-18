package com.example.vt

import android.annotation.SuppressLint
import android.app.*
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.media.*
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.*
import android.view.*
import android.widget.TextView
import com.google.mlkit.nl.translate.*
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File
import java.net.URL
import java.util.zip.ZipInputStream

class CaptureService : Service() {
    private val ui = Handler(Looper.getMainLooper())
    private var overlay: TextView? = null
    private var projection: MediaProjection? = null
    private var translator: Translator? = null
    private var worker: Thread? = null
    @Volatile private var running = false
    private var lp: WindowManager.LayoutParams? = null
    private lateinit var prefs: SharedPreferences
    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> ui.post { applyStyle() } }

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, id: Int): Int {
        if (intent == null || running) return START_NOT_STICKY
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("vt", "Translator", NotificationManager.IMPORTANCE_LOW))
        val note = Notification.Builder(this, "vt").setContentTitle("กำลังแปลเสียง")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now).build()
        startForeground(1, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)

        @Suppress("DEPRECATION")
        val data = intent.getParcelableExtra<Intent>("data")!!
        projection = getSystemService(MediaProjectionManager::class.java)
            .getMediaProjection(intent.getIntExtra("code", 0), data)
        showOverlay()
        running = true
        val lang = intent.getStringExtra("lang") ?: "en"
        worker = Thread {
            try { run(lang) } catch (e: Exception) { show("ผิดพลาด: ${e.message}") }
        }.also { it.start() }
        return START_NOT_STICKY
    }

    private fun p(k: String) = prefs.getInt(k, Cfg.DEF[k]!!)

    private fun applyStyle() {
        val tv = overlay ?: return
        val params = lp ?: return
        val dm = resources.displayMetrics
        val h = (p("h") * dm.density).toInt()
        params.width = dm.widthPixels * p("w") / 100
        params.height = h
        params.y = ((dm.heightPixels - h) * p("pos") / 100).coerceAtLeast(0)
        // ความทึบสูงสุด 0.8 เพื่อให้แตะวิดีโอทะลุกรอบได้บน Android 12+
        params.alpha = (p("alpha") / 100f).coerceIn(0.1f, 0.8f)
        val clear = prefs.getBoolean("clear", false)
        tv.setBackgroundColor(if (clear) Color.TRANSPARENT else Color.BLACK)
        tv.setShadowLayer(if (clear) 8f else 0f, 0f, 0f, Color.BLACK)
        tv.textSize = p("font").toFloat()
        getSystemService(WindowManager::class.java).updateViewLayout(tv, params)
    }

    private fun showOverlay() {
        prefs = getSharedPreferences(Cfg.PREF, MODE_PRIVATE)
        val tv = TextView(this).apply {
            setTextColor(Color.WHITE)
            setPadding(24, 16, 24, 16); gravity = Gravity.CENTER
        }
        val params = WindowManager.LayoutParams(
            -1, -2, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.BOTTOM }
        getSystemService(WindowManager::class.java).addView(tv, params)
        overlay = tv
        lp = params
        applyStyle()
        prefs.registerOnSharedPreferenceChangeListener(prefListener)
    }

    private fun show(s: String) { ui.post { overlay?.text = s } }

    private fun modelDir(lang: String): File {
        val name = when (lang) {
            "zh" -> "vosk-model-small-cn-0.22"
            "ja" -> "vosk-model-small-ja-0.22"
            else -> "vosk-model-small-en-us-0.15"
        }
        val dir = File(filesDir, name)
        if (File(dir, ".ok").exists()) return dir
        show("กำลังดาวน์โหลดโมเดลเสียง (ครั้งแรกเท่านั้น)")
        ZipInputStream(URL("https://alphacephei.com/vosk/models/$name.zip").openStream()).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                val f = File(filesDir, e.name)
                require(f.canonicalPath.startsWith(filesDir.canonicalPath + File.separator))
                if (e.isDirectory) f.mkdirs()
                else { f.parentFile?.mkdirs(); f.outputStream().use { zip.copyTo(it) } }
            }
        }
        File(dir, ".ok").createNewFile()
        return dir
    }

    @SuppressLint("MissingPermission")
    private fun run(lang: String) {
        val tr = Translation.getClient(TranslatorOptions.Builder()
            .setSourceLanguage(lang).setTargetLanguage(TranslateLanguage.THAI).build())
        translator = tr
        val path = modelDir(lang).absolutePath
        show("กำลังเตรียมตัวแปล...")
        com.google.android.gms.tasks.Tasks.await(tr.downloadModelIfNeeded())

        val config = AudioPlaybackCaptureConfiguration.Builder(projection!!)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN).build()
        val format = AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(16000).setChannelMask(AudioFormat.CHANNEL_IN_MONO).build()
        val record = AudioRecord.Builder().setAudioFormat(format)
            .setBufferSizeInBytes(32000).setAudioPlaybackCaptureConfig(config).build()

        Model(path).use { model ->
            Recognizer(model, 16000f).use { rec ->
                try {
                    record.startRecording()
                    show("พร้อมแล้ว เปิดคลิปได้เลย")
                    val buf = ByteArray(4096)
                    while (running) {
                        val n = record.read(buf, 0, buf.size)
                        if (n <= 0 || !rec.acceptWaveForm(buf, n)) continue
                        var text = JSONObject(rec.result).optString("text")
                        if (lang != "en") text = text.replace(" ", "")
                        if (text.isNotBlank()) tr.translate(text).addOnSuccessListener { show(it) }
                    }
                } finally { record.release() }
            }
        }
    }

    override fun onDestroy() {
        running = false
        worker?.join(1000)
        projection?.stop()
        translator?.close()
        if (::prefs.isInitialized) prefs.unregisterOnSharedPreferenceChangeListener(prefListener)
        overlay?.let { getSystemService(WindowManager::class.java).removeView(it) }
        overlay = null
        super.onDestroy()
    }
}
