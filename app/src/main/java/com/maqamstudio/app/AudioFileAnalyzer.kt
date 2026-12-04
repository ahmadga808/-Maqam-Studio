package com.maqamstudio.app

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import kotlin.math.*

/** Offline PCM decoding and frame-by-frame YIN pitch analysis for Android-supported audio codecs. */
object AudioFileAnalyzer {
    data class NoteFrame(val timeSeconds: Double, val hz: Double, val note: String, val cents: Int, val confidence: Double)
    data class Result(val sampleRate: Int, val durationSeconds: Double, val waveform: FloatArray, val frames: List<NoteFrame>)

    private val names = arrayOf("دو","دو♯","ري","مي♭","مي","فا","فا♯","صول","صول♯","لا","سي♭","سي")

    fun analyze(context: Context, uri: Uri): Result {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            if (uri.scheme == "file") {
                extractor.setDataSource(uri.path!!)
            } else {
                extractor.setDataSource(context, uri, null)
            }
            var track = -1
            var format: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                val mime = f.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) { track = i; format = f; break }
            }
            require(track >= 0 && format != null) { "لم يتم العثور على مسار صوتي" }
            extractor.selectTrack(track)
            val mime = format!!.getString(MediaFormat.KEY_MIME)!!
            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(format, null, null, 0)
            codec.start()
            var sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var pcmFloat = false
            val samples = FloatAccumulator(sampleRate * 30)
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            while (!outputDone) {
                if (!inputDone) {
                    val inIndex = codec.dequeueInputBuffer(10000)
                    if (inIndex >= 0) {
                        val buffer = codec.getInputBuffer(inIndex)!!
                        val size = extractor.readSampleData(buffer, 0)
                        if (size < 0) {
                            codec.queueInputBuffer(inIndex, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(inIndex, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                when (val outIndex = codec.dequeueOutputBuffer(info, 10000)) {
                    MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val out = codec.outputFormat
                        sampleRate = out.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        channels = out.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        pcmFloat = if (out.containsKey(MediaFormat.KEY_PCM_ENCODING))
                            out.getInteger(MediaFormat.KEY_PCM_ENCODING) == 4 else false
                    }
                    MediaCodec.INFO_TRY_AGAIN_LATER -> Unit
                    else -> if (outIndex >= 0) {
                        val buffer = codec.getOutputBuffer(outIndex)!!.order(java.nio.ByteOrder.LITTLE_ENDIAN)
                        if (info.size > 0) {
                            buffer.position(info.offset)
                            buffer.limit(info.offset + info.size)
                            if (pcmFloat) {
                                while (buffer.remaining() >= 4) {
                                    var mono = 0f
                                    repeat(channels) { mono += buffer.float }
                                    samples.add((mono / channels).coerceIn(-1f, 1f))
                                }
                            } else {
                                while (buffer.remaining() >= channels * 2) {
                                    var mono = 0
                                    repeat(channels) { mono += buffer.short.toInt() }
                                    samples.add((mono.toFloat() / channels / 32768f).coerceIn(-1f, 1f))
                                }
                            }
                        }
                        outputDone = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                        codec.releaseOutputBuffer(outIndex, false)
                    }
                }
                require(samples.size < sampleRate * 60 * 5) { "الملف أطول من الحد التحليلي الحالي (5 دقائق) لتفادي استهلاك ذاكرة الهاتف" }
            }
            require(samples.size >= 4096) { "المقطع قصير جداً للتحليل" }
            val data = samples.toArray()
            val wave = waveform(data, 220)
            // Downsample by 4 for faster YIN analysis while retaining the original duration.
            val analysisRate = (sampleRate / 4).coerceAtLeast(1)
            val analysisData = FloatArray(data.size / 4) { index ->
                val p = index * 4
                (data[p] + data[p + 1] + data[p + 2] + data[p + 3]) * 0.25f
            }
            val frames = ArrayList<NoteFrame>()
            val window = 2048
            val hop = 2048
            var start = 0
            while (start + window <= analysisData.size) {
                val frame = analysisData.copyOfRange(start, start + window)
                val reading = yin(frame, analysisRate)
                if (reading.first > 0.0 && reading.third >= 0.55) {
                    val hz = reading.first
                    val midi = (69.0 + 12.0 * ln(hz / 440.0) / ln(2.0)).roundToInt()
                    val exact = 440.0 * 2.0.pow((midi - 69) / 12.0)
                    val cents = (1200.0 * ln(hz / exact) / ln(2.0)).roundToInt()
                    frames.add(NoteFrame(start.toDouble() / analysisRate, hz, names[Math.floorMod(midi,12)] + (midi / 12 - 1), cents, reading.third))
                }
                start += hop
            }
            return Result(sampleRate, data.size.toDouble() / sampleRate, wave, frames)
        } finally {
            try { codec?.stop() } catch (_: Exception) {}
            try { codec?.release() } catch (_: Exception) {}
            extractor.release()
        }
    }


    private class FloatAccumulator(initialCapacity: Int) {
        private var values = FloatArray(initialCapacity.coerceAtLeast(1024))
        var size: Int = 0
            private set
        fun add(value: Float) {
            if (size == values.size) values = values.copyOf(values.size * 2)
            values[size++] = value
        }
        fun toArray(): FloatArray = values.copyOf(size)
    }

    private fun waveform(data: FloatArray, buckets: Int): FloatArray = FloatArray(buckets) { b ->
        val from = b.toLong() * data.size / buckets
        val to = ((b + 1L) * data.size / buckets).coerceAtLeast(from + 1)
        var peak = 0f
        var i = from
        while (i < to && i < data.size) { peak = max(peak, abs(data[i.toInt()])); i++ }
        peak
    }

    private fun yin(x: FloatArray, rate: Int): Triple<Double, Int, Double> {
        val n = x.size
        val minLag = (rate / 1000).coerceAtLeast(2)
        val maxLag = min(rate / 65, n / 2)
        var energy = 0.0
        for (i in 0 until n - maxLag) energy += x[i] * x[i]
        if (energy / (n - maxLag) < 0.00001) return Triple(0.0, 0, 0.0)
        val diff = DoubleArray(maxLag + 1)
        for (lag in 1..maxLag) {
            var sum = 0.0
            for (i in 0 until n - maxLag) {
                val d = x[i].toDouble() - x[i + lag].toDouble()
                sum += d * d
            }
            diff[lag] = sum
        }
        val cmnd = DoubleArray(maxLag + 1)
        cmnd[0] = 1.0
        var running = 0.0
        for (lag in 1..maxLag) {
            running += diff[lag]
            cmnd[lag] = if (running > 0) diff[lag] * lag / running else 1.0
        }
        var candidate = -1
        var lag = minLag
        while (lag <= maxLag) {
            if (cmnd[lag] < 0.18) {
                while (lag < maxLag && cmnd[lag + 1] < cmnd[lag]) lag++
                candidate = lag
                break
            }
            lag++
        }
        if (candidate < 0) return Triple(0.0, 0, 0.0)
        val l = max(minLag, candidate - 1)
        val r = min(maxLag, candidate + 1)
        val a = cmnd[l]; val b = cmnd[candidate]; val c = cmnd[r]
        val den = a - 2 * b + c
        val offset = if (abs(den) > 1e-12) (0.5 * (a - c) / den).coerceIn(-0.5, 0.5) else 0.0
        val hz = rate / (candidate + offset)
        val confidence = (1.0 - b).coerceIn(0.0, 1.0)
        return if (hz in 60.0..1000.0) Triple(hz, candidate, confidence) else Triple(0.0, 0, 0.0)
    }
}
