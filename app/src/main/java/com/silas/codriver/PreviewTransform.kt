package com.silas.codriver

/** Pure geometry shared by the detector HUD and PreviewView's FILL_CENTER presentation. */
data class PreviewTransform(
    val scale: Float,
    val offsetX: Float,
    val offsetY: Float,
    val sourceWidth: Int,
    val sourceHeight: Int,
    val viewWidth: Int,
    val viewHeight: Int,
) {
    fun map(normalizedX: Float, normalizedY: Float): ViewPoint = ViewPoint(
        x = offsetX + normalizedX * sourceWidth * scale,
        y = offsetY + normalizedY * sourceHeight * scale,
    )

    companion object {
        fun fillCenter(
            sourceWidth: Int,
            sourceHeight: Int,
            viewWidth: Int,
            viewHeight: Int,
        ): PreviewTransform? {
            if (sourceWidth <= 0 || sourceHeight <= 0 || viewWidth <= 0 || viewHeight <= 0) {
                return null
            }
            val scale = maxOf(
                viewWidth.toFloat() / sourceWidth,
                viewHeight.toFloat() / sourceHeight,
            )
            val drawnWidth = sourceWidth * scale
            val drawnHeight = sourceHeight * scale
            return PreviewTransform(
                scale = scale,
                offsetX = (viewWidth - drawnWidth) / 2f,
                offsetY = (viewHeight - drawnHeight) / 2f,
                sourceWidth = sourceWidth,
                sourceHeight = sourceHeight,
                viewWidth = viewWidth,
                viewHeight = viewHeight,
            )
        }
    }
}

data class ViewPoint(val x: Float, val y: Float)

data class FrameSize(val width: Int, val height: Int)

fun orientedFrameSize(width: Int, height: Int, rotationDegrees: Int): FrameSize {
    val rotation = ((rotationDegrees % 360) + 360) % 360
    return if (rotation == 90 || rotation == 270) FrameSize(height, width) else FrameSize(width, height)
}
