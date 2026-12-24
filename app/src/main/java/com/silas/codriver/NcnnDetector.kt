package com.silas.codriver

import android.content.res.AssetManager
import androidx.camera.core.ImageProxy

/**
 * NCNN + YOLO11n 检测器骨架。
 *
 * 状态：native 代码已写（jni/jni_bridge.cpp），但 ncnn/opencv-mobile 库与
 * 模型文件尚未就绪（见 docs/NCNN_INTEGRATION.md 清单），libcodriver.so
 * 加载失败或模型缺失时 [detect] 返回空列表，行为与 NoOpDetector 一致。
 * TODO: 模型放入 assets/yolo11n.ncnn.param|.bin、库解压到 jni/ 后
 * 用 -PenableNative=true 编译。
 */
class NcnnDetector(assetManager: AssetManager) : Detector {

    private val nativeReady: Boolean = try {
        System.loadLibrary("codriver")
        nativeInit(assetManager)
    } catch (e: UnsatisfiedLinkError) {
        false // native 库未就绪，骨架阶段正常
    }

    override fun detect(image: ImageProxy): List<Detection> {
        if (!nativeReady) return emptyList()
        val nv21 = packNv21(image)
        val raw = nativeDetect(
            nv21, image.width, image.height, image.imageInfo.rotationDegrees
        ) ?: return emptyList()
        return postProcess(raw)
    }

    /** YUV_420_888 三平面打包成 NV21（Y + VU 交错），供 native 转 RGB。 */
    private fun packNv21(image: ImageProxy): ByteArray {
        val w = image.width
        val h = image.height
        val out = ByteArray(w * h * 3 / 2)
        val yPlane = image.planes[0]
        val yBuf = yPlane.buffer
        for (row in 0 until h) {
            yBuf.position(row * yPlane.rowStride)
            yBuf.get(out, row * w, w)
        }
        val uPlane = image.planes[1]
        val vPlane = image.planes[2]
        val uBuf = uPlane.buffer
        val vBuf = vPlane.buffer
        var pos = w * h
        for (row in 0 until h / 2) {
            for (col in 0 until w / 2) {
                out[pos++] = vBuf.get(row * vPlane.rowStride + col * vPlane.pixelStride)
                out[pos++] = uBuf.get(row * uPlane.rowStride + col * uPlane.pixelStride)
            }
        }
        return out
    }

    override fun close() {
        if (nativeReady) nativeRelease()
    }

    // ---- JNI 声明（native 侧待实现，见 docs/NCNN_INTEGRATION.md） ----

    /** 加载 assets 中的 yolo11n.ncnn.param/.bin，成功返回 true。 */
    private external fun nativeInit(assetManager: AssetManager): Boolean

    /**
     * 对当前帧推理，返回候选框扁平数组，每框 6 个 float：
     * [cocoClassId, confidence, left, top, right, bottom]，坐标已归一化 0..1
     * （相对于旋转摆正后的画面）。NMS 不在 native 做，交给 [postProcess]。
     * [nv21] 为打包好的 NV21 帧，[rotation] 为摆正所需顺时针角度。
     */
    private external fun nativeDetect(
        nv21: ByteArray, width: Int, height: Int, rotation: Int
    ): FloatArray?

    private external fun nativeRelease()

    companion object {
        /** COCO 类别 → 瞭望哨目标类别；不在表内的类别直接丢弃。 */
        private val COCO_MAP: Map<Int, TargetClass> = mapOf(
            0 to TargetClass.PERSON,       // person
            1 to TargetClass.TWO_WHEELER,  // bicycle
            2 to TargetClass.CAR,          // car
            3 to TargetClass.TWO_WHEELER,  // motorcycle
            5 to TargetClass.CAR,          // bus
            7 to TargetClass.CAR,          // truck
            9 to TargetClass.TRAFFIC_LIGHT // traffic light
        )

        private const val CONF_THRESHOLD = 0.35f
        private const val NMS_IOU_THRESHOLD = 0.45f

        /**
         * 后处理：置信度过滤 → 类别映射 → 同类 NMS。
         * 纯 Kotlin，可单测。trackId 先填 0，由 Tracker 分配。
         * TODO: 红绿灯颜色判定（裁剪灯框看色）后填 lightColor。
         */
        fun postProcess(raw: FloatArray): List<Detection> {
            val candidates = ArrayList<Detection>()
            var i = 0
            while (i + 6 <= raw.size) {
                val cls = COCO_MAP[raw[i].toInt()]
                val conf = raw[i + 1]
                if (cls != null && conf >= CONF_THRESHOLD) {
                    candidates += Detection(
                        trackId = 0,
                        cls = cls,
                        left = raw[i + 2].coerceIn(0f, 1f),
                        top = raw[i + 3].coerceIn(0f, 1f),
                        right = raw[i + 4].coerceIn(0f, 1f),
                        bottom = raw[i + 5].coerceIn(0f, 1f),
                        confidence = conf,
                    )
                }
                i += 6
            }
            return nms(candidates)
        }

        /** 同类非极大值抑制：按置信度降序，IoU 超阈值的低分框丢弃。 */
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
            val l = maxOf(a.left, b.left); val t = maxOf(a.top, b.top)
            val r = minOf(a.right, b.right); val bo = minOf(a.bottom, b.bottom)
            val inter = maxOf(0f, r - l) * maxOf(0f, bo - t)
            val union = a.area + b.area - inter
            return if (union > 0f) inter / union else 0f
        }
    }
}
