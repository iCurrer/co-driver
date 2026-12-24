package com.silas.codriver

import org.junit.Assert.assertEquals
import org.junit.Test

class AlertArbiterTest {
    @Test
    fun `紧急事件优先于同帧警告和提示`() {
        val info = AlertEvent(HazardKind.GREEN_LIGHT, AlertLevel.INFO, 3)
        val warning = AlertEvent(HazardKind.PEDESTRIAN, AlertLevel.WARNING, 2)
        val urgent = AlertEvent(HazardKind.FRONT_CAR, AlertLevel.URGENT, 1)
        assertEquals(urgent, AlertArbiter.select(listOf(info, warning, urgent)))
    }

    @Test
    fun `同级紧急事件稳定优先提示前车`() {
        val pedestrian = AlertEvent(HazardKind.PEDESTRIAN, AlertLevel.URGENT, 1)
        val frontCar = AlertEvent(HazardKind.FRONT_CAR, AlertLevel.URGENT, 9)
        assertEquals(frontCar, AlertArbiter.select(listOf(pedestrian, frontCar)))
        assertEquals(frontCar, AlertArbiter.select(listOf(frontCar, pedestrian)))
    }

    @Test
    fun `空事件帧不产生提示`() {
        assertEquals(null, AlertArbiter.select(emptyList()))
    }
}
