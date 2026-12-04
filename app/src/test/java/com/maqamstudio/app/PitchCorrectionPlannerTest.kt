package com.maqamstudio.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PitchCorrectionPlannerTest {
    private fun frame(time: Double, midi: Double, confidence: Double = 0.95): AudioFileAnalyzer.NoteFrame {
        val hz = 440.0 * Math.pow(2.0, (midi - 69.0) / 12.0)
        return AudioFileAnalyzer.NoteFrame(time, hz, "test", 0, confidence)
    }

    @Test
    fun scalePlanSnapsToNearestAllowedQuarterTone() {
        val plan = PitchCorrectionPlanner.scalePlan(
            listOf(frame(0.2, 61.0)), "راست", tonicQuarterClass = 0, strengthPercent = 100
        )
        assertEquals(PitchCorrectionPlanner.Mode.SCALE_SNAP, plan.mode)
        assertEquals(120, plan.corrections.single().targetQuarterMidi)
        assertEquals(-100, plan.corrections.single().shiftCents)
    }

    @Test
    fun customPitchSetSupportsQuarterToneTargets() {
        val plan = PitchCorrectionPlanner.pitchSetPlan(
            listOf(frame(0.2, 60.0)), setOf(1), strengthPercent = 100
        )
        assertEquals(PitchCorrectionPlanner.Mode.CUSTOM_PITCH_SET, plan.mode)
        assertEquals(121, plan.corrections.single().targetQuarterMidi)
        assertEquals(50, plan.corrections.single().shiftCents)
    }

    @Test
    fun timedMelodyUsesOnlyMatchingTimeRange() {
        val plan = PitchCorrectionPlanner.timedMelodyPlan(
            listOf(frame(0.25, 60.0), frame(1.25, 60.0)),
            listOf(PitchCorrectionPlanner.TimedTarget(0.0, 1.0, 121))
        )
        assertEquals(PitchCorrectionPlanner.Mode.TIMED_MELODY, plan.mode)
        assertEquals(1, plan.corrections.size)
        assertEquals(121, plan.corrections.single().targetQuarterMidi)
    }

    @Test
    fun timedMelodyRejectsOverlappingTargets() {
        val targets = listOf(
            PitchCorrectionPlanner.TimedTarget(0.0, 1.0, 120),
            PitchCorrectionPlanner.TimedTarget(0.9, 1.5, 122)
        )
        assertThrows(IllegalArgumentException::class.java) {
            PitchCorrectionPlanner.timedMelodyPlan(listOf(frame(0.5, 60.0)), targets)
        }
    }

    @Test
    fun manualOverrideChangesOnlyMatchingEvent() {
        val original = PitchCorrectionPlanner.timedMelodyPlan(
            listOf(frame(0.5, 60.0)),
            listOf(PitchCorrectionPlanner.TimedTarget(0.0, 1.0, 120))
        )
        val updated = PitchCorrectionPlanner.overrideAtTime(original, 0.5, 121, 0.01)
        assertEquals(121, updated.corrections.single().targetQuarterMidi)
        assertEquals(1, updated.changedNotes)
        assertTrue(updated.corrections.single().targetHz > original.corrections.single().targetHz)
        val unchanged = PitchCorrectionPlanner.overrideAtTime(original, 4.0, 121, 0.01)
        assertEquals(original, unchanged)
    }

    @Test
    fun invalidPitchFramesAreIgnored() {
        val invalid = AudioFileAnalyzer.NoteFrame(Double.NaN, -1.0, "bad", 0, 0.99)
        val lowConfidence = frame(0.3, 60.0, 0.2)
        val plan = PitchCorrectionPlanner.pitchSetPlan(listOf(invalid, lowConfidence), setOf(0))
        assertTrue(plan.corrections.isEmpty())
        assertFalse(plan.changedNotes > 0)
    }
}
