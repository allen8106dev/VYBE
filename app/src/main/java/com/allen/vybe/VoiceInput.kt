package com.allen.vybe

import kotlin.math.abs
import kotlin.math.sqrt

/** 16 kHz mono PCM. Reduce low-frequency rumble before measuring the speech envelope. */
internal class VoiceInput {
    private var previous = 0f
    private var filtered = 0f
    private var gain = 1f
    private var floor = 24f

    var level = 0f
        private set
    fun process(samples: ShortArray, count: Int) {
        var start = 0
        while (start < count) {
            val end = minOf(start + 320, count)
            var power = 0f
            var peak = 1f
            for (i in start until end) {
                val raw = samples[i].toFloat()
                filtered = .955f * (filtered + raw - previous)
                previous = raw
                power += filtered * filtered
                peak = maxOf(peak, abs(filtered))
                samples[i] = filtered.coerceIn(-32768f, 32767f).toInt().toShort()
            }
            val rms = sqrt(power / (end - start))
            level = .6f * level + .4f * (rms / 2400f).coerceIn(0f, 1f)
            floor += (rms - floor) * (if (rms < floor) .1f else .003f)
            // Avoid boosting steady background noise or clipping a sudden loud syllable.
            val target = if (rms > maxOf(12f, floor * 1.45f)) (2200f / rms).coerceIn(1f, 6f) else 1f
            val limit = 31000f / peak
            val next = minOf(limit, gain + (target - gain) * (if (target > gain) .45f else .15f))
            gain = minOf(gain, limit)
            val step = (next - gain) / (end - start)
            for (i in start until end) {
                gain += step
                samples[i] = (samples[i] * gain).toInt().coerceIn(-32768, 32767).toShort()
            }
            start = end
        }
    }
}
