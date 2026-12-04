package com.maqamstudio.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class WsolaTimeStretcherTest {
    @Test
    fun outputHasExactRequestedDuration() {
        val input = FloatArray(24000) { i -> sin(2.0 * PI * 440.0 * i / 24000.0).toFloat() }
        val output = WsolaTimeStretcher.stretch(input, 1.25, 30000)
        assertEquals(30000, output.size)
        assertTrue(output.any { kotlin.math.abs(it) > 0.1f })
    }

    @Test
    fun stretchKeepsApproximateToneFrequency() {
        val sampleRate = 24000
        val frequency = 440.0
        val input = FloatArray(sampleRate) { i ->
            sin(2.0 * PI * frequency * i / sampleRate).toFloat()
        }
        val output = WsolaTimeStretcher.stretch(input, 1.2, (input.size * 1.2).toInt())
        val from = sampleRate / 3
        val until = output.size * 2 / 3
        var crossings = 0
        for (i in from + 1 until until) {
            if (output[i - 1] <= 0f && output[i] > 0f) crossings++
        }
        val measured = crossings.toDouble() * sampleRate / (until - from)
        assertTrue("measured frequency=$measured", kotlin.math.abs(measured - frequency) < 45.0)
    }

    @Test
    fun rejectsUnsupportedStretchRatios() {
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
            WsolaTimeStretcher.stretch(floatArrayOf(0f, 1f), 2.5, 8)
        }
    }
}
