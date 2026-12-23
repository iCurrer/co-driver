# co-driver · 瞭望哨

手机副驾驶：架在中控台上，用摄像头观察前方并以分级警报声提示风险；不使用语音播报。

## 当前功能

| 目标 | 当前实现 | 提示方式 |
|---|---|---|
| 行人 | COCO person 检测框 + 跟踪，按进入车道/接近趋势分级 | 警告双滴 / 紧急连滴 |
| 前车 | car、bus、truck 检测框 + 面积增长趋势 | 警告 / 紧急 |
| 两轮车 | bicycle、motorcycle 检测框归为两轮车，按进入车道/横向接近趋势分级 | 警告 / 紧急 |
| 红绿灯 | COCO traffic-light 检测框 + HSV 颜色启发式；识别到红转绿时提示 | 单声提示音 |

警报逻辑位于 `AlertEngine`，检测使用 YOLO11n + NCNN，推理在 Android arm64 设备 CPU 上运行。当前检测置信度阈值与同类 NMS 阈值分别为 0.35 和 0.45；AlertEngine 的规则和阈值未在本次接入中修改。

## 构建

Android native 构建需要 JDK 17、Gradle 8.9、Android SDK 34、NDK 27.2.12479018、CMake 3.22.1。仓库的 `.github/workflows/build.yml` 在 master 有 push 时下载固定版本的 ncnn Android Vulkan 和 OpenCV Mobile 库，执行：

```bash
gradle testDebugUnitTest -PenableNative=true
gradle assembleDebug -PenableNative=true
```

成功后会上传名为 `co-driver-debug-apk` 的 `app-debug.apk` artifact（保留 14 天）。本地构建需先按 workflow 下载并解压相同的 native 库到 `app/src/main/jni/`。

## 模型与许可

`app/src/main/assets/yolo11n.ncnn.param` 和 `.bin` 是用 Ultralytics YOLO11n 权重导出 TorchScript 后，再由 pnnx 转换得到的 640×640 NCNN 模型。模型的 NCNN 输入/输出 blob 名是 `in0` / `out0`。权重及模型文件按 Ultralytics YOLO11 的 AGPL-3.0 许可提供，当前仓库用途为个人测试；使用者需自行遵守其许可条款。

## 重要边界

这只是实验性驾驶提示原型，不是 ADAS，也未做道路实测或安全认证。COCO 预训练模型只识别通用物体，不判断驾驶意图；对行人横穿、两轮车窜出和前车接近的提示来自简单框跟踪启发式。交通灯颜色判定也只是图像颜色启发式，可能漏检或误检。雨夜、逆光、遮挡、摄像头角度和设备性能都会影响结果。请勿在真实驾驶中依赖这些提示，驾驶员始终需要自行观察道路。

应用仅请求 CAMERA 权限；摄像头帧在设备本地处理，不包含语音识别或语音合成。
