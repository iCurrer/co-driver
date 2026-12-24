cmake_minimum_required(VERSION 3.10)
project(codriver)

# 依赖库约定（见 docs/NCNN_INTEGRATION.md）：解压到本目录下，不要提交进仓库。
#   ncnn-YYYYMMDD-android-vulkan/   https://github.com/Tencent/ncnn/releases
#   opencv-mobile-XYZ-android/      https://github.com/nihui/opencv-mobile
# 库未就位时在下面给出明确报错，而不是一串找不到头文件的天书。

file(GLOB NCNN_ROOTS "${CMAKE_SOURCE_DIR}/ncnn-*-android-vulkan")
if(NOT NCNN_ROOTS)
    message(FATAL_ERROR
        "ncnn 库未找到：请从 https://github.com/Tencent/ncnn/releases 下载 "
        "ncnn-YYYYMMDD-android-vulkan.zip，解压到 app/src/main/jni/ 下"
        "（目录名形如 ncnn-20240820-android-vulkan）。详见 docs/NCNN_INTEGRATION.md")
endif()
list(GET NCNN_ROOTS 0 NCNN_ROOT)
set(ncnn_DIR ${NCNN_ROOT}/${ANDROID_ABI}/lib/cmake/ncnn)
find_package(ncnn REQUIRED)

file(GLOB OPENCV_ROOTS "${CMAKE_SOURCE_DIR}/opencv-mobile-*-android")
if(NOT OPENCV_ROOTS)
    message(FATAL_ERROR
        "opencv-mobile 未找到：请从 https://github.com/nihui/opencv-mobile 下载 "
        "opencv-mobile-XYZ-android.zip，解压到 app/src/main/jni/ 下"
        "（目录名形如 opencv-mobile-4.10.0-android）。详见 docs/NCNN_INTEGRATION.md")
endif()
list(GET OPENCV_ROOTS 0 OPENCV_ROOT)
set(OpenCV_DIR ${OPENCV_ROOT}/sdk/native/jni)
find_package(OpenCV REQUIRED core imgproc)

add_library(codriver SHARED jni_bridge.cpp)

target_link_libraries(codriver
    ncnn
    ${OpenCV_LIBS}
    android
    log
    jnigraphics
)
