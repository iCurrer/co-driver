package com.silas.codriver

import kotlin.math.sqrt

/**
 * 轻量 IoU/中心距离跟踪器：给逐帧检测框分配跨帧 trackId。
 * 关联只改变轨迹稳定性，不调整 AlertEngine 的风险阈值或语义。
 */
class Tracker(
    private val iouThreshold: Float = 0.25f,
    private val maxAgeMs: Long = 1_200,
) {
    private data class Track(
        val id: Int,
        var det: Detection,
        var lastSeenMs: Long,
        var previousDet: Detection? = null,
        var previousSeenMs: Long = 0,
    )

    private data class Match(val trackIndex: Int, val detectionIndex: Int, val score: Float)

    private val tracks = mutableListOf<Track>()
    private var nextId = 1

    /** 输入 trackId 无意义的原始检测，输出带稳定 trackId 的检测。 */
    fun update(raw: List<Detection>, nowMs: Long): List<Detection> {
        tracks.removeAll { nowMs - it.lastSeenMs > maxAgeMs }
        if (raw.isEmpty()) return emptyList()

        // 先全局比较候选，而非依赖检测/置信度顺序；检测框缩放时再用近邻中心作关联。
        val matches = mutableListOf<Match>()
        for ((trackIndex, track) in tracks.withIndex()) {
            val predicted = predict(track, nowMs)
            for ((detectionIndex, detection) in raw.withIndex()) {
                if (track.det.cls != detection.cls) continue
                val overlap = iou(predicted, detection)
                if (overlap >= iouThreshold) {
                    matches += Match(trackIndex, detectionIndex, 1f + overlap)
                } else {
                    val dx = predicted.centerX - detection.centerX
                    val dy = predicted.centerY - detection.centerY
                    val distance = sqrt(dx * dx + dy * dy)
                    val gate = (0.45f * sqrt(maxOf(predicted.area, detection.area)))
                        .coerceIn(0.05f, 0.14f)
                    if (distance <= gate) {
                        matches += Match(trackIndex, detectionIndex, 1f - distance / gate)
                    }
                }
            }
        }

        val usedTracks = mutableSetOf<Int>()
        val usedDetections = mutableSetOf<Int>()
        val resultByDetection = arrayOfNulls<Detection>(raw.size)
        for (match in matches.sortedByDescending { it.score }) {
            if (match.trackIndex in usedTracks || match.detectionIndex in usedDetections) continue
            val track = tracks[match.trackIndex]
            val detection = raw[match.detectionIndex]
            track.previousDet = track.det
            track.previousSeenMs = track.lastSeenMs
            track.det = detection
            track.lastSeenMs = nowMs
            resultByDetection[match.detectionIndex] = detection.copy(trackId = track.id)
            usedTracks += match.trackIndex
            usedDetections += match.detectionIndex
        }

        for ((index, detection) in raw.withIndex()) {
            if (index in usedDetections) continue
            val track = Track(nextId++, detection, nowMs)
            tracks += track
            resultByDetection[index] = detection.copy(trackId = track.id)
        }
        return resultByDetection.mapNotNull { it }
    }

    private fun predict(track: Track, nowMs: Long): Detection {
        val previous = track.previousDet ?: return track.det
        val sampleMs = track.lastSeenMs - track.previousSeenMs
        if (sampleMs <= 0L) return track.det
        val horizonMs = (nowMs - track.lastSeenMs).coerceIn(0L, 250L)
        val dx = ((track.det.centerX - previous.centerX) * horizonMs / sampleMs)
            .coerceIn(-0.08f, 0.08f)
        val dy = ((track.det.centerY - previous.centerY) * horizonMs / sampleMs)
            .coerceIn(-0.08f, 0.08f)
        return track.det.copy(
            left = track.det.left + dx,
            right = track.det.right + dx,
            top = track.det.top + dy,
            bottom = track.det.bottom + dy,
        )
    }

    private fun iou(a: Detection, b: Detection): Float {
        val left = maxOf(a.left, b.left); val top = maxOf(a.top, b.top)
        val right = minOf(a.right, b.right); val bottom = minOf(a.bottom, b.bottom)
        val inter = maxOf(0f, right - left) * maxOf(0f, bottom - top)
        val union = a.area + b.area - inter
        return if (union > 0f) inter / union else 0f
    }
}
