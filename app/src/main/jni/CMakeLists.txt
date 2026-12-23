cmake_minimum_required(VERSION 3.22.1)
project(codriver LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)

set(ncnn_DIR
    "${CMAKE_CURRENT_LIST_DIR}/ncnn-20261020-android-vulkan/${ANDROID_ABI}/lib/cmake/ncnn")
find_package(ncnn REQUIRED)

set(OpenCV_DIR
    "${CMAKE_CURRENT_LIST_DIR}/opencv-mobile-2.4.13.7-android/sdk/native/jni")
find_package(OpenCV REQUIRED core imgproc)

add_library(codriver SHARED jni_bridge.cpp)
target_link_libraries(codriver PRIVATE ncnn ${OpenCV_LIBS} android log)
target_compile_options(codriver PRIVATE -Wall -Wextra -Wno-unused-parameter)
