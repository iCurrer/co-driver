package com.silas.codriver

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AlertEngineTest {
    private fun person(id: Int, cx: Float, bottom: Float = 0.8f) = Detection(
        id, TargetClass.PERSON, cx - 0.04f, bottom - 0.35f, cx + 0.04f, bottom, 0.9f,
    )

    private fun car(id: Int, cx: Float, w: Float, bottom: Float = 0.85f) = Detection(
        id, TargetClass.CAR, cx - w / 2, bottom - w * 0.6f, cx + w / 2, bottom, 0.9f,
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
        assertTrue(e.onFrame(listOf(person(1, 0.185f)), 250).isEmpty())
        val events = e.onFrame(listOf(person(1, 0.22f)), 500)
        assertEquals(1, events.size)
        assertEquals(AlertLevel.WARNING, events[0].level)
        assertEquals(HazardKind.PEDESTRIAN, events[0].kind)
    }

    @Test
    fun `行人移动进入车道后报紧急`() {
        val e = AlertEngine()
        assertTrue(e.onFrame(listOf(person(1, 0.47f)), 0).isEmpty())
        assertTrue(e.onFrame(listOf(person(1, 0.49f)), 250).isEmpty())
        val events = e.onFrame(listOf(person(1, 0.51f)), 500)
        assertEquals(AlertLevel.URGENT, events.single().level)
    }

    @Test
    fun `同级警报冷却期内不重复且到期后恢复`() {
        val e = AlertEngine()
        val positions = listOf(0.35f, 0.38f, 0.41f, 0.44f, 0.47f, 0.50f, 0.53f, 0.56f, 0.59f)
        positions.forEachIndexed { index, centerX ->
            val events = e.onFrame(listOf(person(1, centerX)), index * 500L)
            if (index == 2) assertEquals(AlertLevel.URGENT, events.single().level)
            else if (index < positions.lastIndex) assertTrue(events.isEmpty())
            else assertEquals(AlertLevel.URGENT, events.single().level)
        }
    }

    @Test
    fun `前车匀速不报警`() {
        val e = AlertEngine()
        e.onFrame(listOf(car(2, 0.5f, 0.20f)), 0)
        assertTrue(e.onFrame(listOf(car(2, 0.5f, 0.205f)), 500).isEmpty())
    }

    @Test
    fun `仅识别到前车时不产生提醒事件`() {
        val events = AlertEngine().onFrame(listOf(car(2, 0.5f, 0.20f)), 0)
        assertTrue(events.isEmpty())
        assertEquals(null, AlertArbiter.select(events))
    }

    @Test
    fun `前车快速接近报紧急`() {
        val e = AlertEngine()
        e.onFrame(listOf(car(2, 0.5f, 0.20f)), 0)
        assertTrue(e.onFrame(listOf(car(2, 0.5f, 0.30f)), 500).isEmpty())
        assertTrue(e.onFrame(listOf(car(2, 0.5f, 0.34f)), 700).isEmpty())
        val events = e.onFrame(listOf(car(2, 0.5f, 0.37f)), 850)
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
            9, TargetClass.TRAFFIC_LIGHT, 0.48f, 0.1f, 0.52f, 0.25f, 0.9f, color,
        )
        assertTrue(e.onFrame(listOf(light("red")), 0).isEmpty())
        val events = e.onFrame(listOf(light("green")), 1_000)
        assertEquals(HazardKind.GREEN_LIGHT, events.single().kind)
        assertEquals(AlertLevel.INFO, events[0].level)
        assertTrue(e.onFrame(listOf(light("green")), 2_000).isEmpty())
    }

    @Test
    fun `不同信号灯的颜色不会拼成红转绿`() {
        val e = AlertEngine()
        fun light(id: Int, color: String) = Detection(
            id, TargetClass.TRAFFIC_LIGHT, 0.48f, 0.1f, 0.52f, 0.25f, 0.9f, color,
        )
        assertTrue(e.onFrame(listOf(light(10, "red")), 0).isEmpty())
        assertTrue(e.onFrame(listOf(light(20, "green")), 1_000).isEmpty())
    }

    @Test
    fun `每盏信号灯各自跟踪颜色变化`() {
        val e = AlertEngine()
        fun light(id: Int, color: String) = Detection(
            id, TargetClass.TRAFFIC_LIGHT, 0.48f, 0.1f, 0.52f, 0.25f, 0.9f, color,
        )
        e.onFrame(listOf(light(10, "red"), light(20, "red")), 0)
        val events = e.onFrame(listOf(light(10, "green"), light(20, "red")), 1_000)
        assertEquals(1, events.size)
        assertEquals(10, events.single().trackId)
    }
}

class TrackerTest {
    @Test
    fun `同一目标跨帧 ID 稳定`() {
        val tracker = Tracker()
        fun det(cx: Float) = Detection(
            -1, TargetClass.PERSON, cx - 0.04f, 0.45f, cx + 0.04f, 0.8f, 0.9f,
        )
        val first = tracker.update(listOf(det(0.30f)), 0).single().trackId
        val next = tracker.update(listOf(det(0.32f)), 100).single().trackId
        assertEquals(first, next)
    }

    @Test
    fun `不同类别不串 ID`() {
        val tracker = Tracker()
        val person = Detection(-1, TargetClass.PERSON, 0.46f, 0.45f, 0.54f, 0.8f, 0.9f)
        val car = Detection(-1, TargetClass.CAR, 0.40f, 0.50f, 0.60f, 0.85f, 0.9f)
        val out = tracker.update(listOf(person, car), 0)
        assertEquals(2, out.map { it.trackId }.distinct().size)
    }

    @Test
    fun `车辆框快速变大但中心连续时保留轨迹`() {
        val tracker = Tracker()
        val first = Detection(0, TargetClass.CAR, 0.40f, 0.425f, 0.60f, 0.575f, 0.9f)
        val enlarged = Detection(0, TargetClass.CAR, 0.30f, 0.30f, 0.70f, 0.70f, 0.9f)
        val id = tracker.update(listOf(first), 0).single().trackId
        val nextId = tracker.update(listOf(enlarged), 300).single().trackId
        assertEquals(id, nextId)
    }

    @Test
    fun `检测输入顺序变化不影响已分开的目标`() {
        val tracker = Tracker()
        fun car(cx: Float, confidence: Float) = Detection(
            0, TargetClass.CAR, cx - 0.09f, 0.4f, cx + 0.09f, 0.8f, confidence,
        )
        val initial = tracker.update(listOf(car(0.36f, 0.8f), car(0.66f, 0.7f)), 0)
        val byLeft = initial.sortedBy { it.centerX }
        val reordered = tracker.update(listOf(car(0.65f, 0.95f), car(0.37f, 0.6f)), 100)
        assertEquals(byLeft[0].trackId, reordered.minBy { it.centerX }.trackId)
        assertEquals(byLeft[1].trackId, reordered.maxBy { it.centerX }.trackId)
    }
}
