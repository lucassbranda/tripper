package com.example.opendash.dash.power

data class TrialProfile(val fps: Int, val idleSeconds: Int, val adaptive: Boolean)
data class BatterySample(val percent: Double, val plugged: Boolean)
data class BatteryTrial(
    val profile: TrialProfile,
    val minutes: Double,
    val percentPerHour: Double,
    val endedAt: Long = 0L,
) {
    companion object {
        const val MIN_MS = 600_000L
        fun measure(profile: TrialProfile, start: BatterySample, end: BatterySample,
                    elapsedMs: Long, endedAt: Long = 0L): BatteryTrial? {
            if (start.plugged || end.plugged || elapsedMs < MIN_MS ||
                !start.percent.isFinite() || !end.percent.isFinite() ||
                start.percent !in 0.0..100.0 || end.percent !in 0.0..100.0 ||
                end.percent > start.percent) return null
            return BatteryTrial(profile, elapsedMs/60_000.0,
                (start.percent-end.percent)*3_600_000.0/elapsedMs, endedAt)
        }
    }
}
data class BatteryTrialState(
    val profile: TrialProfile? = null,
    val elapsedMinutes: Int = 0,
    val current: BatteryTrial? = null,
    val status: String = "Conecte à moto para iniciar a medição.",
    val history: List<BatteryTrial> = emptyList(),
)
