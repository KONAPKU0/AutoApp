package com.konpaku.autoapp

/** Energy preferences are local. Temperatures use Android's tenths of a degree Celsius. */
internal const val ADAPTIVE_POLL = "adaptivePoll"
internal const val POWER_ALERTS = "powerAlerts"
internal const val LOW_BATTERY = "powerLowPercent"
internal const val HIGH_TEMPERATURE = "powerHighCelsius"
internal val lowLevels = listOf(10,15,20)
internal val heatLevels = listOf(40,42,45)

internal data class PowerReading(
    val percent: Int?, val temperature: Int?, val plugged: Boolean, val systemHot: Boolean,
) {
    fun summary(): String = listOfNotNull(
        percent?.let { if (plugged) "已接电源 $it%" else "电量 $it%" },
        temperature?.let { "电池 ${it / 10f} ℃" },
    ).joinToString(" · ")
}

internal data class PowerAlert(val low: Boolean, val hot: Boolean, val draining: Boolean) {
    val message get() = listOfNotNull(
        "设备温度偏高".takeIf { hot }, "电量偏低".takeIf { low }, "近期耗电较快".takeIf { draining }
    ).joinToString(" · ")
}

/** A sliding ten-minute window; an invalid reading, charging or a long suspension resets it. */
internal class PowerHistory {
    private data class Sample(val time: Long, val percent: Int)
    private val samples = ArrayDeque<Sample>()
    internal val sampleCount: Int get() = samples.size

    fun update(now: Long, reading: PowerReading, low: Int, hot: Int): PowerAlert {
        val level = reading.percent?.takeIf { it in 0..100 }
        val last = samples.lastOrNull()
        if (level == null || reading.plugged || last != null &&
            (now < last.time || now - last.time > 150_000L || level > last.percent)) samples.clear()
        var draining = false
        if (level != null && !reading.plugged) {
            while (samples.isNotEmpty() && now - samples.first().time > 660_000L) samples.removeFirst()
            if (samples.isEmpty() || now - samples.last().time >= 60_000L) samples.addLast(Sample(now,level))
            val start = samples.first()
            draining = now - start.time >= 600_000L && start.percent - level >= 5
        }
        return PowerAlert(
            low = !reading.plugged && level != null && level <= low,
            hot = reading.systemHot || (reading.temperature?.let { it >= hot * 10 } == true),
            draining = draining,
        )
    }
}

/** Called after a failed observation only. A new step starts at the normal cadence. */
internal class ObservationPace(private val typicalMs: Long = 0L) {
    private var misses = 0
    private var waited = 0L
    fun delayMs(enabled: Boolean, loading: Boolean, remaining: Long, verifying: Boolean = false): Long {
        misses = (misses + 1).coerceAtMost(10)
        val interval = when {
            !enabled || remaining <= 3000L -> 240L
            loading -> 900L
            typicalMs >= 2_000 && waited < typicalMs / 2 && !verifying -> (typicalMs / 8).coerceIn(300L,680L)
            typicalMs >= 2_000 && waited < typicalMs / 3 && verifying -> 340L
            typicalMs > 0 && waited in (typicalMs / 2)..(typicalMs + 500) -> 240L
            verifying -> 240L
            misses >= 8 -> 720L
            misses >= 4 -> 420L
            else -> 240L
        }
        return interval.coerceAtMost(remaining.coerceAtLeast(0L)).also { waited += it }
    }
}
