package com.silas.codriver

/**
 * 轻量 IoU 跟踪器：给逐帧检测框分配跨帧 trackId，
 * AlertEngine 靠它算行人横向速度、前车框面积增长率。
 * 同类目标按 IoU 最大匹配，消失超过 maxAgeMs 的轨迹回收。
 */
class Tracker(
    private val iouThreshold: Float = 0.25f,
    private val maxAgeMs: Long = 1_200,
) {
    private data class Track(val id: Int, var det: Detection, var lastSeenMs: Long)

    private val tracks = mutableListOf<Track>()
    private var nextId = 1

    /** 输入 trackId 无意义的原始检测，输出带稳定 trackId 的检测。 */
    fun update(raw: List<Detection>, nowMs: Long): List<Detection> {
        tracks.removeAll { nowMs - it.lastSeenMs > maxAgeMs }
        val used = mutableSetOf<Int>()
        val out = ArrayList<Detection>(raw.size)

        // 置信度高的先匹配，减少串扰
        for (det in raw.sortedByDescending { it.confidence }) {
            var best: Track? = null
            var bestIou = iouThreshold
            for (t in tracks) {
                if (t.id in used || t.det.cls != det.cls) continue
                val v = iou(t.det, det)
                if (v > bestIou) { bestIou = v; best = t }
            }
            val assigned = if (best != null) {
                best.det = det; best.lastSeenMs = nowMs; used += best.id
                det.copy(trackId = best.id)
            } else {
                val t = Track(nextId++, det, nowMs)
                tracks += t; used += t.id
                det.copy(trackId = t.id)
            }
            out += assigned
        }
        return out
    }

    private fun iou(a: Detection, b: Detection): Float {
        val l = maxOf(a.left, b.left); val t = maxOf(a.top, b.top)
        val r = minOf(a.right, b.right); val bo = minOf(a.bottom, b.bottom)
        val inter = maxOf(0f, r - l) * maxOf(0f, bo - t)
        val union = a.area + b.area - inter
        return if (union > 0f) inter / union else 0f
    }
}
