package com.maqamstudio.app

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Bundle
import android.os.Process
import android.view.View
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.RectF
import android.widget.Toast
import kotlin.math.*

class MainActivity : Activity() {
    private lateinit var studio: StudioView
    private var recorder: AudioRecord? = null
    @Volatile private var listening = false
    private val sampleRate = 44100

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        studio = StudioView()
        setContentView(studio)
        studio.onToggle = { if (listening) stopMic() else startMic() }
    }

    private fun startMic() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 41); return
        }
        try {
            val min = AudioRecord.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val rec = AudioRecord(MediaRecorder.AudioSource.MIC, sampleRate, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, max(min, 8192))
            if (rec.state != AudioRecord.STATE_INITIALIZED) throw IllegalStateException("تعذر تهيئة الميكروفون")
            recorder = rec
            listening = true
            studio.recording = true
            rec.startRecording()
            Thread {
                Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
                val data = ShortArray(4096)
                while (listening) {
                    val n = rec.read(data, 0, data.size)
                    if (n > 0) {
                        val x = FloatArray(n) { data[it] / 32768f }
                        val result = Pitch.detect(x, sampleRate)
                        runOnUiThread { studio.update(result, x) }
                    }
                }
            }.start()
        } catch (e: Exception) {
            listening = false
            studio.recording = false
            Toast.makeText(this, e.message ?: "تعذر تشغيل الميكروفون", Toast.LENGTH_LONG).show()
        }
    }

    private fun stopMic() {
        listening = false
        try { recorder?.stop() } catch (_: Exception) {}
        recorder?.release()
        recorder = null
        studio.recording = false
        studio.invalidate()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, results)
        if (requestCode == 41 && results.isNotEmpty() && results[0] == PackageManager.PERMISSION_GRANTED) startMic()
        else Toast.makeText(this, "يلزم السماح باستخدام الميكروفون للتحليل الحي", Toast.LENGTH_LONG).show()
    }

    override fun onDestroy() { stopMic(); super.onDestroy() }

    data class Reading(val hz: Double, val note: String, val cents: Int, val confidence: Double)

    private object Pitch {
        private val names = arrayOf("دو","دو♯","ري","مي♭","مي","فا","فا♯","صول","صول♯","لا","سي♭","سي")
        fun detect(input: FloatArray, rate: Int): Reading {
            val n = input.size
            if (n < 1024) return Reading(0.0, "—", 0, 0.0)
            val x = FloatArray(n) { input[it] * (0.5 - 0.5*cos(2.0*PI*it/(n-1))).toFloat() }
            var energy = 0.0
            for (v in x) energy += v*v
            if (energy / n < 0.000012) return Reading(0.0, "صمت", 0, 0.0)
            val minLag = rate / 1000
            val maxLag = min(rate / 65, n / 2)
            var bestLag = -1
            var best = -1.0
            for (lag in minLag..maxLag) {
                var sum = 0.0
                for (i in 0 until n-lag) sum += x[i] * x[i+lag]
                if (sum > best) { best = sum; bestLag = lag }
            }
            if (bestLag <= 0) return Reading(0.0, "—", 0, 0.0)
            val hz = rate.toDouble() / bestLag
            if (hz !in 60.0..1000.0) return Reading(0.0, "—", 0, 0.0)
            val midi = (69 + 12 * ln(hz / 440.0) / ln(2.0)).roundToInt()
            val exact = 440.0 * 2.0.pow((midi - 69) / 12.0)
            val cents = (1200 * ln(hz / exact) / ln(2.0)).roundToInt()
            return Reading(hz, names[Math.floorMod(midi, 12)] + (midi / 12 - 1), cents, (best / energy).coerceIn(0.0, 1.0))
        }
    }

    private inner class StudioView : View(this@MainActivity) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        var onToggle: (() -> Unit)? = null
        var recording = false
        private var reading = Reading(0.0, "—", 0, 0.0)
        private var wave = FloatArray(180)
        private val bg = Color.rgb(9, 13, 22)
        private val panel = Color.rgb(20, 28, 43)
        private val gold = Color.rgb(214, 168, 95)
        private val muted = Color.rgb(151, 165, 185)
        fun update(r: Reading, samples: FloatArray) {
            reading = r
            wave = FloatArray(180) { i ->
                val start = i * samples.size / 180
                var peak = 0f
                for (j in start until min(samples.size, start + max(1, samples.size / 180))) peak = max(peak, abs(samples[j]))
                peak
            }
            invalidate()
        }
        private fun text(c: Canvas, s: String, x: Float, y: Float, size: Float, color: Int, bold: Boolean = false) {
            p.color = color; p.textSize = size; p.typeface = if (bold) Typeface.create("sans-serif", Typeface.BOLD) else Typeface.create("sans-serif", Typeface.NORMAL)
            p.textAlign = Paint.Align.RIGHT; c.drawText(s, x, y, p)
        }
        private fun card(c: Canvas, top: Float, bottom: Float) {
            p.color = panel; c.drawRoundRect(RectF(24f, top, width-24f, bottom), 24f, 24f, p)
        }
        override fun onDraw(c: Canvas) {
            super.onDraw(c); c.drawColor(bg)
            val w = width.toFloat()
            text(c, "مقام ستوديو", w-32, 70f, 29f, Color.WHITE, true)
            text(c, "MAQAM STUDIO  •  محلّل صوتي", w-32, 103f, 12f, gold)
            card(c, 130f, 340f)
            text(c, "النغمة الحالية", w-48, 169f, 14f, muted)
            p.color = Color.WHITE; p.textSize = 58f; p.typeface = Typeface.DEFAULT_BOLD; p.textAlign = Paint.Align.CENTER
            c.drawText(reading.note, w/2, 244f, p)
            p.color = gold; p.textSize = 22f; p.textAlign = Paint.Align.CENTER
            c.drawText(if (reading.hz > 0) "%.1f Hz".format(reading.hz) else "— Hz", w/2, 284f, p)
            text(c, "انحراف النغمة: ${reading.cents} سنت", w-48, 322f, 13f, muted)
            card(c, 360f, 520f)
            text(c, "شكل الموجة الصوتية", w-48, 397f, 16f, Color.WHITE, true)
            val mid = 455f
            p.color = Color.rgb(49, 66, 91); p.strokeWidth = 1.5f
            c.drawLine(48f, mid, w-48, mid, p)
            p.color = gold; p.strokeWidth = 2.5f; p.strokeCap = Paint.Cap.ROUND
            val dx = (w-96f)/wave.size
            for (i in wave.indices) c.drawLine(48f+i*dx, mid-wave[i]*62, 48f+i*dx, mid+wave[i]*62, p)
            card(c, 540f, 680f)
            text(c, "تحليل الطبقة", w-48, 579f, 16f, Color.WHITE, true)
            text(c, "الثقة التقريبية", w-48, 620f, 13f, muted)
            text(c, "${(reading.confidence*100).roundToInt()}%", 100f, 620f, 15f, gold, true)
            text(c, "المدى الصوتي والمقامات: قيد التطوير", w-48, 657f, 13f, muted)
            val b = RectF(40f, height-116f, w-40f, height-48f)
            p.color = if (recording) Color.rgb(153, 56, 62) else gold
            c.drawRoundRect(b, 22f, 22f, p)
            p.color = Color.BLACK; p.textSize = 18f; p.typeface = Typeface.DEFAULT_BOLD; p.textAlign = Paint.Align.CENTER
            c.drawText(if (recording) "إيقاف التحليل الحي" else "ابدأ التحليل بالميكروفون", w/2, height-74f, p)
            text(c, "الإصدار الأول • تحليل طبقة الصوت", w-32, height-20f, 10f, muted)
        }
        override fun onTouchEvent(event: android.view.MotionEvent): Boolean {
            if (event.action == android.view.MotionEvent.ACTION_UP && event.y > height-140f) { onToggle?.invoke(); return true }
            return true
        }
    }
}
