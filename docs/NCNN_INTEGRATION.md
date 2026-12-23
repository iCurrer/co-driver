# Android NCNN 接入

## 运行时结构

- CameraX `ImageAnalysis` 提供 `YUV_420_888` 帧。
- `NcnnDetector` 按 stride 将三平面拷贝为 NV21；native 侧使用 OpenCV 转 RGB、旋转到预览方向并 letterbox 到 640×640。
- `jni_bridge.cpp` 从 assets 加载 `yolo11n.ncnn.param` / `.bin`，通过 NCNN CPU 推理。结果映射回帧坐标后交给 Kotlin 的置信度过滤、同类 NMS、`Tracker` 和 `AlertEngine`。
- 交通灯颜色采用检测框内 HSV 颜色像素占比的简单启发式；只在颜色明确时把 red/yellow/green 传给 `AlertEngine`。
- 本地推理固定使用 CPU；依赖的 ncnn 包带 Vulkan，但当前不启用 GPU。只构建 `arm64-v8a`。

## 固定依赖

| 组件 | 来源/版本 | 本地目录 | SHA-256 |
|---|---|---|---|
| ncnn Android Vulkan | [Tencent/ncnn release 20261020](https://github.com/Tencent/ncnn/releases/tag/20261020) | `app/src/main/jni/ncnn-20261020-android-vulkan/` | `6e0c5f9b397faf32b923de2ef6210af9bf375851869dceff06a8005331981086` |
| OpenCV Mobile Android | [nihui/opencv-mobile release v38](https://github.com/nihui/opencv-mobile/releases/tag/v38) | `app/src/main/jni/opencv-mobile-2.4.13.7-android/` | `eac29efcea1acd0f95c6abaf2cea2edd895f8b8d32c02c9f6899056e1da02a41` |

两份预编译依赖由 CI 每次下载校验后解压；`.gitignore` 忽略解压目录，不会将它们复制进仓库提交。

## 模型导出与验证

使用 Ultralytics YOLO11n COCO 预训练权重导出 TorchScript，再由 pnnx 转换为 NCNN：

```bash
pip install ultralytics pnnx ncnn
yolo export model=yolo11n.pt format=torchscript imgsz=640 device=cpu
pnnx yolo11n.torchscript inputshape='[1,3,640,640]'
cp yolo11n.ncnn.param app/src/main/assets/
cp yolo11n.ncnn.bin app/src/main/assets/
```

当前转换文件已核对：`.param` 的输入 blob 是 `in0`，最终输出 blob 是 `out0`；Python NCNN smoke test 成功加载参数和权重，并得到二维输出 `w=8400, h=84`（每个属性包含 8400 个候选）。native bridge 同时支持该解码后输出，以及 144 属性的原始 DFL 输出。

模型文件许可为 Ultralytics YOLO11 的 AGPL-3.0；该权重按个人测试用途加入，不代表免除许可义务。详见 [Ultralytics YOLO11](https://docs.ultralytics.com/models/yolo11/)。

## 构建

`.github/workflows/build.yml` 在 push 到 `master` 时使用 JDK 17、Gradle 8.9、Android SDK 34、NDK 30.0.16248370 和 CMake 3.22.1：

```bash
gradle testDebugUnitTest -PenableNative=true
gradle assembleDebug -PenableNative=true
```

debug APK 上传为 `co-driver-debug-apk` artifact，保留 14 天。native 构建开关默认关闭；执行 native 构建时需传 `-PenableNative=true`，以便使用 arm64 NCNN/OpenCV 包。

## 尚未验证的范围

目前只有通用 COCO 物体检测与启发式颜色分类，未验证真实道路上的识别率、实时帧率、热降频、夜间表现或交通灯状态稳定性；模型框也不等同于驾驶风险判断。该原型不能替代驾驶员观察，禁止作为唯一驾驶安全依据。
