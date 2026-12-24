package com.silas.codriver

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 回放检测框，不替代相机或道路验证。 */
class StaticDetectionRegressionTest {
    private fun person(centerX: Float) = Detection(
        -1, TargetClass.PERSON, centerX - 0.035f, 0.52f, centerX + 0.035f, 0.92f, 0.9f,
    )

    private fun twoWheeler(centerX: Float) = Detection(
        -1, TargetClass.TWO_WHEELER, centerX - 0.055f, 0.58f, centerX + 0.055f, 0.92f, 0.9f,
    )

    private fun car(width: Float) = Detection(
        -1, TargetClass.CAR, 0.5f - width / 2, 0.85f - width * 0.6f,
        0.5f + width / 2, 0.85f, 0.9f,
    )

    @Test
    fun `手机静止时静态行人两轮车及抖动前车框不应产生提醒`() {
        val tracker = Tracker()
        val engine = AlertEngine()
        val centers = listOf(0.500f, 0.505f, 0.496f, 0.503f, 0.498f, 0.502f, 0.499f)
        val widths = listOf(0.200f, 0.206f, 0.201f, 0.207f, 0.199f, 0.205f, 0.200f)
        centers.indices.forEach { index ->
            val time = index * 100L
            val frame = tracker.update(
                listOf(person(centers[index]), twoWheeler(centers[index]), car(widths[index])), time,
            )
            val events = engine.onFrame(frame, time)
            assertTrue("静止目标不应触发风险事件，第 $index 帧: $events", events.isEmpty())
            assertEquals(null, AlertArbiter.select(events))
        }
    }

    @Test
    fun `连续运动进入车道仍能触发行人和两轮车提醒`() {
        val pedestrianEngine = AlertEngine()
        assertTrue(pedestrianEngine.onFrame(listOf(person(0.47f).copy(trackId = 10)), 0).isEmpty())
        assertTrue(pedestrianEngine.onFrame(listOf(person(0.49f).copy(trackId = 10)), 250).isEmpty())
        val pedestrianEvents = pedestrianEngine.onFrame(
            listOf(person(0.51f).copy(trackId = 10)), 500,
        )
        assertEquals(HazardKind.PEDESTRIAN, pedestrianEvents.single().kind)
        assertEquals(AlertLevel.URGENT, pedestrianEvents.single().level)

        val twoWheelerEngine = AlertEngine()
        assertTrue(twoWheelerEngine.onFrame(listOf(twoWheeler(0.47f).copy(trackId = 20)), 0).isEmpty())
        assertTrue(twoWheelerEngine.onFrame(listOf(twoWheeler(0.49f).copy(trackId = 20)), 250).isEmpty())
        val twoWheelerEvents = twoWheelerEngine.onFrame(
            listOf(twoWheeler(0.51f).copy(trackId = 20)), 500,
        )
        assertEquals(HazardKind.TWO_WHEELER, twoWheelerEvents.single().kind)
        assertEquals(AlertLevel.URGENT, twoWheelerEvents.single().level)
    }

    @Test
    fun `高帧率运动确认间隔不会绕过同级冷却`() {
        val engine = AlertEngine()
        val eventTimes = mutableListOf<Long>()
        for (index in 0..30) {
            val time = index * 100L
            val events = engine.onFrame(listOf(person(0.40f + index * 0.006f).copy(trackId = 40)), time)
            if (events.isNotEmpty()) eventTimes += time
        }
        assertEquals(listOf(500L, 3000L), eventTimes)
    }

    @Test
    fun `低帧率下跨秒运动仍可确认`() {
        val engine = AlertEngine()
        assertTrue(engine.onFrame(listOf(person(0.43f).copy(trackId = 41)), 0).isEmpty())
        assertTrue(engine.onFrame(listOf(person(0.47f).copy(trackId = 41)), 1_000).isEmpty())
        val events = engine.onFrame(listOf(person(0.51f).copy(trackId = 41)), 2_000)
        assertEquals(HazardKind.PEDESTRIAN, events.single().kind)
    }

    @Test
    fun `单次明显框跳变或尺寸突变不应判为持续运动`() {
        for (target in listOf(person(0.5f), twoWheeler(0.5f))) {
            val engine = AlertEngine()
            val base = target.copy(trackId = 50)
            val shifted = base.copy(left = base.left + 0.025f, right = base.right + 0.025f)
            val enlarged = base.copy(left = base.left - 0.02f, right = base.right + 0.02f)
            assertTrue(engine.onFrame(listOf(base), 0).isEmpty())
            assertTrue(engine.onFrame(listOf(base), 250).isEmpty())
            assertTrue(engine.onFrame(listOf(shifted), 500).isEmpty())
            assertTrue(engine.onFrame(listOf(base), 750).isEmpty())
            assertTrue(engine.onFrame(listOf(enlarged), 1_000).isEmpty())
        }
    }

    @Test
    fun `前车风险短暂中断后同级警报仍受冷却限制`() {
        val engine = AlertEngine()
        val widths = listOf(0.20f, 0.23f, 0.26f, 0.29f, 0.29f, 0.33f, 0.37f, 0.41f)
        val events = widths.flatMapIndexed { index, width ->
            engine.onFrame(listOf(car(width).copy(trackId = 51)), index * 100L)
        }
        assertEquals(1, events.size)
        assertEquals(AlertLevel.URGENT, events.single().level)
    }

    @Test
    fun `前车持续快速接近经连续帧确认后仍触发紧急提醒`() {
        val engine = AlertEngine()
        assertTrue(engine.onFrame(listOf(car(0.20f).copy(trackId = 30)), 0).isEmpty())
        assertTrue(engine.onFrame(listOf(car(0.30f).copy(trackId = 30)), 500).isEmpty())
        assertTrue(engine.onFrame(listOf(car(0.34f).copy(trackId = 30)), 700).isEmpty())
        val events = engine.onFrame(listOf(car(0.37f).copy(trackId = 30)), 850)
        assertEquals(HazardKind.FRONT_CAR, events.single().kind)
        assertEquals(AlertLevel.URGENT, events.single().level)
    }

    @Test
    fun `静止信号灯从红变绿仍产生提示`() {
        val tracker = Tracker()
        val engine = AlertEngine()
        fun light(color: String) = Detection(
            -1, TargetClass.TRAFFIC_LIGHT, 0.48f, 0.1f, 0.52f, 0.25f, 0.9f, color,
        )
        assertTrue(engine.onFrame(tracker.update(listOf(light("red")), 0), 0).isEmpty())
        val events = engine.onFrame(tracker.update(listOf(light("green")), 1_000), 1_000)
        assertEquals(HazardKind.GREEN_LIGHT, events.single().kind)
        assertEquals(AlertLevel.INFO, events.single().level)
    }
}
