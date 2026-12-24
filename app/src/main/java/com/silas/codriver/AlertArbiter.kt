package com.silas.codriver

/** Picks one cue for a frame without changing how AlertEngine classifies risk. */
object AlertArbiter {
    fun select(events: List<AlertEvent>): AlertEvent? = events.maxWithOrNull(
        compareBy<AlertEvent> { it.level.priority }
            .thenBy { it.kind.priority }
            .thenBy { -it.trackId },
    )

    private val AlertLevel.priority: Int
        get() = when (this) {
            AlertLevel.INFO -> 0
            AlertLevel.WARNING -> 1
            AlertLevel.URGENT -> 2
        }

    private val HazardKind.priority: Int
        get() = when (this) {
            HazardKind.FRONT_CAR -> 3
            HazardKind.PEDESTRIAN -> 2
            HazardKind.TWO_WHEELER -> 2
            HazardKind.GREEN_LIGHT -> 0
        }
}

fun HazardKind.displayName(): String = when (this) {
    HazardKind.PEDESTRIAN -> "行人横穿"
    HazardKind.FRONT_CAR -> "前车快速接近"
    HazardKind.TWO_WHEELER -> "两轮车靠近"
    HazardKind.GREEN_LIGHT -> "信号灯变绿"
}

fun AlertLevel.displayName(): String = when (this) {
    AlertLevel.INFO -> "提示"
    AlertLevel.WARNING -> "注意"
    AlertLevel.URGENT -> "紧急"
}
