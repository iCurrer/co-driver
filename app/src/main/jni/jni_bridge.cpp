#include <android/asset_manager_jni.h>
#include <android/log.h>
#include <jni.h>

#include <net.h>
#include <opencv2/core/core.hpp>
#include <opencv2/imgproc/imgproc.hpp>

#include <algorithm>
#include <array>
#include <cmath>
#include <cstdint>
#include <mutex>
#include <vector>

namespace {

constexpr char kLogTag[] = "codriver-ncnn";
constexpr char kInputBlob[] = "in0";
constexpr char kOutputBlob[] = "out0";
constexpr char kParamAsset[] = "yolo11n.ncnn.param";
constexpr char kModelAsset[] = "yolo11n.ncnn.bin";
constexpr int kInputSize = 640;
constexpr int kCocoClasses = 80;
constexpr int kDflBins = 16;
constexpr float kNativeMinConfidence = 0.20f;
constexpr float kNorm = 1.0f / 255.0f;

ncnn::Net g_net;
std::mutex g_netMutex;
bool g_netReady = false;

struct Letterbox {
    cv::Mat image;
    float scale = 1.f;
    int left = 0;
    int top = 0;
};

enum class TensorLayout {
    CandidateRows,
    AttributeRows,
    ChannelMajor,
};

struct TensorView {
    const ncnn::Mat* tensor = nullptr;
    int attributes = 0;
    int candidates = 0;
    TensorLayout layout = TensorLayout::CandidateRows;

    float at(int candidate, int attribute) const {
        if (tensor->dims == 2) {
            if (layout == TensorLayout::CandidateRows) {
                return tensor->row(candidate)[attribute];
            }
            return tensor->row(attribute)[candidate];
        }
        if (tensor->dims == 3) {
            if (layout == TensorLayout::ChannelMajor) {
                return tensor->channel(attribute).row(0)[candidate];
            }
            if (layout == TensorLayout::CandidateRows) {
                return tensor->channel(0).row(candidate)[attribute];
            }
            return tensor->channel(0).row(attribute)[candidate];
        }
        return 0.f;
    }
};

bool makeTensorView(const ncnn::Mat& tensor, TensorView& view) {
    view.tensor = &tensor;
    if (tensor.dims == 2) {
        if (tensor.w == 84 || tensor.w == 144) {
            view.attributes = tensor.w;
            view.candidates = tensor.h;
            view.layout = TensorLayout::CandidateRows;
        } else if (tensor.h == 84 || tensor.h == 144) {
            view.attributes = tensor.h;
            view.candidates = tensor.w;
            view.layout = TensorLayout::AttributeRows;
        }
    } else if (tensor.dims == 3) {
        if ((tensor.c == 84 || tensor.c == 144) && tensor.h == 1) {
            view.attributes = tensor.c;
            view.candidates = tensor.w;
            view.layout = TensorLayout::ChannelMajor;
        } else if (tensor.c == 1 && (tensor.w == 84 || tensor.w == 144)) {
            view.attributes = tensor.w;
            view.candidates = tensor.h;
            view.layout = TensorLayout::CandidateRows;
        } else if (tensor.c == 1 && (tensor.h == 84 || tensor.h == 144)) {
            view.attributes = tensor.h;
            view.candidates = tensor.w;
            view.layout = TensorLayout::AttributeRows;
        }
    }
    return view.attributes > 0 && view.candidates > 0;
}

cv::Mat rotateToDisplay(const cv::Mat& source, int rotation) {
    cv::Mat result;
    const int normalized = ((rotation % 360) + 360) % 360;
    if (normalized == 90) {
        cv::Mat transposed;
        cv::transpose(source, transposed);
        cv::flip(transposed, result, 1);
    } else if (normalized == 180) {
        cv::flip(source, result, -1);
    } else if (normalized == 270) {
        cv::Mat transposed;
        cv::transpose(source, transposed);
        cv::flip(transposed, result, 0);
    } else {
        result = source;
    }
    return result;
}

Letterbox makeLetterbox(const cv::Mat& rgb) {
    Letterbox result;
    result.scale = std::min(
        static_cast<float>(kInputSize) / static_cast<float>(rgb.cols),
        static_cast<float>(kInputSize) / static_cast<float>(rgb.rows));
    const int resizedWidth = std::max(1, std::min(kInputSize,
        static_cast<int>(std::round(rgb.cols * result.scale))));
    const int resizedHeight = std::max(1, std::min(kInputSize,
        static_cast<int>(std::round(rgb.rows * result.scale))));
    result.left = (kInputSize - resizedWidth) / 2;
    result.top = (kInputSize - resizedHeight) / 2;

    cv::Mat resized;
    cv::resize(rgb, resized, cv::Size(resizedWidth, resizedHeight), 0, 0, cv::INTER_LINEAR);
    result.image = cv::Mat(kInputSize, kInputSize, CV_8UC3, cv::Scalar(114, 114, 114));
    resized.copyTo(result.image(cv::Rect(result.left, result.top, resizedWidth, resizedHeight)));
    return result;
}

float sigmoid(float value) {
    return 1.f / (1.f + std::exp(-value));
}

void decodeDflBox(const TensorView& output, int candidate, float stride,
                  int gridX, int gridY, float& left, float& top,
                  float& right, float& bottom) {
    std::array<float, 4> distances{};
    for (int side = 0; side < 4; ++side) {
        float maxLogit = -INFINITY;
        for (int bin = 0; bin < kDflBins; ++bin) {
            maxLogit = std::max(maxLogit, output.at(candidate, side * kDflBins + bin));
        }
        float denominator = 0.f;
        float weighted = 0.f;
        for (int bin = 0; bin < kDflBins; ++bin) {
            const float probability = std::exp(
                output.at(candidate, side * kDflBins + bin) - maxLogit);
            denominator += probability;
            weighted += static_cast<float>(bin) * probability;
        }
        distances[side] = denominator > 0.f ? weighted / denominator : 0.f;
    }

    const float centerX = (static_cast<float>(gridX) + 0.5f) * stride;
    const float centerY = (static_cast<float>(gridY) + 0.5f) * stride;
    left = centerX - distances[0] * stride;
    top = centerY - distances[1] * stride;
    right = centerX + distances[2] * stride;
    bottom = centerY + distances[3] * stride;
}

int classifyTrafficLight(const cv::Mat& rgb, const cv::Rect& requestedRect) {
    const cv::Rect bounds(0, 0, rgb.cols, rgb.rows);
    const cv::Rect rect = requestedRect & bounds;
    if (rect.width < 4 || rect.height < 4) return 0;

    cv::Mat hsv;
    cv::cvtColor(rgb(rect), hsv, CV_RGB2HSV);
    std::array<int, 3> counts{{0, 0, 0}}; // red, yellow, green
    for (int y = 0; y < hsv.rows; ++y) {
        const cv::Vec3b* row = hsv.ptr<cv::Vec3b>(y);
        for (int x = 0; x < hsv.cols; ++x) {
            const int hue = row[x][0];
            const int saturation = row[x][1];
            const int value = row[x][2];
            if (saturation < 90 || value < 110) continue;
            if (hue <= 10 || hue >= 170) ++counts[0];
            else if (hue >= 16 && hue <= 35) ++counts[1];
            else if (hue >= 36 && hue <= 95) ++counts[2];
        }
    }

    int best = 0;
    for (int i = 1; i < 3; ++i) {
        if (counts[i] > counts[best]) best = i;
    }
    int second = 0;
    for (int i = 0; i < 3; ++i) {
        if (i != best) second = std::max(second, counts[i]);
    }
    const int minimumPixels = std::max(2, static_cast<int>(rect.area() * 0.01f));
    if (counts[best] < minimumPixels || counts[best] < second * 1.25f) return 0;
    return best + 1;
}

void appendDetection(std::vector<float>& detections, int cocoClass, float confidence,
                     float left, float top, float right, float bottom,
                     const Letterbox& letterbox, const cv::Mat& rgb) {
    left = (left - static_cast<float>(letterbox.left)) / letterbox.scale;
    right = (right - static_cast<float>(letterbox.left)) / letterbox.scale;
    top = (top - static_cast<float>(letterbox.top)) / letterbox.scale;
    bottom = (bottom - static_cast<float>(letterbox.top)) / letterbox.scale;
    left = std::max(0.f, std::min(left, static_cast<float>(rgb.cols)));
    right = std::max(0.f, std::min(right, static_cast<float>(rgb.cols)));
    top = std::max(0.f, std::min(top, static_cast<float>(rgb.rows)));
    bottom = std::max(0.f, std::min(bottom, static_cast<float>(rgb.rows)));
    if (right <= left || bottom <= top) return;

    int colorCode = 0;
    if (cocoClass == 9) {
        const cv::Rect roi(
            static_cast<int>(std::floor(left)),
            static_cast<int>(std::floor(top)),
            std::max(1, static_cast<int>(std::ceil(right)) - static_cast<int>(std::floor(left))),
            std::max(1, static_cast<int>(std::ceil(bottom)) - static_cast<int>(std::floor(top))));
        colorCode = classifyTrafficLight(rgb, roi);
    }

    detections.push_back(static_cast<float>(cocoClass));
    detections.push_back(confidence);
    detections.push_back(left / static_cast<float>(rgb.cols));
    detections.push_back(top / static_cast<float>(rgb.rows));
    detections.push_back(right / static_cast<float>(rgb.cols));
    detections.push_back(bottom / static_cast<float>(rgb.rows));
    detections.push_back(static_cast<float>(colorCode));
}

bool runInference(const cv::Mat& rgb, std::vector<float>& detections) {
    const Letterbox letterbox = makeLetterbox(rgb);
    ncnn::Mat input = ncnn::Mat::from_pixels(
        letterbox.image.data, ncnn::Mat::PIXEL_RGB, kInputSize, kInputSize);
    const float means[3] = {0.f, 0.f, 0.f};
    const float norms[3] = {kNorm, kNorm, kNorm};
    input.substract_mean_normalize(means, norms);

    ncnn::Extractor extractor = g_net.create_extractor();
    if (extractor.input(kInputBlob, input) != 0) return false;
    ncnn::Mat tensor;
    if (extractor.extract(kOutputBlob, tensor) != 0) return false;

    TensorView output;
    if (!makeTensorView(tensor, output)) {
        __android_log_print(ANDROID_LOG_ERROR, kLogTag,
            "Unsupported YOLO output shape: dims=%d w=%d h=%d c=%d",
            tensor.dims, tensor.w, tensor.h, tensor.c);
        return false;
    }

    const bool hasDfl = output.attributes == 144;
    const int classOffset = hasDfl ? kDflBins * 4 : 4;
    const int availableClasses = output.attributes - classOffset;
    if (availableClasses < kCocoClasses) {
        __android_log_print(ANDROID_LOG_ERROR, kLogTag,
            "Unexpected YOLO output attributes: %d", output.attributes);
        return false;
    }

    for (int candidate = 0; candidate < output.candidates; ++candidate) {
        int cocoClass = -1;
        float confidence = -1.f;
        for (int classId = 0; classId < kCocoClasses; ++classId) {
            const float raw = output.at(candidate, classOffset + classId);
            const float score = hasDfl ? sigmoid(raw) : raw;
            if (score > confidence) {
                confidence = score;
                cocoClass = classId;
            }
        }
        if (confidence < kNativeMinConfidence) continue;

        float left = 0.f;
        float top = 0.f;
        float right = 0.f;
        float bottom = 0.f;
        if (hasDfl) {
            int stride = 8;
            int gridWidth = 80;
            int gridOffset = candidate;
            if (candidate >= 6400 && candidate < 8000) {
                stride = 16;
                gridWidth = 40;
                gridOffset = candidate - 6400;
            } else if (candidate >= 8000) {
                stride = 32;
                gridWidth = 20;
                gridOffset = candidate - 8000;
            }
            const int gridX = gridOffset % gridWidth;
            const int gridY = gridOffset / gridWidth;
            decodeDflBox(output, candidate, static_cast<float>(stride), gridX, gridY,
                         left, top, right, bottom);
        } else {
            float centerX = output.at(candidate, 0);
            float centerY = output.at(candidate, 1);
            float boxWidth = output.at(candidate, 2);
            float boxHeight = output.at(candidate, 3);
            // The YOLO11 TorchScript Detect head returns pixel-space xywh.
            // Accommodate exporters that return normalized coordinates instead.
            if (std::max(std::max(std::fabs(centerX), std::fabs(centerY)),
                         std::max(std::fabs(boxWidth), std::fabs(boxHeight))) <= 2.f) {
                centerX *= static_cast<float>(kInputSize);
                centerY *= static_cast<float>(kInputSize);
                boxWidth *= static_cast<float>(kInputSize);
                boxHeight *= static_cast<float>(kInputSize);
            }
            left = centerX - boxWidth * 0.5f;
            top = centerY - boxHeight * 0.5f;
            right = centerX + boxWidth * 0.5f;
            bottom = centerY + boxHeight * 0.5f;
        }

        appendDetection(detections, cocoClass, confidence, left, top, right, bottom,
                        letterbox, rgb);
    }
    return true;
}

} // namespace

extern "C" JNIEXPORT jboolean JNICALL
Java_com_silas_codriver_NcnnDetector_nativeInit(
    JNIEnv* env, jobject /* thiz */, jobject assetManager) {
    std::lock_guard<std::mutex> guard(g_netMutex);
    g_net.clear();
    g_netReady = false;

    AAssetManager* manager = AAssetManager_fromJava(env, assetManager);
    if (manager == nullptr) {
        __android_log_print(ANDROID_LOG_ERROR, kLogTag, "AssetManager unavailable");
        return JNI_FALSE;
    }

    g_net.opt.use_vulkan_compute = false;
    g_net.opt.num_threads = 4;
    if (g_net.load_param(manager, kParamAsset) != 0) {
        __android_log_print(ANDROID_LOG_ERROR, kLogTag, "Failed to load %s", kParamAsset);
        g_net.clear();
        return JNI_FALSE;
    }
    if (g_net.load_model(manager, kModelAsset) != 0) {
        __android_log_print(ANDROID_LOG_ERROR, kLogTag, "Failed to load %s", kModelAsset);
        g_net.clear();
        return JNI_FALSE;
    }

    g_netReady = true;
    __android_log_print(ANDROID_LOG_INFO, kLogTag,
        "YOLO11n loaded from assets; CPU inference enabled");
    return JNI_TRUE;
}

extern "C" JNIEXPORT jfloatArray JNICALL
Java_com_silas_codriver_NcnnDetector_nativeDetect(
    JNIEnv* env, jobject /* thiz */, jbyteArray nv21, jint width, jint height, jint rotation) {
    if (nv21 == nullptr || width < 2 || height < 2 || (width & 1) != 0 || (height & 1) != 0) {
        return nullptr;
    }
    const jsize byteCount = env->GetArrayLength(nv21);
    const jsize requiredBytes = width * height * 3 / 2;
    if (byteCount < requiredBytes) return nullptr;

    std::vector<float> detections;
    {
        std::lock_guard<std::mutex> guard(g_netMutex);
        if (!g_netReady) return nullptr;

        jbyte* bytes = env->GetByteArrayElements(nv21, nullptr);
        if (bytes == nullptr) return nullptr;
        cv::Mat yuv(height + height / 2, width, CV_8UC1, bytes);
        cv::Mat sensorRgb;
        cv::cvtColor(yuv, sensorRgb, cv::COLOR_YUV2RGB_NV21);
        const cv::Mat displayRgb = rotateToDisplay(sensorRgb, rotation);
        if (!runInference(displayRgb, detections)) {
            __android_log_print(ANDROID_LOG_ERROR, kLogTag, "NCNN inference failed");
        }
        env->ReleaseByteArrayElements(nv21, bytes, JNI_ABORT);
    }

    jfloatArray result = env->NewFloatArray(static_cast<jsize>(detections.size()));
    if (result == nullptr) return nullptr;
    if (!detections.empty()) {
        env->SetFloatArrayRegion(result, 0, static_cast<jsize>(detections.size()), detections.data());
    }
    return result;
}

extern "C" JNIEXPORT void JNICALL
Java_com_silas_codriver_NcnnDetector_nativeRelease(JNIEnv* /* env */, jobject /* thiz */) {
    std::lock_guard<std::mutex> guard(g_netMutex);
    g_net.clear();
    g_netReady = false;
}
