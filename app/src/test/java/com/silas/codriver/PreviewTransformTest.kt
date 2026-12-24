package com.silas.codriver

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PreviewTransformTest {
    @Test
    fun `16比9横屏预览按填满中心规则裁切4比3来源`() {
        val transform = PreviewTransform.fillCenter(640, 480, 1280, 720)!!
        assertEquals(2f, transform.scale, 0f)
        assertEquals(0f, transform.offsetX, 0f)
        assertEquals(-120f, transform.offsetY, 0f)
        assertEquals(ViewPoint(640f, 360f), transform.map(0.5f, 0.5f))
    }

    @Test
    fun `竖屏容器会对横向预览裁切两侧`() {
        val transform = PreviewTransform.fillCenter(640, 480, 720, 1280)!!
        assertEquals(2.6666667f, transform.scale, 0.0001f)
        assertEquals(-493.33334f, transform.offsetX, 0.001f)
        assertEquals(0f, transform.offsetY, 0f)
    }

    @Test
    fun `90度和270度相机帧交换显示宽高`() {
        assertEquals(FrameSize(480, 640), orientedFrameSize(640, 480, 90))
        assertEquals(FrameSize(480, 640), orientedFrameSize(640, 480, 270))
        assertEquals(FrameSize(640, 480), orientedFrameSize(640, 480, 180))
    }

    @Test
    fun `未布局的画面不生成无效变换`() {
        assertNull(PreviewTransform.fillCenter(640, 480, 0, 720))
    }
}
