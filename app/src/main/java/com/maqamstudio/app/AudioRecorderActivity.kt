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
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.concurrent.thread

class AudioRecorderActivity : Activity() {
    private val rate = 44100
    @Volatile private var active = false
    private var recorder: AudioRecord? = null
    private var recordingThread: Thread? = null
    private val ioLock = Any()
    private var rawFile: File? = null
    private var rawOutput: OutputStream? = null
    private var pcmBytes = 0L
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
            text = "جاهز للتسجيل"; textSize = 22f
            setTextColor(0xFFFFFFFF.toInt()); setPadding(0, 24, 0, 32)
        }
        durationView = TextView(this).apply {
            text = "المدة: 00:00"; textSize = 18f
            setTextColor(0xFFFFFFFF.toInt()); setPadding(0, 8, 0, 12)
        }
        level = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 32767; progress = 0
        }
        toggle = Button(this).apply {
            text = "بدء التسجيل"
            setOnClickListener { if (active) stopRecording() else startRecording() }
        }
        preview = Button(this).apply {
            text = "▶ معاينة التسجيل"; isEnabled = false
            setOnClickListener { playPreview() }
        }
        save = Button(this).apply {
            text = "حفظ التسجيل WAV"; isEnabled = false
            setOnClickListener { stopPreview(); saveRecording() }
        }
        root.addView(TextView(this).apply {
            text = "مسجل Maqam Studio"; textSize = 26f
            setTextColor(0xFFD6A85F.toInt())
        })
        root.addView(state); root.addView(durationView); root.addView(level)
        root.addView(toggle); root.addView(preview); root.addView(save)
        root.addView(Button(this).apply { text = "رجوع"; setOnClickListener { finish() } })
        setContentView(root)
    }

    private fun startRecording() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 71); return
        }
        try {
            stopPreview()
            val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val rec = AudioRecord(MediaRecorder.AudioSource.MIC, rate, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, maxOf(min, 8192))
            check(rec.state == AudioRecord.STATE_INITIALIZED) { "تعذر تهيئة الميكروفون" }
            val file = File.createTempFile("maqam-recording-", ".pcm", cacheDir)
            synchronized(ioLock) {
                rawOutput?.close()
                rawFile?.delete()
                rawFile = file
                rawOutput = BufferedOutputStream(FileOutputStream(file))
                pcmBytes = 0L
            }
            recorder = rec
            rec.startRecording()
            active = true
            toggle.text = "إيقاف التسجيل"; save.isEnabled = false; preview.isEnabled = false
            state.text = "جارٍ التسجيل…"; durationView.text = "المدة: 00:00"; level.progress = 0
            recordingThread = thread(name = "MaqamRecorder") {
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
                            val total = synchronized(ioLock) {
                                rawOutput?.write(bytes.array())
                                pcmBytes += count * 2L
                                pcmBytes
                            }
                            val seconds = total / (rate * 2L)
                            runOnUiThread {
                                durationView.text = "المدة: " + "%02d:%02d".format(seconds / 60, seconds % 60)
                                level.progress = peak.coerceAtMost(32767)
                            }
                        } else if (count < 0 && active) {
                            throw IllegalStateException("انقطع إدخال الميكروفون")
                        }
                    }
                } catch (e: Exception) {
                    if (active) runOnUiThread {
                        Toast.makeText(this, e.message ?: "حدث خطأ أثناء التسجيل", Toast.LENGTH_LONG).show()
                    }
                } finally {
                    synchronized(ioLock) {
                        try { rawOutput?.flush(); rawOutput?.close() } catch (_: Exception) {}
                        rawOutput = null
                    }
                }
            }
        } catch (e: Exception) {
            active = false
            state.text = e.message ?: "تعذر بدء التسجيل"
            Toast.makeText(this, state.text, Toast.LENGTH_LONG).show()
        }
    }

    private fun stopRecording() {
        active = false
        try { recorder?.stop() } catch (_: Exception) {}
        try { recordingThread?.join(2000) } catch (_: InterruptedException) { Thread.currentThread().interrupt() }
        recorder?.release(); recorder = null; recordingThread = null
        synchronized(ioLock) {
            try { rawOutput?.flush(); rawOutput?.close() } catch (_: Exception) {}
            rawOutput = null
        }
        toggle.text = "بدء تسجيل جديد"
        state.text = "انتهى التسجيل. يمكنك المعاينة أو الحفظ."
        val hasAudio = synchronized(ioLock) { pcmBytes > 0L && rawFile?.exists() == true }
        save.isEnabled = hasAudio; preview.isEnabled = hasAudio
    }

    private fun makeWavFile(): File {
        val source = synchronized(ioLock) { rawFile ?: throw IllegalStateException("لا يوجد تسجيل") }
        val length = synchronized(ioLock) { pcmBytes }
        require(length > 0 && length <= Int.MAX_VALUE - 36L) { "حجم التسجيل يتجاوز حد WAV القياسي" }
        val wav = File.createTempFile("maqam-preview-", ".wav", cacheDir)
        FileOutputStream(wav).use { out ->
            writeHeader(out, length.toInt())
            FileInputStream(source).use { input -> input.copyTo(out) }
        }
        return wav
    }

    private fun playPreview() {
        if (previewPlayer?.isPlaying == true) { stopPreview(); return }
        try {
            val file = makeWavFile()
            stopPreview()
            previewPlayer = MediaPlayer().apply {
                setDataSource(file.absolutePath)
                setOnCompletionListener { stopPreview() }
                prepare(); start()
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
        val length = synchronized(ioLock) { pcmBytes }
        if (length <= 0L) {
            Toast.makeText(this, "لا يوجد تسجيل لحفظه", Toast.LENGTH_SHORT).show(); return
        }
        if (length > Int.MAX_VALUE - 36L) {
            Toast.makeText(this, "حجم التسجيل أكبر من حد WAV القياسي؛ قسّمه قبل الحفظ", Toast.LENGTH_LONG).show(); return
        }
        @Suppress("DEPRECATION")
        startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "audio/wav"
            putExtra(Intent.EXTRA_TITLE, "MaqamStudio-recording.wav")
        }, 72)
    }

    private fun writeHeader(out: OutputStream, dataSize: Int) {
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt(36 + dataSize)
            put("WAVE".toByteArray()); put("fmt ".toByteArray()); putInt(16)
            putShort(1); putShort(1); putInt(rate); putInt(rate * 2)
            putShort(2); putShort(16); put("data".toByteArray()); putInt(dataSize)
        }.array()
        out.write(header)
    }

    @Deprecated("Legacy result API for broad Android compatibility")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 72 && resultCode == RESULT_OK && data?.data != null) {
            try {
                val source = synchronized(ioLock) { rawFile ?: throw IllegalStateException("ملف التسجيل غير موجود") }
                val length = synchronized(ioLock) { pcmBytes }
                require(length in 1..(Int.MAX_VALUE - 36L)) { "حجم التسجيل غير صالح لملف WAV" }
                contentResolver.openOutputStream(data.data!!)?.use { output ->
                    writeHeader(output, length.toInt())
                    FileInputStream(source).use { input -> input.copyTo(output) }
                } ?: throw IllegalStateException("تعذر فتح ملف الحفظ")
                Toast.makeText(this, "تم حفظ WAV وتحميله في المحرر", Toast.LENGTH_LONG).show()
                setResult(RESULT_OK, Intent().apply {
                    setData(data.data); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                })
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
        rawFile?.delete()
        super.onDestroy()
    }
}
