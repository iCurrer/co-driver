package com.silas.codriver

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NcnnDetectorTest {

    @Test
    fun postProcessKeepsExistingConfidenceBoundary() {
        val raw = floatArrayOf(
            0f, 0.35f, 0.1f, 0.2f, 0.3f, 0.6f, 0f,
            0f, 0.34f, 0.4f, 0.2f, 0.6f, 0.6f, 0f,
        )

        val detections = NcnnDetector.postProcess(raw)

        assertEquals(1, detections.size)
        assertEquals(TargetClass.PERSON, detections.single().cls)
        assertEquals(0.35f, detections.single().confidence, 0f)
    }

    @Test
    fun postProcessMapsTrafficLightColor() {
        val raw = floatArrayOf(9f, 0.8f, 0.2f, 0.1f, 0.4f, 0.8f, 3f)

        val detection = NcnnDetector.postProcess(raw).single()

        assertEquals(TargetClass.TRAFFIC_LIGHT, detection.cls)
        assertEquals("green", detection.lightColor)
    }

    @Test
    fun postProcessLeavesUnknownTrafficLightColorUnset() {
        val raw = floatArrayOf(9f, 0.8f, 0.2f, 0.1f, 0.4f, 0.8f, 0f)

        val detection = NcnnDetector.postProcess(raw).single()

        assertNull(detection.lightColor)
    }
}
