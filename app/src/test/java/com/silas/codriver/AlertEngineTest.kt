package com.silas.codriver

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AlertEngineTest {

    private fun person(id: Int, cx: Float, bottom: Float = 0.8f) = Detection(
        id, TargetClass.PERSON, cx - 0.04f, bottom - 0.35f, cx + 0.04f, bottom, 0.9f
    )

    private fun car(id: Int, cx: Float, w: Float, bottom: Float = 0.85f) = Detection(
        id, TargetClass.CAR, cx - w / 2, bottom - w * 0.6f, cx + w / 2, bottom, 0.9f
    )

    @Test
    fun `行人静止在路边不报警`() {
        val e = AlertEngine()
        assertTrue(e.onFrame(listOf(person(1, 0.12f)), 0).isEmpty())
        assertTrue(e.onFrame(listOf(person(1, 0.12f)), 500).isEmpty())
    }

    @Test
    fun `行人走向车道报警告`() {
        val e = AlertEngine()
        e.onFrame(listOf(person(1, 0.15f)), 0)
        val events = e.onFrame(listOf(person(1, 0.22f)), 500) // 0.14/s 朝向中心
        assertEquals(1, events.size)
        assertEquals(AlertLevel.WARNING, events[0].level)
        assertEquals(HazardKind.PEDESTRIAN, events[0].kind)
    }

    @Test
    fun `行人已在车道内报紧急`() {
        val e = AlertEngine()
        val events = e.onFrame(listOf(person(1, 0.5f)), 0)
        assertEquals(AlertLevel.URGENT, events.single().level)
    }

    @Test
    fun `同级警报冷却期内不重复`() {
        val e = AlertEngine()
        e.onFrame(listOf(person(1, 0.5f)), 0)
        assertTrue(e.onFrame(listOf(person(1, 0.5f)), 500).isEmpty())
        // 冷却 2.5 秒后可再报
        assertEquals(1, e.onFrame(listOf(person(1, 0.5f)), 3_000).size)
    }

    @Test
    fun `前车匀速不报警`() {
        val e = AlertEngine()
        e.onFrame(listOf(car(2, 0.5f, 0.20f)), 0)
        assertTrue(e.onFrame(listOf(car(2, 0.5f, 0.205f)), 500).isEmpty())
    }

    @Test
    fun `前车快速接近报紧急`() {
        val e = AlertEngine()
        e.onFrame(listOf(car(2, 0.5f, 0.20f)), 0)
        // 框宽 0.20→0.30，面积约 +125%/0.5s，增长率远超紧急阈值
        val events = e.onFrame(listOf(car(2, 0.5f, 0.30f)), 500)
        assertEquals(AlertLevel.URGENT, events.single().level)
        assertEquals(HazardKind.FRONT_CAR, events[0].kind)
    }

    @Test
    fun `旁车道车辆接近不报警`() {
        val e = AlertEngine()
        e.onFrame(listOf(car(3, 0.12f, 0.20f)), 0)
        assertTrue(e.onFrame(listOf(car(3, 0.12f, 0.32f)), 500).isEmpty())
    }

    @Test
    fun `红灯变绿提示一次`() {
        val e = AlertEngine()
        fun light(color: String) = Detection(
            9, TargetClass.TRAFFIC_LIGHT, 0.48f, 0.1f, 0.52f, 0.25f, 0.9f, color
        )
        assertTrue(e.onFrame(listOf(light("red")), 0).isEmpty())
        val events = e.onFrame(listOf(light("green")), 1_000)
        assertEquals(HazardKind.GREEN_LIGHT, events.single().kind)
        assertEquals(AlertLevel.INFO, events[0].level)
        assertTrue(e.onFrame(listOf(light("green")), 2_000).isEmpty())
    }
}

class TrackerTest {
    @Test
    fun `同一目标跨帧 ID 稳定`() {
        val t = Tracker()
        fun det(cx: Float) = Detection(
            -1, TargetClass.PERSON, cx - 0.04f, 0.45f, cx + 0.04f, 0.8f, 0.9f
        )
        val a = t.update(listOf(det(0.30f)), 0).single().trackId
        val b = t.update(listOf(det(0.32f)), 100).single().trackId
        assertEquals(a, b)
    }

    @Test
    fun `不同类别不串 ID`() {
        val t = Tracker()
        val person = Detection(-1, TargetClass.PERSON, 0.46f, 0.45f, 0.54f, 0.8f, 0.9f)
        val car = Detection(-1, TargetClass.CAR, 0.40f, 0.50f, 0.60f, 0.85f, 0.9f)
        val out = t.update(listOf(person, car), 0)
        assertEquals(2, out.map { it.trackId }.distinct().size)
    }
}

class DetectionFilterTest {
    @Test
    fun `骑手不被当行人`() {
        val moto = Detection(-1, TargetClass.TWO_WHEELER, 0.40f, 0.45f, 0.60f, 0.85f, 0.9f)
        val rider = Detection(-1, TargetClass.PERSON, 0.45f, 0.35f, 0.55f, 0.70f, 0.9f)
        val walker = Detection(-1, TargetClass.PERSON, 0.05f, 0.40f, 0.12f, 0.80f, 0.9f)
        val out = DetectionFilter.mergeRiders(listOf(moto, rider, walker))
        assertEquals(2, out.size)
        assertTrue(out.none { it.cls == TargetClass.PERSON && it.centerX > 0.3f })
    }

    @Test
    fun `红绿灯颜色判定`() {
        fun img(color: Int, band: Int): IntArray {
            val w = 30; val h = 90
            return IntArray(w * h) { i ->
                val y = i / w
                if (y * 3 / h == band) color else 0xFF202020.toInt()
            }
        }
        assertEquals("red", TrafficLightColor.classify(img(0xFFFF2020.toInt(), 0), 30, 90))
        assertEquals("green", TrafficLightColor.classify(img(0xFF20E040.toInt(), 2), 30, 90))
        assertEquals(null, TrafficLightColor.classify(img(0xFF202020.toInt(), 0), 30, 90))
    }
}
