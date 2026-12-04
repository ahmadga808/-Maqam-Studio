package com.maqamstudio.app

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * WSOLA time stretcher for mono PCM.
 *
 * The caller supplies audio that has already been resampled to the desired
 * pitch. WSOLA then changes its duration while approximately preserving that
 * resampled pitch. This is a DSP building block; it is not yet connected to
 * the editor's export path.
 */
internal object WsolaTimeStretcher {
    fun stretch(
        input: FloatArray,
        stretchRatio: Double,
        outputLength: Int,
        windowSize: Int = 1024,
        synthesisHop: Int = 768,
        searchRadius: Int = 128
    ): FloatArray {
        require(stretchRatio.isFinite() && stretchRatio in 0.5..2.0) {
            "نسبة تمديد الزمن يجب أن تكون بين 0.5 و2.0"
        }
        require(outputLength >= 0)
        if (outputLength == 0) return FloatArray(0)
        if (input.isEmpty()) return FloatArray(outputLength)
        require(windowSize >= 128 && synthesisHop in 1 until windowSize)
        require(searchRadius >= 0)

        val overlap = windowSize - synthesisHop
        val output = DoubleArray(outputLength)
        val weights = DoubleArray(outputLength)
        val firstCount = min(windowSize, min(input.size, outputLength))
        for (i in 0 until firstCount) {
            val w = if (i < overlap) (i + 1.0) / (overlap + 1.0) else 1.0
            output[i] += input[i] * w
            weights[i] += w
        }

        var synthesisPosition = synthesisHop
        while (synthesisPosition < outputLength) {
            val expected = (synthesisPosition / stretchRatio).roundToInt()
            val minCandidate = max(0, expected - searchRadius)
            val maxCandidate = min(input.size - 1, expected + searchRadius)
            val candidate = findBestCandidate(
                input, output, weights, synthesisPosition,
                minCandidate, maxCandidate, overlap
            )
            val count = min(windowSize, min(input.size - candidate, outputLength - synthesisPosition))
            if (count <= 0) break
            for (i in 0 until count) {
                val destination = synthesisPosition + i
                val w = if (i < overlap) (i + 1.0) / (overlap + 1.0) else 1.0
                output[destination] += input[candidate + i] * w
                weights[destination] += w
            }
            synthesisPosition += synthesisHop
        }

        return FloatArray(outputLength) { i ->
            if (weights[i] > 1e-12) (output[i] / weights[i]).toFloat() else 0f
        }
    }

    private fun findBestCandidate(
        input: FloatArray,
        output: DoubleArray,
        weights: DoubleArray,
        synthesisPosition: Int,
        minCandidate: Int,
        maxCandidate: Int,
        overlap: Int
    ): Int {
        if (minCandidate >= maxCandidate || overlap <= 0) return minCandidate
        val count = min(overlap, min(output.size - synthesisPosition, input.size - minCandidate))
        if (count <= 8) return minCandidate

        var best = minCandidate
        var bestScore = Double.NEGATIVE_INFINITY
        for (candidate in minCandidate..maxCandidate) {
            if (candidate + count > input.size) continue
            var dot = 0.0
            var outEnergy = 0.0
            var inEnergy = 0.0
            for (i in 0 until count) {
                val w = weights[synthesisPosition + i]
                if (w <= 1e-12) continue
                val a = output[synthesisPosition + i] / w
                val b = input[candidate + i].toDouble()
                dot += a * b
                outEnergy += a * a
                inEnergy += b * b
            }
            val score = dot / sqrt(max(1e-18, outEnergy * inEnergy))
            if (score > bestScore) {
                bestScore = score
                best = candidate
            }
        }
        return best
    }
}
