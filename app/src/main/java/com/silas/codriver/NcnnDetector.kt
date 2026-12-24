package com.silas.codriver

import android.content.res.AssetManager
import androidx.camera.core.ImageProxy
import java.nio.ByteBuffer

/** NCNN + YOLO11n detector. Native returns normalized [class, score, l, t, r, b, lightColor] rows. */
class NcnnDetector(assetManager: AssetManager) : Detector {
    val isReady: Boolean
    @Volatile var lastDisplaySize: FrameSize = FrameSize(0, 0)
        private set

    init {
        isReady = try {
            System.loadLibrary("codriver")
            nativeInit(assetManager)
        } catch (_: UnsatisfiedLinkError) {
            false
        }
    }

    override fun detect(image: ImageProxy): List<Detection> {
        if (!isReady) return emptyList()
        val frame = image.toNv21() ?: return emptyList()
        lastDisplaySize = orientedFrameSize(frame.width, frame.height, image.imageInfo.rotationDegrees)
        val raw = nativeDetect(
            frame.bytes,
            frame.width,
            frame.height,
            image.imageInfo.rotationDegrees,
        ) ?: return emptyList()
        return postProcess(raw)
    }

    override fun close() {
        if (isReady) nativeRelease()
    }

    private external fun nativeInit(assetManager: AssetManager): Boolean
    private external fun nativeDetect(nv21: ByteArray, width: Int, height: Int, rotation: Int): FloatArray?
    private external fun nativeRelease()

    private data class Nv21Frame(val bytes: ByteArray, val width: Int, val height: Int)

    private fun ImageProxy.toNv21(): Nv21Frame? {
        if (planes.size < 3) return null

        val crop = cropRect
        // Keep chroma sampling aligned to 2x2 and stay inside the CameraX viewport crop.
        val left = ((crop.left + 1) and -2).coerceAtLeast(0)
        val top = ((crop.top + 1) and -2).coerceAtLeast(0)
        val right = (crop.right and -2).coerceAtMost(width)
        val bottom = (crop.bottom and -2).coerceAtMost(height)
        val frameWidth = right - left
        val frameHeight = bottom - top
        if (frameWidth < 2 || frameHeight < 2) return null

        val yPlane = planes[0]
        val uPlane = planes[1]
        val vPlane = planes[2]
        val bytes = ByteArray(frameWidth * frameHeight * 3 / 2)
        val chromaWidth = frameWidth / 2
        val chromaHeight = frameHeight / 2
        val chromaOffset = frameWidth * frameHeight

        return try {
            copyPlane(
                yPlane.buffer, yPlane.rowStride, yPlane.pixelStride,
                left, top, frameWidth, frameHeight, bytes, 0,
            )
            // NV21 stores V then U for each 2x2 luma block; CameraX exposes planes separately.
            copyInterleavedChroma(
                vPlane.buffer, vPlane.rowStride, vPlane.pixelStride,
                uPlane.buffer, uPlane.rowStride, uPlane.pixelStride,
                left / 2, top / 2, chromaWidth, chromaHeight, bytes, chromaOffset,
            )
            Nv21Frame(bytes, frameWidth, frameHeight)
        } catch (_: IndexOutOfBoundsException) {
            null
        }
    }

    private fun copyPlane(
        source: ByteBuffer,
        rowStride: Int,
        pixelStride: Int,
        sourceLeft: Int,
        sourceTop: Int,
        width: Int,
        height: Int,
        destination: ByteArray,
        destinationOffset: Int,
    ) {
        val base = source.position()
        var out = destinationOffset
        for (row in 0 until height) {
            val rowStart = base + (sourceTop + row) * rowStride + sourceLeft * pixelStride
            for (column in 0 until width) {
                destination[out++] = source.get(rowStart + column * pixelStride)
            }
        }
    }

    private fun copyInterleavedChroma(
        v: ByteBuffer,
        vRowStride: Int,
        vPixelStride: Int,
        u: ByteBuffer,
        uRowStride: Int,
        uPixelStride: Int,
        sourceLeft: Int,
        sourceTop: Int,
        width: Int,
        height: Int,
        destination: ByteArray,
        destinationOffset: Int,
    ) {
        val vBase = v.position()
        val uBase = u.position()
        var out = destinationOffset
        for (row in 0 until height) {
            val vRowStart = vBase + (sourceTop + row) * vRowStride + sourceLeft * vPixelStride
            val uRowStart = uBase + (sourceTop + row) * uRowStride + sourceLeft * uPixelStride
            for (column in 0 until width) {
                destination[out++] = v.get(vRowStart + column * vPixelStride)
                destination[out++] = u.get(uRowStart + column * uPixelStride)
            }
        }
    }

    companion object {
        private val COCO_MAP: Map<Int, TargetClass> = mapOf(
            0 to TargetClass.PERSON,
            1 to TargetClass.TWO_WHEELER,
            2 to TargetClass.CAR,
            3 to TargetClass.TWO_WHEELER,
            5 to TargetClass.CAR,
            7 to TargetClass.CAR,
            9 to TargetClass.TRAFFIC_LIGHT,
        )
        // Preserve the existing detector confidence and class-wise NMS thresholds.
        private const val CONF_THRESHOLD = 0.35f
        private const val NMS_IOU_THRESHOLD = 0.45f
        private const val VALUES_PER_DETECTION = 7

        fun postProcess(raw: FloatArray): List<Detection> {
            val candidates = ArrayList<Detection>()
            var i = 0
            while (i + VALUES_PER_DETECTION <= raw.size) {
                val classValue = raw[i]
                val confidence = raw[i + 1]
                val left = raw[i + 2]
                val top = raw[i + 3]
                val right = raw[i + 4]
                val bottom = raw[i + 5]
                if (classValue.isFinite() && confidence.isFinite() && left.isFinite() &&
                    top.isFinite() && right.isFinite() && bottom.isFinite()
                ) {
                    val cls = COCO_MAP[classValue.toInt()]
                    if (cls != null && confidence >= CONF_THRESHOLD) {
                        val lightColor = if (cls == TargetClass.TRAFFIC_LIGHT) {
                            when (raw[i + 6].toInt()) {
                                1 -> "red"
                                2 -> "yellow"
                                3 -> "green"
                                else -> null
                            }
                        } else null
                        candidates += Detection(
                            trackId = 0,
                            cls = cls,
                            left = left.coerceIn(0f, 1f),
                            top = top.coerceIn(0f, 1f),
                            right = right.coerceIn(0f, 1f),
                            bottom = bottom.coerceIn(0f, 1f),
                            confidence = confidence,
                            lightColor = lightColor,
                        )
                    }
                }
                i += VALUES_PER_DETECTION
            }
            return nms(candidates)
        }

        fun nms(dets: List<Detection>): List<Detection> {
            val sorted = dets.sortedByDescending { it.confidence }
            val kept = ArrayList<Detection>()
            for (det in sorted) {
                if (kept.none { it.cls == det.cls && iou(it, det) > NMS_IOU_THRESHOLD }) {
                    kept += det
                }
            }
            return kept
        }

        private fun iou(a: Detection, b: Detection): Float {
            val left = maxOf(a.left, b.left)
            val top = maxOf(a.top, b.top)
            val right = minOf(a.right, b.right)
            val bottom = minOf(a.bottom, b.bottom)
            val intersection = maxOf(0f, right - left) * maxOf(0f, bottom - top)
            val union = a.area + b.area - intersection
            return if (union > 0f) intersection / union else 0f
        }
    }
}
