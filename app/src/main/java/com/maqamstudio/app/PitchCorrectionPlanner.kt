package com.maqamstudio.app

import kotlin.math.*

/**
 * Builds a note-by-note correction map. This class does NOT render audio;
 * a duration-preserving DSP renderer must consume the returned targets.
 */
object PitchCorrectionPlanner {
    enum class Mode { SCALE_SNAP, TIMED_MELODY, CUSTOM_PITCH_SET }

    data class TimedTarget(
        val startSeconds: Double,
        val endSeconds: Double,
        /** Absolute MIDI pitch expressed in quarter-semitone steps (MIDI * 2). */
        val targetQuarterMidi: Int
    )

    data class Correction(
        val timeSeconds: Double,
        val sourceNote: String,
        val sourceHz: Double,
        val targetQuarterMidi: Int,
        val targetHz: Double,
        val shiftCents: Int,
        val confidence: Double
    )

    data class Plan(
        val mode: Mode,
        val label: String,
        val corrections: List<Correction>,
        val changedNotes: Int
    )

    private data class Scale(val name: String, val intervals: IntArray)

    private val scales = listOf(
        Scale("بيات", intArrayOf(0, 3, 6, 10, 14, 16, 20)),
        Scale("راست", intArrayOf(0, 4, 7, 10, 14, 18, 21)),
        Scale("حجاز", intArrayOf(0, 2, 8, 10, 14, 16, 22)),
        Scale("صبا", intArrayOf(0, 3, 6, 8, 12, 16, 20)),
        Scale("نهاوند", intArrayOf(0, 4, 6, 10, 14, 16, 22)),
        Scale("كرد", intArrayOf(0, 2, 6, 10, 14, 16, 20)),
        Scale("عجم", intArrayOf(0, 4, 8, 10, 14, 18, 22)),
        Scale("سيكاه", intArrayOf(0, 3, 7, 10, 14, 16, 20)),
        Scale("حجازكار", intArrayOf(0, 2, 8, 10, 14, 16, 20)),
        Scale("نكريز", intArrayOf(0, 4, 6, 10, 14, 16, 22))
    )

    fun scalePlan(
        frames: List<AudioFileAnalyzer.NoteFrame>,
        maqam: String,
        tonicQuarterClass: Int = 0,
        strengthPercent: Int = 100
    ): Plan {
        val scale = scales.firstOrNull { it.name == maqam }
            ?: throw IllegalArgumentException("المقام غير مدعوم في مخطط التصحيح")
        require(tonicQuarterClass in 0..23) { "درجة الأساس يجب أن تكون بين 0 و23" }
        val strength = strengthPercent.coerceIn(0, 100) / 100.0
        val allowed = scale.intervals.map { Math.floorMod(tonicQuarterClass + it, 24) }.toSet()
        val plan = frames.filter { it.timeSeconds.isFinite() && it.hz.isFinite() && it.hz > 0.0 && it.confidence.isFinite() && it.confidence >= 0.55 }.map { frame ->
            val sourceQuarterMidi = midiFromHz(frame.hz) * 2.0
            val sourceClass = Math.floorMod(sourceQuarterMidi.roundToInt(), 24)
            val targetClass = allowed.minByOrNull { circularDistance(sourceClass, it) } ?: sourceClass
            val octaveBase = floor(sourceQuarterMidi / 24.0).toInt() * 24
            val candidates = intArrayOf(octaveBase + targetClass, octaveBase + targetClass - 24, octaveBase + targetClass + 24)
            val nearest = candidates.minByOrNull { abs(it - sourceQuarterMidi) } ?: sourceQuarterMidi.roundToInt()
            val target = (sourceQuarterMidi + (nearest - sourceQuarterMidi) * strength).roundToInt()
            correction(frame, target)
        }
        return Plan(Mode.SCALE_SNAP, maqam, plan, plan.count { it.shiftCents != 0 })
    }

    fun timedMelodyPlan(
        frames: List<AudioFileAnalyzer.NoteFrame>,
        targets: List<TimedTarget>,
        strengthPercent: Int = 100
    ): Plan {
        require(targets.isNotEmpty()) { "أضف نغمة واحدة على الأقل إلى اللحن المرجعي" }
        require(targets.all { it.startSeconds.isFinite() && it.endSeconds.isFinite() && it.startSeconds >= 0.0 && it.endSeconds > it.startSeconds }) {
            "الفترات الزمنية للحن المرجعي غير صالحة"
        }
        val ordered = targets.sortedBy { it.startSeconds }
        require(ordered.zipWithNext().all { (a, b) -> a.endSeconds <= b.startSeconds }) {
            "فترات اللحن المرجعي متداخلة؛ اجعل كل نغمة تنتهي قبل بداية التالية"
        }
        val strength = strengthPercent.coerceIn(0, 100) / 100.0
        val plan = frames.filter { it.timeSeconds.isFinite() && it.hz.isFinite() && it.hz > 0.0 && it.confidence.isFinite() && it.confidence >= 0.55 }.mapNotNull { frame ->
            val target = ordered.firstOrNull {
                frame.timeSeconds >= it.startSeconds && frame.timeSeconds < it.endSeconds
            } ?: return@mapNotNull null
            val source = midiFromHz(frame.hz) * 2.0
            val blended = source + (target.targetQuarterMidi - source) * strength
            correction(frame, blended.roundToInt())
        }
        return Plan(Mode.TIMED_MELODY, "لحن مرجعي متسلسل زمنياً", plan, plan.count { it.shiftCents != 0 })
    }

    fun pitchSetPlan(
        frames: List<AudioFileAnalyzer.NoteFrame>,
        allowedQuarterMidiClasses: Set<Int>,
        strengthPercent: Int = 100
    ): Plan {
        require(allowedQuarterMidiClasses.isNotEmpty()) { "أدخل مجموعة طبقات مسموحة" }
        require(allowedQuarterMidiClasses.all { it in 0..23 }) { "قيم الطبقات يجب أن تكون بين 0 و23" }
        val strength = strengthPercent.coerceIn(0, 100) / 100.0
        val plan = frames.filter { it.timeSeconds.isFinite() && it.hz.isFinite() && it.hz > 0.0 && it.confidence.isFinite() && it.confidence >= 0.55 }.map { frame ->
            val source = midiFromHz(frame.hz) * 2.0
            val sourceClass = Math.floorMod(source.roundToInt(), 24)
            val targetClass = allowedQuarterMidiClasses.minByOrNull { circularDistance(sourceClass, it) }!!
            val octaveBase = floor(source / 24.0).toInt() * 24
            val candidates = intArrayOf(octaveBase + targetClass, octaveBase + targetClass - 24, octaveBase + targetClass + 24)
            val nearest = candidates.minByOrNull { abs(it - source) }!!
            correction(frame, (source + (nearest - source) * strength).roundToInt())
        }
        return Plan(Mode.CUSTOM_PITCH_SET, "مجموعة طبقات مخصصة", plan, plan.count { it.shiftCents != 0 })
    }

    /**
     * Replaces the target of the closest planned note event. The target is an
     * absolute MIDI pitch in quarter-semitone steps (MIDI * 2), not a class.
     * Returns the original plan unchanged when no event is within tolerance.
     */
    fun overrideAtTime(
        plan: Plan,
        timeSeconds: Double,
        targetQuarterMidi: Int,
        toleranceSeconds: Double = 0.25
    ): Plan {
        require(timeSeconds.isFinite() && toleranceSeconds.isFinite() && timeSeconds >= 0.0 && toleranceSeconds >= 0.0) {
            "الوقت وهامش المطابقة يجب أن يكونا غير سالبين"
        }
        if (plan.corrections.isEmpty()) return plan
        val index = plan.corrections.indices.minByOrNull {
            abs(plan.corrections[it].timeSeconds - timeSeconds)
        } ?: return plan
        val selected = plan.corrections[index]
        if (abs(selected.timeSeconds - timeSeconds) > toleranceSeconds) return plan

        val targetHz = 440.0 * 2.0.pow(((targetQuarterMidi / 2.0) - 69.0) / 12.0)
        val sourceMidi = midiFromHz(selected.sourceHz)
        val shiftCents = (((targetQuarterMidi / 2.0) - sourceMidi) * 100.0).roundToInt()
        val updated = selected.copy(
            targetQuarterMidi = targetQuarterMidi,
            targetHz = targetHz,
            shiftCents = shiftCents
        )
        val corrections = plan.corrections.toMutableList().also { it[index] = updated }
        return plan.copy(
            corrections = corrections,
            changedNotes = corrections.count { it.shiftCents != 0 }
        )
    }

    private fun correction(frame: AudioFileAnalyzer.NoteFrame, targetQuarterMidi: Int): Correction {
        val targetMidi = targetQuarterMidi / 2.0
        val targetHz = 440.0 * 2.0.pow((targetMidi - 69.0) / 12.0)
        val sourceQuarter = midiFromHz(frame.hz) * 2.0
        val cents = ((targetQuarterMidi - sourceQuarter) * 50.0).roundToInt()
        return Correction(frame.timeSeconds, frame.note, frame.hz, targetQuarterMidi, targetHz, cents, frame.confidence)
    }

    private fun midiFromHz(hz: Double): Double = 69.0 + 12.0 * ln(hz / 440.0) / ln(2.0)

    private fun circularDistance(a: Int, b: Int): Int {
        val d = abs(a - b) % 24
        return min(d, 24 - d)
    }
}
