package com.maqamstudio.app

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.MediaPlayer
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import android.widget.ProgressBar
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.concurrent.thread

class AudioRecorderActivity : Activity() {
    private val rate = 44100
    @Volatile private var active = false
    private var recorder: AudioRecord? = null
    private val pcm = ByteArrayOutputStream()
    private lateinit var state: TextView
    private lateinit var durationView: TextView
    private lateinit var level: ProgressBar
    private lateinit var toggle: Button
    private lateinit var save: Button
    private lateinit var preview: Button
    private var previewPlayer: MediaPlayer? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(28, 40, 28, 28)
            layoutDirection = LinearLayout.LAYOUT_DIRECTION_RTL
            setBackgroundColor(0xFF090D16.toInt())
        }
        state = TextView(this).apply {
            text = "جاهز للتسجيل"
            textSize = 22f
            setTextColor(0xFFFFFFFF.toInt())
            setPadding(0, 24, 0, 32)
        }
        durationView = TextView(this).apply {
            text = "المدة: 00:00"
            textSize = 18f
            setTextColor(0xFFFFFFFF.toInt())
            setPadding(0, 8, 0, 12)
        }
        level = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 32767
            progress = 0
        }
        toggle = Button(this).apply {
            text = "بدء التسجيل"
            setOnClickListener { if (active) stopRecording() else startRecording() }
        }
        preview = Button(this).apply {
            text = "▶ معاينة التسجيل"
            isEnabled = false
            setOnClickListener { playPreview() }
        }
        save = Button(this).apply {
            text = "حفظ التسجيل WAV"
            isEnabled = false
            setOnClickListener { stopPreview(); saveRecording() }
        }
        root.addView(TextView(this).apply {
            text = "مسجل Maqam Studio"
            textSize = 26f
            setTextColor(0xFFD6A85F.toInt())
        })
        root.addView(state)
        root.addView(durationView)
        root.addView(level)
        root.addView(toggle)
        root.addView(preview)
        root.addView(save)
        root.addView(Button(this).apply { text = "رجوع"; setOnClickListener { finish() } })
        setContentView(root)
    }

    private fun startRecording() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 71)
            return
        }
        try {
            val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val rec = AudioRecord(MediaRecorder.AudioSource.MIC, rate, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, maxOf(min, 8192))
            check(rec.state == AudioRecord.STATE_INITIALIZED) { "تعذر تهيئة الميكروفون" }
            synchronized(pcm) { pcm.reset() }
            recorder = rec
            rec.startRecording()
            active = true
            toggle.text = "إيقاف التسجيل"
            save.isEnabled = false
            state.text = "جارٍ التسجيل…"
            durationView.text = "المدة: 00:00"
            level.progress = 0
            thread(name = "MaqamRecorder") {
                val buffer = ShortArray(2048)
                try {
                    while (active) {
                        val count = rec.read(buffer, 0, buffer.size)
                        if (count > 0) {
                            val bytes = ByteBuffer.allocate(count * 2).order(ByteOrder.LITTLE_ENDIAN)
                            var peak = 0
                            for (i in 0 until count) {
                                bytes.putShort(buffer[i])
                                peak = maxOf(peak, kotlin.math.abs(buffer[i].toInt()))
                            }
                            val totalBytes = synchronized(pcm) {
                                pcm.write(bytes.array())
                                pcm.size()
                            }
                            val seconds = totalBytes / (rate * 2)
                            runOnUiThread {
                                durationView.text = "المدة: " + "%02d:%02d".format(seconds / 60, seconds % 60)
                                level.progress = peak.coerceAtMost(32767)
                            }
                        }
                    }
                } catch (_: Exception) {
                }
            }
        } catch (e: Exception) {
            active = false
            state.text = e.message ?: "تعذر بدء التسجيل"
        }
    }

    private fun stopRecording() {
        active = false
        try { recorder?.stop() } catch (_: Exception) {}
        recorder?.release()
        recorder = null
        toggle.text = "بدء تسجيل جديد"
        state.text = "انتهى التسجيل. يمكنك حفظ الملف."
        val hasAudio = synchronized(pcm) { pcm.size() > 0 }
        save.isEnabled = hasAudio
        preview.isEnabled = hasAudio
    }

    private fun playPreview() {
        if (previewPlayer?.isPlaying == true) { stopPreview(); return }
        try {
            val data = synchronized(pcm) { pcm.toByteArray() }
            if (data.isEmpty()) throw IllegalStateException("لا يوجد تسجيل لمعاينته")
            val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
                put("RIFF".toByteArray()); putInt(36 + data.size)
                put("WAVE".toByteArray()); put("fmt ".toByteArray()); putInt(16)
                putShort(1); putShort(1); putInt(rate); putInt(rate * 2)
                putShort(2); putShort(16); put("data".toByteArray()); putInt(data.size)
            }.array()
            val file = File(cacheDir, "recording-preview.wav")
            file.writeBytes(header + data)
            stopPreview()
            previewPlayer = MediaPlayer().apply {
                setDataSource(file.absolutePath)
                setOnCompletionListener { stopPreview() }
                prepare()
                start()
            }
            preview.text = "■ إيقاف المعاينة"
            state.text = "تتم معاينة التسجيل قبل الحفظ…"
        } catch (e: Exception) {
            stopPreview()
            Toast.makeText(this, e.message ?: "تعذرت معاينة التسجيل", Toast.LENGTH_LONG).show()
        }
    }

    private fun stopPreview() {
        try { previewPlayer?.stop() } catch (_: Exception) {}
        try { previewPlayer?.release() } catch (_: Exception) {}
        previewPlayer = null
        if (::preview.isInitialized) preview.text = "▶ معاينة التسجيل"
    }

    private fun saveRecording() {
        val data = synchronized(pcm) { pcm.toByteArray() }
        if (data.isEmpty()) {
            Toast.makeText(this, "لا يوجد تسجيل لحفظه", Toast.LENGTH_SHORT).show()
            return
        }
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt(36 + data.size)
            put("WAVE".toByteArray()); put("fmt ".toByteArray()); putInt(16)
            putShort(1); putShort(1); putInt(rate); putInt(rate * 2)
            putShort(2); putShort(16); put("data".toByteArray()); putInt(data.size)
        }.array()
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "audio/wav"
            putExtra(Intent.EXTRA_TITLE, "MaqamStudio-recording.wav")
        }
        pendingWav = header + data
        @Suppress("DEPRECATION")
        startActivityForResult(intent, 72)
    }

    @Deprecated("Legacy result API for broad Android compatibility")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 72 && resultCode == RESULT_OK && data?.data != null) {
            val bytes = pendingWav ?: return
            try {
                contentResolver.openOutputStream(data.data!!)?.use { it.write(bytes) }
                    ?: throw IllegalStateException("تعذر فتح ملف الحفظ")
                Toast.makeText(this, "تم حفظ تسجيل WAV وتحميله في المحرر", Toast.LENGTH_LONG).show()
                val result = Intent().apply {
                    setData(data.data)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                setResult(RESULT_OK, result)
                finish()
            } catch (e: Exception) {
                Toast.makeText(this, e.message ?: "فشل الحفظ", Toast.LENGTH_LONG).show()
            }
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, results)
        if (requestCode == 71 && results.isNotEmpty() && results[0] == PackageManager.PERMISSION_GRANTED) startRecording()
    }

    override fun onDestroy() {
        if (active) stopRecording()
        stopPreview()
        super.onDestroy()
    }

    companion object { private var pendingWav: ByteArray? = null }
}
