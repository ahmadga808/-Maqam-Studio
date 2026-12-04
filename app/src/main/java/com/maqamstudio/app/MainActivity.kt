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
        private val bg = Color.rgb(8, 12, 20)
        private val panel = Color.rgb(19, 27, 41)
        private val panel2 = Color.rgb(25, 35, 52)
        private val gold = Color.rgb(222, 177, 105)
        private val muted = Color.rgb(145, 160, 181)
        private val white = Color.rgb(245, 247, 251)
        private val density = resources.displayMetrics.density
        private var scrollY = 0f
        private var downY = 0f
        private var lastY = 0f
        private var dragging = false
        private val contentHeight = 1110f

        fun update(r: Reading, samples: FloatArray, spectrumData: FloatArray) {
            reading = r
            spectrum = spectrumData
            maqam = MaqamAnalyzer.add(r)
            voiceRange = VoiceRange.add(r)
            wave = FloatArray(180) { i ->
                val from = i * samples.size / 180
                var peak = 0f
                for (j in from until min(samples.size, from + max(1, samples.size / 180))) peak = max(peak, abs(samples[j]))
                peak
            }
            invalidate()
        }

        private fun rounded(c: Canvas, left: Float, top: Float, right: Float, bottom: Float, color: Int, radius: Float = 22f) {
            p.color = color
            p.style = Paint.Style.FILL
            c.drawRoundRect(RectF(left, top, right, bottom), radius, radius, p)
        }

        private fun label(c: Canvas, value: String, x: Float, y: Float, size: Float, color: Int = white, bold: Boolean = false, align: Paint.Align = Paint.Align.RIGHT) {
            p.color = color
            p.textSize = size
            p.textAlign = align
            p.typeface = Typeface.create(if (bold) "sans-serif" else "sans-serif", if (bold) Typeface.BOLD else Typeface.NORMAL)
            c.drawText(value, x, y, p)
        }

        private fun card(c: Canvas, left: Float, top: Float, right: Float, bottom: Float) {
            rounded(c, left, top, right, bottom, panel)
            p.color = Color.argb(34, 222, 177, 105)
            p.style = Paint.Style.STROKE
            p.strokeWidth = 1f
            c.drawRoundRect(RectF(left, top, right, bottom), 22f, 22f, p)
            p.style = Paint.Style.FILL
        }

        private fun logo(c: Canvas, cx: Float, cy: Float) {
            p.color = gold
            p.style = Paint.Style.STROKE
            p.strokeWidth = 2.5f
            c.drawCircle(cx, cy, 23f, p)
            c.drawArc(RectF(cx - 14f, cy - 14f, cx + 14f, cy + 14f), 205f, 130f, false, p)
            p.style = Paint.Style.FILL
            c.drawCircle(cx - 5f, cy + 6f, 4.5f, p)
            p.strokeWidth = 3f
            p.strokeCap = Paint.Cap.ROUND
            c.drawLine(cx - 1f, cy + 5f, cx + 5f, cy - 13f, p)
            c.drawLine(cx + 5f, cy - 13f, cx + 14f, cy - 9f, p)
            p.style = Paint.Style.FILL
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val c = canvas
            c.drawColor(bg)
            c.save()
            c.scale(density, density)
            val w = width / density
            val h = height / density
            val maxScroll = (contentHeight - h + 18f).coerceAtLeast(0f)
            scrollY = scrollY.coerceIn(0f, maxScroll)
            c.translate(0f, -scrollY)

            // Brand header
            logo(c, w - 48f, 48f)
            label(c, "مقام ستوديو", w - 84f, 43f, 25f, white, true)
            label(c, "MAQAM STUDIO  /  AUDIO WORKSPACE", w - 84f, 66f, 9f, gold, true)
            rounded(c, 24f, 88f, w - 24f, 91f, Color.rgb(39, 49, 65), 2f)
            rounded(c, 24f, 88f, 24f + (w - 48f) * 0.38f, 91f, gold, 2f)

            // Main pitch display
            card(c, 20f, 112f, w - 20f, 326f)
            label(c, "المحلّل الصوتي المباشر", w - 40f, 143f, 14f, muted, true)
            rounded(c, 36f, 158f, 112f, 181f, Color.rgb(48, 57, 70), 12f)
            label(c, if (recording) "LIVE" else "READY", 74f, 173f, 10f, if (recording) Color.rgb(255, 115, 111) else gold, true, Paint.Align.CENTER)
            label(c, "النغمة المكتشفة", w - 40f, 187f, 12f, muted)
            label(c, reading.note, w / 2f, 253f, 62f, white, true, Paint.Align.CENTER)
            label(c, if (reading.hz > 0) "%.2f Hz".format(reading.hz) else "— Hz", w / 2f, 286f, 20f, gold, true, Paint.Align.CENTER)
            val centsText = if (reading.cents > 0) "+${reading.cents}" else "${reading.cents}"
            label(c, "انحراف النغمة  $centsText سنت", w - 40f, 312f, 11f, muted)

            // Waveform
            card(c, 20f, 344f, w - 20f, 520f)
            label(c, "الموجة الصوتية", w - 40f, 377f, 15f, white, true)
            label(c, "LIVE INPUT", 40f, 377f, 9f, gold, true, Paint.Align.LEFT)
            val mid = 443f
            p.color = Color.rgb(48, 61, 80); p.strokeWidth = 1f
            c.drawLine(40f, mid, w - 40f, mid, p)
            p.color = gold; p.strokeWidth = 2f; p.strokeCap = Paint.Cap.ROUND
            val dx = (w - 80f) / wave.size
            for (i in wave.indices) {
                val amp = wave[i] * 43f
                val x = 40f + i * dx
                c.drawLine(x, mid - amp, x, mid + amp, p)
            }
            label(c, "الطيف الترددي  •  FFT", w - 40f, 493f, 11f, muted)
            val base = 507f
            val sw = (w - 80f) / spectrum.size
            p.color = Color.rgb(111, 153, 183)
            for (i in spectrum.indices) {
                val bar = spectrum[i] * 25f
                val x = 40f + i * sw
                c.drawRoundRect(x, base - bar, x + max(1.2f, sw - 2f), base, 2f, 2f, p)
            }

            // Vocal analysis
            card(c, 20f, 538f, w - 20f, 686f)
            label(c, "تحليل الصوت البشري", w - 40f, 572f, 15f, white, true)
            label(c, "الثقة في اكتشاف النغمة", w - 40f, 606f, 11f, muted)
            label(c, "${(reading.confidence * 100).roundToInt()}٪", 48f, 606f, 13f, gold, true, Paint.Align.LEFT)
            rounded(c, 40f, 618f, w - 40f, 624f, Color.rgb(43, 53, 70), 3f)
            rounded(c, 40f, 618f, 40f + (w - 80f) * reading.confidence.toFloat().coerceIn(0f, 1f), 624f, gold, 3f)
            label(c, voiceRange, w - 40f, 657f, 11f, muted)

            // Maqam summary
            card(c, 20f, 704f, w - 20f, 824f)
            label(c, "المقام العربي", w - 40f, 738f, 15f, white, true)
            label(c, maqam, w - 40f, 773f, 14f, gold, true)
            label(c, "تحليل تقريبي للنغمات المتتابعة • أرباع الصوت 50 سنت", w - 40f, 801f, 9f, muted)

            // Actions
            label(c, "مساحة العمل", w - 24f, 866f, 15f, white, true)
            rounded(c, 20f, 884f, w - 20f, 956f, panel2, 17f)
            label(c, "استيراد ملف صوتي", w - 42f, 915f, 15f, white, true)
            label(c, "WAV / MP3  •  تحليل وتحرير", w - 42f, 937f, 10f, muted)
            label(c, "＋", 48f, 927f, 25f, gold, true, Paint.Align.CENTER)
            rounded(c, 20f, 970f, w - 20f, 1044f, if (recording) Color.rgb(139, 54, 61) else gold, 18f)
            label(c, if (recording) "إيقاف التحليل المباشر" else "ابدأ التحليل بالميكروفون", w / 2f, 1015f, 15f, if (recording) white else Color.rgb(20, 23, 29), true, Paint.Align.CENTER)
            label(c, "الإصدار 0.15.1  •  استوديو صوتي محلي", w / 2f, 1080f, 9f, muted, false, Paint.Align.CENTER)
            c.restore()
        }

        override fun onTouchEvent(event: android.view.MotionEvent): Boolean {
            val y = event.y / density
            when (event.action) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    downY = y
                    lastY = y
                    dragging = false
                    return true
                }
                android.view.MotionEvent.ACTION_MOVE -> {
                    val delta = lastY - y
                    if (kotlin.math.abs(y - downY) > 5f) dragging = true
                    if (dragging) {
                        scrollY = (scrollY + delta).coerceIn(0f, (contentHeight - height / density + 18f).coerceAtLeast(0f))
                        invalidate()
                    }
                    lastY = y
                    return true
                }
                android.view.MotionEvent.ACTION_UP -> {
                    if (!dragging) {
                        val contentY = y + scrollY
                        if (contentY in 884f..956f) {
                            context.startActivity(Intent(context, AudioPitchEditorActivity::class.java))
                        } else if (contentY in 970f..1044f) {
                            onToggle?.invoke()
                        }
                        performClick()
                    }
                    return true
                }
            }
            return true
        }

        override fun performClick(): Boolean {
            super.performClick()
            return true
        }
    }
}
