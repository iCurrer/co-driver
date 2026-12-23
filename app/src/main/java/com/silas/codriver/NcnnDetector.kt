package com.silas.codriver

import android.content.res.AssetManager
import androidx.camera.core.ImageProxy
import java.nio.ByteBuffer

/** NCNN + YOLO11n detector. Native returns normalized [class, score, l, t, r, b, lightColor] rows. */
class NcnnDetector(assetManager: AssetManager) : Detector {

    val isReady: Boolean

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
    private external fun nativeDetect(
        nv21: ByteArray,
        width: Int,
        height: Int,
        rotation: Int,
    ): FloatArray?
    private external fun nativeRelease()

    private data class Nv21Frame(val bytes: ByteArray, val width: Int, val height: Int)

    private fun ImageProxy.toNv21(): Nv21Frame? {
        if (planes.size < 3) return null

        // NV21 and OpenCV's YUV2RGB_NV21 conversion require even dimensions.
        val frameWidth = width and -2
        val frameHeight = height and -2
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
                frameWidth, frameHeight, bytes, 0,
            )
            // NV21 stores V then U for each 2x2 luma block. CameraX exposes U and V
            // as separate planes even when their underlying storage is interleaved.
            copyInterleavedChroma(
                vPlane.buffer, vPlane.rowStride, vPlane.pixelStride,
                uPlane.buffer, uPlane.rowStride, uPlane.pixelStride,
                chromaWidth, chromaHeight, bytes, chromaOffset,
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
        width: Int,
        height: Int,
        destination: ByteArray,
        destinationOffset: Int,
    ) {
        val base = source.position()
        var out = destinationOffset
        for (row in 0 until height) {
            val rowStart = base + row * rowStride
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
        width: Int,
        height: Int,
        destination: ByteArray,
        destinationOffset: Int,
    ) {
        val vBase = v.position()
        val uBase = u.position()
        var out = destinationOffset
        for (row in 0 until height) {
            val vRowStart = vBase + row * vRowStride
            val uRowStart = uBase + row * uRowStride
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

        // Keep the detector's existing confidence and class-wise NMS thresholds.
        private const val CONF_THRESHOLD = 0.35f
        private const val NMS_IOU_THRESHOLD = 0.45f
        private const val VALUES_PER_DETECTION = 7

        fun postProcess(raw: FloatArray): List<Detection> {
            val candidates = ArrayList<Detection>()
            var i = 0
            while (i + VALUES_PER_DETECTION <= raw.size) {
                val cls = COCO_MAP[raw[i].toInt()]
                val conf = raw[i + 1]
                if (cls != null && conf >= CONF_THRESHOLD) {
                    val lightColor = if (cls == TargetClass.TRAFFIC_LIGHT) {
                        when (raw[i + 6].toInt()) {
                            1 -> "red"
                            2 -> "yellow"
                            3 -> "green"
                            else -> null
                        }
                    } else {
                        null
                    }
                    candidates += Detection(
                        trackId = 0,
                        cls = cls,
                        left = raw[i + 2].coerceIn(0f, 1f),
                        top = raw[i + 3].coerceIn(0f, 1f),
                        right = raw[i + 4].coerceIn(0f, 1f),
                        bottom = raw[i + 5].coerceIn(0f, 1f),
                        confidence = conf,
                        lightColor = lightColor,
                    )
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
