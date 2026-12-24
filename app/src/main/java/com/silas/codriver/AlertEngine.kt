package com.silas.codriver

/**
 * 瞭望哨警报逻辑核心。
 *
 * 输入是检测器逐帧输出的目标框（归一化坐标 0..1），输出是警报事件。
 * 原则：默认沉默，只报状态变化；等级升级立即报，同级有冷却。
 * 纯逻辑、无 Android 依赖，可在 JVM 上用录制好的检测序列回放单测。
 */

enum class TargetClass { PERSON, CAR, TWO_WHEELER, TRAFFIC_LIGHT }

enum class AlertLevel { INFO, WARNING, URGENT }

enum class HazardKind { PEDESTRIAN, FRONT_CAR, TWO_WHEELER, GREEN_LIGHT }

data class Detection(
    val trackId: Int,
    val cls: TargetClass,
    /** 归一化框：left/top/right/bottom 均在 0..1 */
    val left: Float, val top: Float, val right: Float, val bottom: Float,
    val confidence: Float,
    /** 红绿灯颜色状态，仅 TRAFFIC_LIGHT 使用："red"/"green"/"yellow"/null */
    val lightColor: String? = null,
) {
    val centerX get() = (left + right) / 2f
    val centerY get() = (top + bottom) / 2f
    val width get() = right - left
    val area get() = width * (bottom - top)
}

data class AlertEvent(val kind: HazardKind, val level: AlertLevel, val trackId: Int)

class AlertEngine(
    /** 车道带：画面中央区域，行人进入即视为在车道内 */
    private val laneLeft: Float = 0.30f,
    private val laneRight: Float = 0.70f,
    /** 行人横向速度阈值（归一化坐标/秒），朝向车道中心超过此值视为横穿意图 */
    private val pedestrianApproachSpeed: Float = 0.06f,
    /** 前车框面积相对增长率阈值（/秒），超过视为快速接近 */
    private val carAreaGrowthRate: Float = 0.55f,
    private val carAreaGrowthUrgentRate: Float = 1.10f,
    /** 同一目标同级警报冷却（毫秒） */
    private val cooldownMs: Long = 2_500,
) {
    private data class MotionSample(
        val timeMs: Long,
        val centerX: Float,
        val centerY: Float,
        val area: Float,
    )

    private data class TrackState(
        var lastSeenMs: Long,
        var lastCenterX: Float,
        var lastArea: Float,
        var lastLevel: AlertLevel? = null,
        var lastReportedLevel: AlertLevel? = null,
        var lastAlertMs: Long = 0,
        var motionSamples: MutableList<MotionSample> = mutableListOf(),
        var qualifyingGrowthFrames: Int = 0,
        var strongestGrowthLevel: AlertLevel? = null,
    )

    private data class LightState(
        var lastColor: String? = null,
        var lastGreenAlertMs: Long = -10_001,
        var lastSeenMs: Long,
    )

    private val tracks = mutableMapOf<Int, TrackState>()
    private val lightTracks = mutableMapOf<Int, LightState>()

    /** 处理一帧检测，返回本帧应发出的警报（通常为空）。 */
    fun onFrame(detections: List<Detection>, nowMs: Long): List<AlertEvent> {
        val events = mutableListOf<AlertEvent>()
        for (det in detections) {
            when (det.cls) {
                TargetClass.PERSON -> checkPedestrian(det, nowMs)?.let(events::add)
                TargetClass.CAR -> checkFrontCar(det, nowMs)?.let(events::add)
                TargetClass.TWO_WHEELER -> checkTwoWheeler(det, nowMs)?.let(events::add)
                TargetClass.TRAFFIC_LIGHT -> checkLight(det, nowMs)?.let(events::add)
            }
        }

        // 清理消失超过 1.5 秒的轨迹与信号灯历史，避免 ID 复用串扰。
        tracks.entries.removeAll { nowMs - it.value.lastSeenMs > 1_500 }
        lightTracks.entries.removeAll { nowMs - it.value.lastSeenMs > 1_500 }
        return events
    }

    private fun state(det: Detection, nowMs: Long): TrackState = tracks.getOrPut(det.trackId) {
        TrackState(
            nowMs, det.centerX, det.area,
            motionSamples = mutableListOf(MotionSample(nowMs, det.centerX, det.centerY, det.area)),
        )
    }

    /** 用至少三个时刻的同向变化排除单次框跳动；车道位置本身不是运动证据。 */
    private fun hasConfirmedMotion(st: TrackState, det: Detection, nowMs: Long): Boolean {
        val current = MotionSample(nowMs, det.centerX, det.centerY, det.area)
        if (st.motionSamples.lastOrNull()?.timeMs != nowMs) st.motionSamples += current
        st.motionSamples.removeAll { nowMs - it.timeMs > MOTION_HISTORY_MS }
        val reference = st.motionSamples.firstOrNull { nowMs - it.timeMs >= MOTION_MIN_INTERVAL_MS }
            ?: return false
        val dx = det.centerX - reference.centerX
        val dy = det.centerY - reference.centerY
        val distanceSquared = dx * dx + dy * dy
        val areaDelta = det.area - reference.area
        val centerMoved = distanceSquared > CENTER_MOTION_MIN * CENTER_MOTION_MIN &&
            st.motionSamples.any { sample ->
                val progress = (sample.centerX - reference.centerX) * dx +
                    (sample.centerY - reference.centerY) * dy
                sample.timeMs > reference.timeMs && sample.timeMs < nowMs &&
                    progress > distanceSquared * MIN_INTERMEDIATE_PROGRESS &&
                    progress < distanceSquared * (1f - MIN_INTERMEDIATE_PROGRESS)
            }
        val sizeChanged = reference.area > 0f && areaDelta / reference.area > RELATIVE_AREA_MOTION_MIN &&
            st.motionSamples.any { sample ->
                val progress = sample.area - reference.area
                sample.timeMs > reference.timeMs && sample.timeMs < nowMs &&
                    progress > areaDelta * MIN_INTERMEDIATE_PROGRESS &&
                    progress < areaDelta * (1f - MIN_INTERMEDIATE_PROGRESS)
            }
        if (!centerMoved && !sizeChanged) return false
        st.motionSamples.clear()
        st.motionSamples += current
        return true
    }

    /** 是否应发出该等级警报：升级立即发，同级过冷却才发，降级不发。 */
    private fun shouldAlert(st: TrackState, level: AlertLevel, nowMs: Long): Boolean {
        val last = st.lastLevel
        val fire = when {
            last == null -> st.lastReportedLevel == null ||
                level.ordinal > st.lastReportedLevel!!.ordinal || nowMs - st.lastAlertMs >= cooldownMs
            level.ordinal > last.ordinal -> true
            level.ordinal == last.ordinal -> nowMs - st.lastAlertMs >= cooldownMs
            else -> false
        }
        if (fire) {
            st.lastLevel = level
            st.lastReportedLevel = level
            st.lastAlertMs = nowMs
        }
        return fire
    }

    private fun checkPedestrian(det: Detection, nowMs: Long): AlertEvent? {
        val st = state(det, nowMs)
        val dt = ((nowMs - st.lastSeenMs).coerceAtLeast(1)) / 1000f
        val vx = (det.centerX - st.lastCenterX) / dt
        val moving = hasConfirmedMotion(st, det, nowMs)
        val inLane = det.centerX in laneLeft..laneRight
        // 朝向车道中心移动：左侧行人向右走，或右侧行人向左走
        val approaching = (det.centerX < 0.5f && vx > pedestrianApproachSpeed) ||
            (det.centerX > 0.5f && vx < -pedestrianApproachSpeed)

        val level = when {
            inLane && det.bottom > 0.45f -> AlertLevel.URGENT
            inLane || approaching -> AlertLevel.WARNING
            else -> null
        }
        st.lastSeenMs = nowMs; st.lastCenterX = det.centerX; st.lastArea = det.area
        if (level == null) { st.lastLevel = null; return null }
        if (!moving) return null
        return if (shouldAlert(st, level, nowMs))
            AlertEvent(HazardKind.PEDESTRIAN, level, det.trackId) else null
    }

    private fun checkFrontCar(det: Detection, nowMs: Long): AlertEvent? {
        val st = state(det, nowMs)
        val dt = ((nowMs - st.lastSeenMs).coerceAtLeast(1)) / 1000f
        // 只关心本车道正前方的前车
        val inLane = det.centerX in laneLeft..laneRight
        val growth = if (st.lastArea > 0f) (det.area - st.lastArea) / st.lastArea / dt else 0f

        val growthLevel = when {
            !inLane -> null
            growth > carAreaGrowthUrgentRate -> AlertLevel.URGENT
            growth > carAreaGrowthRate -> AlertLevel.WARNING
            else -> null
        }
        if (growthLevel == null) {
            st.qualifyingGrowthFrames = 0
            st.strongestGrowthLevel = null
        } else {
            st.qualifyingGrowthFrames += 1
            if (st.strongestGrowthLevel == null || growthLevel.ordinal > st.strongestGrowthLevel!!.ordinal) {
                st.strongestGrowthLevel = growthLevel
            }
        }
        val level = st.strongestGrowthLevel.takeIf { st.qualifyingGrowthFrames >= REQUIRED_GROWTH_FRAMES }
        st.lastSeenMs = nowMs; st.lastCenterX = det.centerX; st.lastArea = det.area
        if (level == null) { st.lastLevel = null; return null }
        return if (shouldAlert(st, level, nowMs))
            AlertEvent(HazardKind.FRONT_CAR, level, det.trackId) else null
    }

    private fun checkTwoWheeler(det: Detection, nowMs: Long): AlertEvent? {
        val st = state(det, nowMs)
        val dt = ((nowMs - st.lastSeenMs).coerceAtLeast(1)) / 1000f
        val vx = (det.centerX - st.lastCenterX) / dt
        val moving = hasConfirmedMotion(st, det, nowMs)
        val approaching = (det.centerX < 0.5f && vx > pedestrianApproachSpeed * 1.5f) ||
            (det.centerX > 0.5f && vx < -pedestrianApproachSpeed * 1.5f)
        val inLane = det.centerX in laneLeft..laneRight

        val level = when {
            inLane && det.bottom > 0.5f -> AlertLevel.URGENT
            approaching || inLane -> AlertLevel.WARNING
            else -> null
        }
        st.lastSeenMs = nowMs; st.lastCenterX = det.centerX; st.lastArea = det.area
        if (level == null) { st.lastLevel = null; return null }
        if (!moving) return null
        return if (shouldAlert(st, level, nowMs))
            AlertEvent(HazardKind.TWO_WHEELER, level, det.trackId) else null
    }

    private fun checkLight(det: Detection, nowMs: Long): AlertEvent? {
        val color = det.lightColor ?: return null
        val state = lightTracks.getOrPut(det.trackId) { LightState(lastSeenMs = nowMs) }
        val previousColor = state.lastColor
        state.lastSeenMs = nowMs
        state.lastColor = color
        // 仅当同一盏已跟踪信号灯由红变绿时提示；沿用原有 10 秒冷却。
        return if (previousColor == "red" && color == "green" &&
            nowMs - state.lastGreenAlertMs > 10_000
        ) {
            state.lastGreenAlertMs = nowMs
            AlertEvent(HazardKind.GREEN_LIGHT, AlertLevel.INFO, det.trackId)
        } else null
    }

    private companion object {
        const val MOTION_MIN_INTERVAL_MS = 500L
        const val MOTION_HISTORY_MS = 2_500L
        const val CENTER_MOTION_MIN = 0.02f
        const val RELATIVE_AREA_MOTION_MIN = 0.15f
        const val MIN_INTERMEDIATE_PROGRESS = 0.2f
        const val REQUIRED_GROWTH_FRAMES = 3
    }
}
