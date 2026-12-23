package com.silas.codriver

import androidx.camera.core.ImageProxy

/**
 * 检测器接口：吃一帧摄像头图像，吐归一化坐标的检测框（trackId 由 Tracker 分配）。
 * 实现路线：NCNN + YOLO11n（COCO 预训练，零训练），见 docs/REFERENCES.md。
 */
interface Detector {
    fun detect(image: ImageProxy): List<Detection>
    fun close() {}
}

/** 占位实现：检测模型接入前，流水线先跑通（预览/跟踪/警报/UI）。 */
class NoOpDetector : Detector {
    override fun detect(image: ImageProxy): List<Detection> = emptyList()
}
