package com.maqamstudio.app

import kotlin.math.*

/**
 * Phrase-level maqam estimator. It scores ordered note events, duration, scale fit,
 * melodic motion and cadence; it is still an estimate, not a trained taqsim classifier.
 */
object MaqamPhraseAnalyzer {
    data class Result(val name: String, val tonic: String, val confidence: Int, val noteCount: Int, val message: String)
    private data class Scale(val name: String, val steps: IntArray)
    private data class Event(val pitch: Int, val duration: Double)
    private val names = arrayOf(
        "دو","دو ربع دييز","دو دييز","ري نصف بيمول","ري","ري ربع دييز",
        "مي بيمول","مي ربع بيمول","مي","مي ربع دييز","فا","فا ربع دييز",
        "فا دييز","صول نصف بيمول","صول","صول ربع دييز","لا بيمول","لا ربع بيمول",
        "لا","لا ربع دييز","سي بيمول","سي ربع بيمول","سي","سي ربع دييز"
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

    fun analyze(frames: List<AudioFileAnalyzer.NoteFrame>): Result {
        if (frames.size < 8) return Result("غير محسوم", "—", 0, frames.size, "يلزم تسجيل جملة لحنية أطول")
        val events = ArrayList<Event>()
        for (i in frames.indices) {
            val f = frames[i]
            if (f.confidence < 0.55 || f.hz <= 0.0) continue
            val midi = 69.0 + 12.0 * ln(f.hz / 440.0) / ln(2.0)
            val pitch = Math.floorMod((midi * 2.0).roundToInt(), 24)
            val end = if (i + 1 < frames.size) frames[i + 1].timeSeconds else f.timeSeconds + 0.09
            val duration = (end - f.timeSeconds).coerceIn(0.04, 0.5)
            if (events.isNotEmpty() && events.last().pitch == pitch) {
                val old = events.removeAt(events.lastIndex)
                events.add(Event(pitch, old.duration + duration))
            } else events.add(Event(pitch, duration))
        }
        if (events.size < 6) return Result("غير محسوم", "—", 0, events.size, "النغمات المستقرة غير كافية لتحديد المسار اللحني")
        val totalDuration = events.sumOf { it.duration }.coerceAtLeast(0.01)
        var best = -1.0
        var second = -1.0
        var bestName = ""
        var bestRoot = 0
        for (scale in scales) for (root in 0 until 24) {
            var fit = 0.0
            val degrees = BooleanArray(24)
            for (e in events) {
                val degree = nearestDegree(e.pitch, root, scale.steps)
                degrees[degree] = true
                val distance = circularDistance(e.pitch, (root + degree) % 24)
                fit += e.duration * exp(-(distance * distance) / (2.0 * 1.1 * 1.1))
            }
            val coverage = degrees.count { it }.toDouble() / scale.steps.size
            val finalPitch = events.last().pitch
            val finalDistance = circularDistance(finalPitch, root)
            val cadence = if (finalDistance == 0) 0.14 else if (finalDistance <= 1) 0.07 else 0.0
            var motionFit = 0.0
            var motionWeight = 0.0
            for (i in 1 until events.size) {
                val interval = abs(signedInterval(events[i].pitch - events[i - 1].pitch))
                if (interval <= 8) {
                    motionFit += if (nearestDistance(events[i].pitch, root, scale.steps) <= 1) 1.0 else 0.0
                    motionWeight++
                }
            }
            val score = 0.68 * (fit / totalDuration) + 0.20 * coverage + 0.08 * (if (motionWeight > 0) motionFit / motionWeight else 0.0) + cadence
            if (score > best) { second = best; best = score; bestName = scale.name; bestRoot = root }
            else if (score > second) second = score
        }
        val confidence = (((best * 0.72 + max(0.0, best - second) * 0.8) * 100).roundToInt()).coerceIn(0, 96)
        if (best < 0.48 || confidence < 42) return Result("غير محسوم", names[bestRoot], confidence, events.size, "المسار لا يطابق مقاماً واحداً بثقة كافية")
        return Result(bestName, names[bestRoot], confidence, events.size, "تقدير مبني على تسلسل النغمات ومددها ونهاية الجملة")
    }

    private fun nearestDegree(pitch: Int, root: Int, steps: IntArray): Int {
        var bestDegree = steps[0]
        var bestDistance = 25
        for (step in steps) {
            val target = (root + step) % 24
            val d = circularDistance(pitch, target)
            if (d < bestDistance) { bestDistance = d; bestDegree = step }
        }
        return bestDegree
    }
    private fun nearestDistance(pitch: Int, root: Int, steps: IntArray): Int =
        steps.minOf { circularDistance(pitch, (root + it) % 24) }
    private fun circularDistance(a: Int, b: Int): Int {
        val d = abs(a - b) % 24
        return min(d, 24 - d)
    }
    private fun signedInterval(value: Int): Int {
        val v = Math.floorMod(value, 24)
        return if (v > 12) v - 24 else v
    }
}
