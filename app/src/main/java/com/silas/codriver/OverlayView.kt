package com.silas.codriver

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import kotlin.math.min

/** Low-distraction camera HUD. Coordinates use the detector's rotated display-frame space. */
class OverlayView(context: Context) : View(context) {
    private val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(3f)
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val lanePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x1648D7C3
        style = Paint.Style.FILL
    }
    private val laneStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x5048D7C3
        style = Paint.Style.STROKE
        strokeWidth = dp(1f)
    }
    private val labelBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xD9000000.toInt() }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = dp(12f)
        typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
    }

    @Volatile private var detections: List<Detection> = emptyList()
    @Volatile private var alertLevels: Map<Int, AlertLevel> = emptyMap()
    @Volatile private var sourceWidth: Int = 0
    @Volatile private var sourceHeight: Int = 0

    fun update(
        dets: List<Detection>,
        levels: Map<Int, AlertLevel>,
        frameWidth: Int,
        frameHeight: Int,
    ) {
        detections = dets.toList()
        alertLevels = levels.toMap()
        sourceWidth = frameWidth
        sourceHeight = frameHeight
        postInvalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val transform = PreviewTransform.fillCenter(sourceWidth, sourceHeight, width, height) ?: return
        canvas.save()
        canvas.clipRect(0f, 0f, width.toFloat(), height.toFloat())

        val lane = RectF(
            transform.map(0.30f, 0.42f).x,
            transform.map(0.30f, 0.42f).y,
            transform.map(0.70f, 1f).x,
            transform.map(0.70f, 1f).y,
        )
        canvas.drawRoundRect(lane, dp(12f), dp(12f), lanePaint)
        canvas.drawRoundRect(lane, dp(12f), dp(12f), laneStroke)

        for (det in detections) {
            val topLeft = transform.map(det.left, det.top)
            val bottomRight = transform.map(det.right, det.bottom)
            val rect = RectF(topLeft.x, topLeft.y, bottomRight.x, bottomRight.y)
            if (rect.width() < dp(2f) || rect.height() < dp(2f)) continue
            val level = alertLevels[det.trackId]
            boxPaint.color = when (level) {
                AlertLevel.URGENT -> Color.rgb(255, 89, 89)
                AlertLevel.WARNING -> Color.rgb(255, 190, 64)
                AlertLevel.INFO -> Color.rgb(87, 220, 177)
                null -> when (det.cls) {
                    TargetClass.PERSON -> Color.rgb(95, 190, 255)
                    TargetClass.CAR -> Color.rgb(87, 220, 177)
                    TargetClass.TWO_WHEELER -> Color.rgb(255, 190, 64)
                    TargetClass.TRAFFIC_LIGHT -> Color.rgb(214, 172, 255)
                }
            }
            val corner = min(rect.width(), rect.height()).coerceAtLeast(dp(12f)) * 0.28f
            canvas.drawLine(rect.left, rect.top, rect.left + corner, rect.top, boxPaint)
            canvas.drawLine(rect.left, rect.top, rect.left, rect.top + corner, boxPaint)
            canvas.drawLine(rect.right, rect.top, rect.right - corner, rect.top, boxPaint)
            canvas.drawLine(rect.right, rect.top, rect.right, rect.top + corner, boxPaint)
            canvas.drawLine(rect.left, rect.bottom, rect.left + corner, rect.bottom, boxPaint)
            canvas.drawLine(rect.left, rect.bottom, rect.left, rect.bottom - corner, boxPaint)
            canvas.drawLine(rect.right, rect.bottom, rect.right - corner, rect.bottom, boxPaint)
            canvas.drawLine(rect.right, rect.bottom, rect.right, rect.bottom - corner, boxPaint)

            val label = det.cls.shortName()
            val textWidth = labelPaint.measureText(label)
            val labelHeight = dp(21f)
            val labelLeft = rect.left.coerceIn(0f, (width - textWidth - dp(14f)).coerceAtLeast(0f))
            val labelTop = (rect.top - labelHeight).coerceAtLeast(0f)
            val labelRect = RectF(labelLeft, labelTop, labelLeft + textWidth + dp(14f), labelTop + labelHeight)
            labelBg.color = boxPaint.color and 0x00FFFFFF or (0xD9000000.toInt())
            canvas.drawRoundRect(labelRect, dp(5f), dp(5f), labelBg)
            labelPaint.color = Color.WHITE
            canvas.drawText(label, labelRect.left + dp(7f), labelRect.bottom - dp(5f), labelPaint)
        }
        canvas.restore()
    }

    private fun TargetClass.shortName(): String = when (this) {
        TargetClass.PERSON -> "行人"
        TargetClass.CAR -> "车辆"
        TargetClass.TWO_WHEELER -> "两轮车"
        TargetClass.TRAFFIC_LIGHT -> "信号灯"
    }

    private fun dp(value: Float): Float = value * resources.displayMetrics.density
}
