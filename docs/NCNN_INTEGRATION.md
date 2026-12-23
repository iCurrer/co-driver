# NCNN YOLO 接入指南

调研对象：[nihui/ncnn-android-yolo11](https://github.com/nihui/ncnn-android-yolo11)（2026-12-24 查阅，master）。
目标：把 YOLO11n 检测接进 co-driver，替换 `NoOpDetector`，检测框喂给 `Tracker → AlertEngine`。

## nihui 工程结构（参考）

```
app/src/main/
├─ assets/            yolo11n.ncnn.param / yolo11n.ncnn.bin（及 s/m、各任务变体）
├─ java/com/tencent/  Java 层（JNI 声明 + Activity）
└─ jni/
   ├─ CMakeLists.txt
   ├─ ndkcamera.cpp/h     NDK Camera 取流
   ├─ yolo11.cpp/h        检测封装
   ├─ yolo11_det.cpp      检测任务（含后处理）
   └─ yolo11ncnn.cpp      JNI 入口
```

要点：模型文件放 `assets/`，native 侧用 `AAssetManager` 加载；后处理（解码+NMS）在 native 侧外部实现，不进模型图（转换时已把 post-process 剥掉，见下）。

## 依赖库

| 库 | 来源 | 放哪 |
|---|---|---|
| ncnn（android-vulkan 版） | https://github.com/Tencent/ncnn/releases 下载 `ncnn-YYYYMMDD-android-vulkan.zip` | 解压到 `app/src/main/jni/`，在 CMakeLists 里改 `ncnn_DIR` |
| opencv-mobile | https://github.com/nihui/opencv-mobile 下载 `opencv-mobile-XYZ-android.zip` | 同上，改 `OpenCV_DIR` |
| mesa-turnip（可选，GPU） | nihui/mesa-turnip-android-driver | `libvulkan_freedreno.so` 放 `app/src/main/jniLibs/arm64-v8a/` |
| momoten（可选，OpenCL） | nihui/momoten | `libmomoten.so` 按 ABI 放 `jniLibs/<abi>/` |

注意：nihui 明确说小模型 GPU 常比 CPU 慢。co-driver 先走 **CPU**，turnip/momoten 二期再评估，不要一上来全塞。

## CMake 要点

```cmake
cmake_minimum_required(VERSION 3.10)
project(codriver)

set(ncnn_DIR ${CMAKE_SOURCE_DIR}/ncnn-YYYYMMDD-android-vulkan/${ANDROID_ABI}/lib/cmake/ncnn)
find_package(ncnn REQUIRED)

set(OpenCV_DIR ${CMAKE_SOURCE_DIR}/opencv-mobile-XYZ-android/sdk/native/jni)
find_package(OpenCV REQUIRED core imgproc)

add_library(codriver SHARED yolo11.cpp yolo11_det.cpp jni_bridge.cpp)
target_link_libraries(codriver ncnn ${OpenCV_LIBS} android log jnigraphics)
```

- `app/build.gradle.kts` 需加 `externalNativeBuild { cmake { path = file("src/main/jni/CMakeLists.txt") } }` 和 `ndk { abiFilters += listOf("arm64-v8a") }`（先只打 arm64，包小、编译快）。
- CI（GitHub Actions）需装 NDK：workflow 里加 `android-actions/setup-android` 或用 runner 预装的 `$ANDROID_NDK_HOME`，并在 local.properties/环境变量指明。**workflow 文件我方推不了，需 silas 手动维护。**
- ncnn/opencv-mobile 的 zip 体积大，不要直接提交进仓库：在 CI 里下载解压，或用 Git LFS。本地开发同理，解压目录加进 `.gitignore`。

## 模型转换（自己转，不用 nihui 的现成文件也行）

```bash
pip3 install -U ultralytics pnnx ncnn
yolo export model=yolo11n.pt format=torchscript
pnnx yolo11n.torchscript
# 手工改 yolo11n_pnnx.py：
#  1) reshape 改动态尺寸：view(1,144,-1).transpose(1,2)，concat 改 dim=1
#  2) area attention 改动态 shape（view 的 -1 与 size(2)/size(3)）
#  3) 剥掉 post-process，return v_238（后处理在外部做，更快）
python3 -c 'import yolo11n_pnnx; yolo11n_pnnx.export_torchscript()'
pnnx yolo11n_pnnx.py.pt inputshape=[1,3,640,640] inputshape2=[1,3,320,320]
mv yolo11n_pnnx.py.ncnn.param yolo11n.ncnn.param
mv yolo11n_pnnx.py.ncnn.bin   yolo11n.ncnn.bin
# 放到 app/src/main/assets/
```

模型文件**目前仓库里没有**，待转换后放入 `app/src/main/assets/yolo11n.ncnn.param|.bin`。`.bin` 是二进制，GitHub snapshot 推送走不通，需 silas 网页上传或走 git 直推/LFS。

## 与 co-driver 的对接

- Kotlin 侧骨架已写：`NcnnDetector.kt`（external 方法声明 + COCO 类别映射 + 纯 Kotlin NMS）。
- native 侧待写：`jni_bridge.cpp` 实现 `nativeInit(AssetManager)` / `nativeDetect(...)`，内部参考 nihui 的 `yolo11_det.cpp`：letterbox → ncnn 推理 → 解码（DFL）→ 输出候选框数组回 Kotlin，NMS 在 Kotlin 侧做（已实现）或 native 侧做，二选一别重复。
- 输入帧：我们用 CameraX `ImageAnalysis`（YUV_420_888），nihui 用 NDK Camera。不要照搬它的取流，把 YUV 转 RGB 的活放在 native（opencv `cvtColor`）或 Kotlin 侧，二选一。
- 红绿灯颜色：COCO 只给 `traffic light` 类别，颜色状态需裁剪灯框看色（Kotlin 侧 TODO）或二期微调四分类模型。

## 许可证注意

- nihui/ncnn-android-yolo11：借鉴结构与算法，复制代码前核对仓库 LICENSE 并保留声明。
- ncnn：BSD-3-Clause。opencv-mobile：Apache-2.0（OpenCV）。
- **Ultralytics YOLO11 权重：AGPL-3.0**。公开仓库自用没问题；将来商用/闭源分发需买商业授权或换模型。这是红线，见 docs/REFERENCES.md。

## 还差什么（清单）

1. [ ] 模型文件转换并放入 assets（.bin 需网页上传/LFS）
2. [ ] ncnn + opencv-mobile 库下载与 .gitignore、CI 下载步骤
3. [ ] native 代码：jni_bridge.cpp + yolo11 检测封装
4. [ ] build.gradle.kts 加 externalNativeBuild 与 abiFilters
5. [ ] YUV→RGB 转换与 letterbox 坐标还原
6. [ ] 红绿灯颜色判定
7. [ ] MainActivity 把 NoOpDetector 换成 NcnnDetector（需传 AssetManager）
