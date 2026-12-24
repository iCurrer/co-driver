// 瞭望哨 NCNN JNI 桥：YOLO11n 推理。
// 流水线：NV21 帧 -> RGB -> 旋转摆正 -> letterbox 640 -> ncnn 推理 ->
// 解码候选框（每框 6 float: classId, conf, l, t, r, b，坐标归一化）-> Kotlin 做 NMS。
// 模型：assets/yolo11n.ncnn.param|.bin（转换方法见 docs/NCNN_INTEGRATION.md，
// post-process 已从模型图剥掉，输出为 84 通道 x 8400 anchors）。
#include <jni.h>
#include <android/asset_manager.h>
#include <android/asset_manager_jni.h>
#include <android/log.h>

#include <algorithm>
#include <cmath>
#include <mutex>
#include <vector>

#include <ncnn/net.h>
#include <opencv2/core/core.hpp>
#include <opencv2/imgproc/imgproc.hpp>

#define LOG_TAG "codriver"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

constexpr int kInputSize = 640;
constexpr int kNumClasses = 80;
constexpr int kChannels = 4 + kNumClasses;  // cx, cy, w, h + 80 类分数
constexpr float kPrefilterConf = 0.25f;     // Kotlin 侧阈值 0.35，这里先粗筛
constexpr size_t kMaxCandidates = 300;

ncnn::Net g_net;
bool g_loaded = false;
std::mutex g_mutex;

float clamp01(float v) { return std::max(0.f, std::min(1.f, v)); }

}  // namespace

extern "C" {

JNIEXPORT jboolean JNICALL
Java_com_silas_codriver_NcnnDetector_nativeInit(JNIEnv* env, jobject /*thiz*/,
                                                jobject asset_manager) {
    std::lock_guard<std::mutex> lock(g_mutex);
    if (g_loaded) return JNI_TRUE;

    AAssetManager* mgr = AAssetManager_fromJava(env, asset_manager);
    if (mgr == nullptr) {
        LOGE("AAssetManager_fromJava failed");
        return JNI_FALSE;
    }

    // 小模型 CPU 常比 GPU 快（nihui 经验），先走 CPU；Vulkan 二期再评估。
    g_net.opt.use_vulkan_compute = false;
    g_net.opt.num_threads = 4;
    g_net.opt.use_fp16_packed = true;
    g_net.opt.use_fp16_storage = true;
    g_net.opt.use_fp16_arithmetic = true;

    if (g_net.load_param(mgr, "yolo11n.ncnn.param") != 0) {
        LOGE("load_param yolo11n.ncnn.param failed (model in assets?)");
        return JNI_FALSE;
    }
    if (g_net.load_model(mgr, "yolo11n.ncnn.bin") != 0) {
        LOGE("load_model yolo11n.ncnn.bin failed (model in assets?)");
        return JNI_FALSE;
    }
    g_loaded = true;
    LOGI("yolo11n loaded");
    return JNI_TRUE;
}

// nv21: Kotlin 侧打包的 NV21 帧（Y 平面 + VU 交错），width/height 为帧尺寸，
// rotation 为摆正所需顺时针角度（CameraX rotationDegrees）。
// 返回扁平 float 数组，每框 6 个：[classId, conf, left, top, right, bottom]，
// 坐标相对于摆正后的画面归一化 0..1。失败返回 nullptr。
JNIEXPORT jfloatArray JNICALL
Java_com_silas_codriver_NcnnDetector_nativeDetect(JNIEnv* env, jobject /*thiz*/,
                                                  jbyteArray nv21, jint width,
                                                  jint height, jint rotation) {
    std::lock_guard<std::mutex> lock(g_mutex);
    if (!g_loaded || nv21 == nullptr || width <= 0 || height <= 0) return nullptr;

    jbyte* bytes = env->GetByteArrayElements(nv21, nullptr);
    if (bytes == nullptr) return nullptr;

    // NV21 -> RGB
    cv::Mat yuv(height * 3 / 2, width, CV_8UC1, bytes);
    cv::Mat rgb;
    cv::cvtColor(yuv, rgb, cv::COLOR_YUV2RGB_NV21);
    env->ReleaseByteArrayElements(nv21, bytes, JNI_ABORT);
    if (rgb.empty()) return nullptr;

    // 旋转摆正（rotationDegrees 是把帧转正所需的顺时针角度）
    switch (((rotation % 360) + 360) % 360) {
        case 90:  cv::rotate(rgb, rgb, cv::ROTATE_90_CLOCKWISE); break;
        case 180: cv::rotate(rgb, rgb, cv::ROTATE_180); break;
        case 270: cv::rotate(rgb, rgb, cv::ROTATE_90_COUNTERCLOCKWISE); break;
        default: break;
    }
    const int img_w = rgb.cols;
    const int img_h = rgb.rows;

    // letterbox 到 640x640，灰边 114（与 Ultralytics 训练预处理一致）
    const float scale = std::min(static_cast<float>(kInputSize) / img_w,
                                 static_cast<float>(kInputSize) / img_h);
    const int resized_w = static_cast<int>(std::round(img_w * scale));
    const int resized_h = static_cast<int>(std::round(img_h * scale));
    const int pad_x = (kInputSize - resized_w) / 2;
    const int pad_y = (kInputSize - resized_h) / 2;
    cv::Mat resized;
    cv::resize(rgb, resized, cv::Size(resized_w, resized_h));
    cv::Mat letterboxed(kInputSize, kInputSize, CV_8UC3, cv::Scalar(114, 114, 114));
    resized.copyTo(letterboxed(cv::Rect(pad_x, pad_y, resized_w, resized_h)));

    ncnn::Mat in = ncnn::Mat::from_pixels(letterboxed.data, ncnn::Mat::PIXEL_RGB,
                                          kInputSize, kInputSize);
    const float norm[3] = {1.f / 255.f, 1.f / 255.f, 1.f / 255.f};
    in.substract_mean_normalize(nullptr, norm);

    ncnn::Extractor ex = g_net.create_extractor();
    // pnnx 转换的默认 blob 名；若换转换方式，核对 .param 首尾层名后改这里。
    if (ex.input("in0", in) != 0) {
        LOGE("extractor input in0 failed");
        return nullptr;
    }
    ncnn::Mat out;
    if (ex.extract("out0", out) != 0) {
        LOGE("extractor extract out0 failed");
        return nullptr;
    }

    // 输出布局两种都兼容：[84, 8400]（通道为行）或 [8400, 84]（anchor 为行）
    int anchors = 0;
    bool channel_major = false;
    if (out.h == kChannels && out.w > kChannels) {
        anchors = out.w;
        channel_major = true;
    } else if (out.w == kChannels && out.h > kChannels) {
        anchors = out.h;
        channel_major = false;
    } else {
        LOGE("unexpected output shape w=%d h=%d c=%d", out.w, out.h, out.c);
        return nullptr;
    }
    auto at = [&](int channel, int anchor) -> float {
        return channel_major ? out.row(channel)[anchor] : out.row(anchor)[channel];
    };

    std::vector<float> result;
    result.reserve(kMaxCandidates * 6);
    for (int i = 0; i < anchors; ++i) {
        int best_class = -1;
        float best_conf = kPrefilterConf;
        for (int c = 0; c < kNumClasses; ++c) {
            const float conf = at(4 + c, i);
            if (conf > best_conf) {
                best_conf = conf;
                best_class = c;
            }
        }
        if (best_class < 0) continue;

        const float cx = at(0, i), cy = at(1, i);
        const float bw = at(2, i), bh = at(3, i);
        // letterbox 坐标 -> 原图坐标 -> 归一化
        const float left = ((cx - bw / 2.f) - pad_x) / scale / img_w;
        const float top = ((cy - bh / 2.f) - pad_y) / scale / img_h;
        const float right = ((cx + bw / 2.f) - pad_x) / scale / img_w;
        const float bottom = ((cy + bh / 2.f) - pad_y) / scale / img_h;
        if (right <= 0.f || bottom <= 0.f || left >= 1.f || top >= 1.f) continue;

        result.push_back(static_cast<float>(best_class));
        result.push_back(best_conf);
        result.push_back(clamp01(left));
        result.push_back(clamp01(top));
        result.push_back(clamp01(right));
        result.push_back(clamp01(bottom));
        if (result.size() >= kMaxCandidates * 6) break;
    }

    jfloatArray array = env->NewFloatArray(static_cast<jsize>(result.size()));
    if (array != nullptr && !result.empty()) {
        env->SetFloatArrayRegion(array, 0, static_cast<jsize>(result.size()),
                                 result.data());
    }
    return array;
}

JNIEXPORT void JNICALL
Java_com_silas_codriver_NcnnDetector_nativeRelease(JNIEnv* /*env*/,
                                                   jobject /*thiz*/) {
    std::lock_guard<std::mutex> lock(g_mutex);
    g_net.clear();
    g_loaded = false;
}

}  // extern "C"
