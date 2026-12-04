package com.maqamstudio.app

import android.Manifest
import android.app.Activity
import android.content.Intent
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
            VoiceRange.reset()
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
                        val spectrum = Spectrum.analyze(x)
                        runOnUiThread { studio.update(result, x, spectrum) }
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

            // YIN difference function with cumulative mean normalized difference.
            val minLag = (rate / 1000).coerceAtLeast(2)
            val maxLag = min(rate / 65, n / 2)
            val windowSize = n - maxLag
            var energy = 0.0
            for (i in 0 until windowSize) {
                val v = input[i].toDouble()
                energy += v * v
            }
            if (energy / windowSize < 0.000012) return Reading(0.0, "صمت", 0, 0.0)

            val difference = DoubleArray(maxLag + 1)
            for (tau in 1..maxLag) {
                var sum = 0.0
                var i = 0
                while (i < windowSize) {
                    val delta = input[i].toDouble() - input[i + tau].toDouble()
                    sum += delta * delta
                    i++
                }
                difference[tau] = sum
            }

            val normalized = DoubleArray(maxLag + 1)
            normalized[0] = 1.0
            var running = 0.0
            for (tau in 1..maxLag) {
                running += difference[tau]
                normalized[tau] = if (running > 0.0) difference[tau] * tau / running else 1.0
            }

            val threshold = 0.18
            var candidate = -1
            var tau = minLag
            while (tau <= maxLag) {
                if (normalized[tau] < threshold) {
                    while (tau < maxLag && normalized[tau + 1] < normalized[tau]) tau++
                    candidate = tau
                    break
                }
                tau++
            }
            if (candidate < 0) {
                var bestValue = Double.POSITIVE_INFINITY
                for (lag in minLag..maxLag) {
                    if (normalized[lag] < bestValue) {
                        bestValue = normalized[lag]
                        candidate = lag
                    }
                }
                if (candidate < 0 || bestValue > 0.42) return Reading(0.0, "—", 0, 0.0)
            }

            val left = (candidate - 1).coerceAtLeast(minLag)
            val right = (candidate + 1).coerceAtMost(maxLag)
            val a = normalized[left]
            val b = normalized[candidate]
            val c = normalized[right]
            val denominator = a - 2.0 * b + c
            val adjustment = if (abs(denominator) > 1e-12) {
                (0.5 * (a - c) / denominator).coerceIn(-0.5, 0.5)
            } else 0.0
            val refinedLag = candidate + adjustment
            val hz = rate / refinedLag
            if (hz !in 60.0..1000.0) return Reading(0.0, "—", 0, 0.0)

            val midi = (69 + 12 * ln(hz / 440.0) / ln(2.0)).roundToInt()
            val exact = 440.0 * 2.0.pow((midi - 69) / 12.0)
            val cents = (1200 * ln(hz / exact) / ln(2.0)).roundToInt()
            val confidence = (1.0 - normalized[candidate]).coerceIn(0.0, 1.0)
            return Reading(hz, names[Math.floorMod(midi, 12)] + (midi / 12 - 1), cents, confidence)
        }
    }



    private object Spectrum {
        fun analyze(samples: FloatArray): FloatArray {
            val size = 2048
            val real = DoubleArray(size)
            val imag = DoubleArray(size)
            val offset = (samples.size - size).coerceAtLeast(0)
            for (i in 0 until size) {
                val sample = if (i + offset < samples.size) samples[i + offset].toDouble() else 0.0
                val window = 0.5 - 0.5 * cos(2.0 * PI * i / (size - 1))
                real[i] = sample * window
            }
            var j = 0
            for (i in 1 until size) {
                var bit = size shr 1
                while ((j and bit) != 0) { j = j xor bit; bit = bit shr 1 }
                j = j xor bit
                if (i < j) {
                    val temp = real[i]; real[i] = real[j]; real[j] = temp
                }
            }
            var length = 2
            while (length <= size) {
                val angle = -2.0 * PI / length
                val stepR = cos(angle)
                val stepI = sin(angle)
                var start = 0
                while (start < size) {
                    var wr = 1.0
                    var wi = 0.0
                    for (k in 0 until length / 2) {
                        val even = start + k
                        val odd = even + length / 2
                        val tr = wr * real[odd] - wi * imag[odd]
                        val ti = wr * imag[odd] + wi * real[odd]
                        real[odd] = real[even] - tr
                        imag[odd] = imag[even] - ti
                        real[even] += tr
                        imag[even] += ti
                        val nextR = wr * stepR - wi * stepI
                        wi = wr * stepI + wi * stepR
                        wr = nextR
                    }
                    start += length
                }
                length = length shl 1
            }
            return FloatArray(64) { index ->
                val bin = index + 1
                val magnitude = hypot(real[bin], imag[bin]) / (size / 2.0)
                (ln(1.0 + magnitude * 80.0) / ln(81.0)).toFloat().coerceIn(0f, 1f)
            }
        }
    }

    // 24 pitch classes per octave; one step equals 50 cents.
    private object MaqamAnalyzer {
        private data class Scale(val name: String, val steps: IntArray)
        private val noteNames = arrayOf(
            "دو", "دو ربع دييز", "دو دييز", "ري نصف بيمول", "ري", "ري ربع دييز",
            "مي بيمول", "مي ربع بيمول", "مي", "مي ربع دييز", "فا", "فا ربع دييز",
            "فا دييز", "صول نصف بيمول", "صول", "صول ربع دييز", "لا بيمول", "لا ربع بيمول",
            "لا", "لا ربع دييز", "سي بيمول", "سي ربع بيمول", "سي", "سي ربع دييز"
        )
        private val scales = listOf(
            Scale("بيات", intArrayOf(0,3,6,10,14,16,20)),
            Scale("راست", intArrayOf(0,4,7,10,14,18,21)),
            Scale("حجاز", intArrayOf(0,2,8,10,14,16,22)),
            Scale("صبا", intArrayOf(0,3,6,8,12,16,20)),
            Scale("نهاوند", intArrayOf(0,4,6,10,14,16,22)),
            Scale("كرد", intArrayOf(0,2,6,10,14,16,20)),
            Scale("عجم", intArrayOf(0,4,8,10,14,18,22)),
            Scale("سيكاه", intArrayOf(0,3,7,10,14,16,20)),
            Scale("حجازكار", intArrayOf(0,2,8,10,14,16,20)),
            Scale("نكريز", intArrayOf(0,4,6,10,14,16,22))
        )
        private val history = ArrayDeque<Pair<Int, Double>>()
        private const val HISTORY_LIMIT = 100

        fun add(reading: Reading): String {
            if (reading.hz <= 0.0 || reading.confidence < 0.18) return currentLabel()
            val midi = 69.0 + 12.0 * ln(reading.hz / 440.0) / ln(2.0)
            val bin = Math.floorMod((midi * 2.0).roundToInt(), 24)
            history.addLast(bin to reading.confidence.coerceIn(0.0, 1.0))
            while (history.size > HISTORY_LIMIT) history.removeFirst()
            return currentLabel()
        }

        private fun currentLabel(): String {
            if (history.size < 12) return "اجمع نغمات أكثر…"
            val histogram = DoubleArray(24)
            for ((note, weight) in history) histogram[note] += weight
            val total = histogram.sum()
            if (total < 3.0) return "إشارة غير كافية"
            var bestScore = -1.0
            var bestName = ""
            var bestRoot = 0
            for (scale in scales) for (root in 0 until 24) {
                var score = 0.0
                for (note in 0 until 24) {
                    if (histogram[note] == 0.0) continue
                    var nearest = 24
                    for (step in scale.steps) {
                        val raw = abs(note - (root + step) % 24)
                        nearest = min(nearest, min(raw, 24 - raw))
                    }
                    score += histogram[note] * exp(-(nearest * nearest) / (2.0 * 1.35 * 1.35))
                }
                val normalized = score / total
                if (normalized > bestScore) {
                    bestScore = normalized
                    bestName = scale.name
                    bestRoot = root
                }
            }
            if (bestScore < 0.48) return "لم يُحسم المقام بعد"
            return "$bestName على ${noteNames[bestRoot]}  •  ${(bestScore * 100).roundToInt()}٪"
        }
    }

    // Tracks the observed vocal span during the current live-analysis session.
    private object VoiceRange {
        private val names = arrayOf(
            "دو", "دو ربع دييز", "دو دييز", "ري نصف بيمول", "ري", "ري ربع دييز",
            "مي بيمول", "مي ربع بيمول", "مي", "مي ربع دييز", "فا", "فا ربع دييز",
            "فا دييز", "صول نصف بيمول", "صول", "صول ربع دييز", "لا بيمول", "لا ربع بيمول",
            "لا", "لا ربع دييز", "سي بيمول", "سي ربع بيمول", "سي", "سي ربع دييز"
        )
        private var low = Int.MAX_VALUE
        private var high = Int.MIN_VALUE
        @Synchronized fun reset() { low = Int.MAX_VALUE; high = Int.MIN_VALUE }
        @Synchronized fun add(r: Reading): String {
            if (r.hz <= 0.0 || r.confidence < 0.28) return label()
            val midi = 69.0 + 12.0 * ln(r.hz / 440.0) / ln(2.0)
            val step = (midi * 2.0).roundToInt()
            low = min(low, step)
            high = max(high, step)
            return label()
        }
        private fun note(step: Int): String =
            names[Math.floorMod(step, 24)] + if (Math.floorMod(step, 2) == 1) " (ربع)" else ""
        @Synchronized fun label(): String =
            if (low == Int.MAX_VALUE) "المدى الصوتي: بانتظار نغمات واضحة"
            else "المدى المرصود: ${note(low)} — ${note(high)}"
    }

    private inner class StudioView : View(this@MainActivity) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        var onToggle: (() -> Unit)? = null
        var recording = false
        private var reading = Reading(0.0, "—", 0, 0.0)
        private var maqam = "ابدأ التحليل لاكتشاف المقام"
        private var voiceRange = "المدى الصوتي: بانتظار نغمات واضحة"
        private var wave = FloatArray(180)
        private var spectrum = FloatArray(64)
        private val bg = Color.rgb(9, 13, 22)
        private val panel = Color.rgb(20, 28, 43)
        private val gold = Color.rgb(214, 168, 95)
        private val muted = Color.rgb(151, 165, 185)
        fun update(r: Reading, samples: FloatArray, spectrumData: FloatArray) {
            reading = r
            spectrum = spectrumData
            maqam = MaqamAnalyzer.add(r)
            voiceRange = VoiceRange.add(r)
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
            card(c, 360f, 550f)
            text(c, "شكل الموجة الصوتية", w-48, 397f, 16f, Color.WHITE, true)
            val mid = 455f
            p.color = Color.rgb(49, 66, 91); p.strokeWidth = 1.5f
            c.drawLine(48f, mid, w-48, mid, p)
            p.color = gold; p.strokeWidth = 2.5f; p.strokeCap = Paint.Cap.ROUND
            val dx = (w-96f)/wave.size
            for (i in wave.indices) c.drawLine(48f+i*dx, mid-wave[i]*42, 48f+i*dx, mid+wave[i]*42, p)
            text(c, "الطيف الترددي المباشر FFT", w-48, 520f, 12f, Color.WHITE, true)
            val specBase = 540f
            val specWidth = (w - 96f) / spectrum.size
            p.color = gold
            for (i in spectrum.indices) {
                val bar = spectrum[i] * 30f
                val left = 48f + i * specWidth
                c.drawRect(left, specBase - bar, left + max(1f, specWidth - 2f), specBase, p)
            }
            card(c, 570f, 770f)
            text(c, "تحليل الطبقة", w-48, 609f, 16f, Color.WHITE, true)
            text(c, "الثقة التقريبية: ${(reading.confidence*100).roundToInt()}٪", w-48, 640f, 12f, muted)
            text(c, voiceRange, w-48, 675f, 12f, gold, true)
            text(c, "تحليل المقام العربي", w-48, 710f, 13f, Color.WHITE, true)
            p.color = gold; p.textSize = 14f; p.typeface = Typeface.DEFAULT_BOLD; p.textAlign = Paint.Align.RIGHT
            c.drawText(maqam, w-48, 738f, p)
            text(c, "تمييز أرباع الأصوات • خطوة 50 سنت", w-48, 758f, 10f, muted)
            val edit = RectF(40f, height-204f, w-40f, height-132f)
            p.color = panel
            c.drawRoundRect(edit, 20f, 20f, p)
            p.color = Color.WHITE; p.textSize = 16f; p.typeface = Typeface.DEFAULT_BOLD; p.textAlign = Paint.Align.CENTER
            c.drawText("تحميل ملف للتحليل والتحرير • WAV / MP3", w/2, height-160f, p)
            val b = RectF(40f, height-116f, w-40f, height-48f)
            p.color = if (recording) Color.rgb(153, 56, 62) else gold
            c.drawRoundRect(b, 22f, 22f, p)
            p.color = Color.BLACK; p.textSize = 18f; p.typeface = Typeface.DEFAULT_BOLD; p.textAlign = Paint.Align.CENTER
            c.drawText(if (recording) "إيقاف التحليل الحي" else "ابدأ التحليل بالميكروفون", w/2, height-74f, p)
            text(c, "الإصدار 0.12.0 • تحليل الجملة اللحنية وتحرير النغمات", w-32, height-20f, 10f, muted)
        }
        override fun onTouchEvent(event: android.view.MotionEvent): Boolean {
            if (event.action == android.view.MotionEvent.ACTION_UP && event.y > height-220f && event.y < height-126f) {
                context.startActivity(Intent(context, AudioPitchEditorActivity::class.java)); return true
            }
            if (event.action == android.view.MotionEvent.ACTION_UP && event.y > height-126f) { onToggle?.invoke(); return true }
            return true
        }
    }
}
