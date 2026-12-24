package com.silas.codriver

/**
 * 检测后处理过滤（借鉴 TrafficAI 的实测经验）：
 * 骑手与摩托/自行车框重叠时合并为一个两轮车目标，
 * 避免把骑手当成横穿行人误报。
 */
object DetectionFilter {

    fun mergeRiders(dets: List<Detection>): List<Detection> {
        val twoWheelers = dets.filter {
            it.cls == TargetClass.TWO_WHEELER
        }
        if (twoWheelers.isEmpty()) return dets
        return dets.filter { det ->
            if (det.cls != TargetClass.PERSON) return@filter true
            // 行人框中心落在任一两轮车框内 → 判定为骑手，丢弃行人框
            twoWheelers.none { tw ->
                det.centerX in tw.left..tw.right && det.centerY in tw.top..tw.bottom
            }
        }
    }
}

/**
 * 红绿灯颜色判定：对检测框裁剪区域做 HSV 统计的纯逻辑部分。
 * 输入为裁剪图的像素采样（ARGB Int 数组），输出 "red"/"yellow"/"green"/null。
 * 只看上/中/下三段中最亮的色段，符合竖排信号灯布局。
 */
object TrafficLightColor {

    fun classify(pixels: IntArray, width: Int, height: Int): String? {
        if (width <= 0 || height <= 0 || pixels.size < width * height) return null
        var redScore = 0f; var yellowScore = 0f; var greenScore = 0f
        for (y in 0 until height) {
            for (x in 0 until width) {
                val p = pixels[y * width + x]
                val r = (p shr 16) and 0xFF
                val g = (p shr 8) and 0xFF
                val b = p and 0xFF
                val max = maxOf(r, g, b); val min = minOf(r, g, b)
                if (max < 90 || max - min < 50) continue // 太暗或饱和度太低
                // 位置权重：红在上、黄在中、绿在下
                val third = y * 3 / height
                when {
                    r > g * 1.4 && r > b * 1.4 ->
                        redScore += if (third == 0) 1.5f else 0.7f
                    g > r * 1.25 && g > b * 1.25 ->
                        greenScore += if (third == 2) 1.5f else 0.7f
                    r > 140 && g > 110 && b < r * 0.6 ->
                        yellowScore += if (third == 1) 1.5f else 0.7f
                }
            }
        }
        val best = maxOf(redScore, yellowScore, greenScore)
        if (best < width * height * 0.01f) return null // 有效色块太少，不判定
        return when (best) {
            redScore -> "red"
            greenScore -> "green"
            else -> "yellow"
        }
    }
}
