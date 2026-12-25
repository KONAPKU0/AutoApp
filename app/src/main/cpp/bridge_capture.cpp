// Adapted from MAA-Meow native/bridge_capture.cpp (Aliothmoon), AGPL-3.0.
// The user service has no MaaCore worker. Keep the last native image for
// both EGL and on-demand screenshots, without allocating a worker SHM pack.
#include "bridge_capture.h"
#include "bridge_preview.h"

#include <android/bitmap.h>
#include <android/hardware_buffer.h>
#include <android/native_window_jni.h>
#include <media/NdkImageReader.h>
#include <atomic>
#include <chrono>
#include <time.h>
#include <cstring>
#include <mutex>
#include <thread>

namespace {

struct Capture {
    AImageReader *reader = nullptr;
    std::atomic<bool> closing{false};
    std::atomic<int> callbacks{0};
    std::atomic<int> images{0};
};

Capture *active = nullptr; // create/release serialized by the binder service
std::atomic<int64_t> sequence{0};
std::mutex frameMutex;
ImagePtr latest;
int64_t arrivedMs = 0;

ImagePtr currentFrame() {
    std::lock_guard<std::mutex> lock(frameMutex);
    return latest;
}

void onImage(void *user, AImageReader *reader) {
    auto *capture = static_cast<Capture *>(user);
    ++capture->callbacks;
    AImage *image = nullptr;
    if (!capture->closing.load() &&
            AImageReader_acquireLatestImage(reader, &image) == AMEDIA_OK && image) {
        ++capture->images;
        ImagePtr frame(image, [capture](AImage *released) {
            AImage_delete(released);
            --capture->images;
        });
        ImagePtr old;
        {
            std::lock_guard<std::mutex> lock(frameMutex);
            old = std::move(latest);
            latest = frame;
            timespec now{};
            clock_gettime(CLOCK_MONOTONIC, &now);
            arrivedMs = int64_t(now.tv_sec) * 1000 + now.tv_nsec / 1000000;
            ++sequence;
        }
        DispatchPreview(frame);
    }
    --capture->callbacks;
}

void closeCapture() {
    if (!active) return;
    auto *capture = active;
    active = nullptr;
    capture->closing = true;
    if (capture->reader) {
        AImageReader_setImageListener(capture->reader, nullptr);
        while (capture->callbacks.load()) {
            std::this_thread::sleep_for(std::chrono::milliseconds(1));
        }
    }
    {
        std::lock_guard<std::mutex> lock(frameMutex);
        latest.reset();
    }
    DrainPreviewQueue();
    BlankPreview(sequence.load());

    // Don't invalidate an image held by a stalled EGL renderer.
    auto deadline = std::chrono::steady_clock::now() + std::chrono::seconds(1);
    while (capture->images.load() && std::chrono::steady_clock::now() < deadline) {
        std::this_thread::sleep_for(std::chrono::milliseconds(1));
    }
    if (capture->images.load()) {
        LOGW("Retiring capture after a stalled renderer");
        // Retire it off-thread once EGL really has dropped the outstanding buffers.
        std::thread([capture] {
            while (capture->images.load()) {
                std::this_thread::sleep_for(std::chrono::milliseconds(50));
            }
            AImageReader_delete(capture->reader);
            delete capture;
        }).detach();
    } else {
        if (capture->reader) AImageReader_delete(capture->reader);
        delete capture;
    }
}

} // namespace

int64_t GetFrameCount() { return sequence.load(); }

extern "C" JNIEXPORT jobject JNICALL
Java_com_konpaku_autoapp_device_CaptureBridge_open(JNIEnv *env, jobject, jint width, jint height) {
    closeCapture();
    active = new Capture;
    const uint64_t usage = AHARDWAREBUFFER_USAGE_CPU_READ_OFTEN |
        AHARDWAREBUFFER_USAGE_GPU_SAMPLED_IMAGE;
    AImageReader_ImageListener listener{active, onImage};
    ANativeWindow *window = nullptr;
    if (AImageReader_newWithUsage(width, height, AIMAGE_FORMAT_RGBA_8888, usage,
                                  6, &active->reader) != AMEDIA_OK ||
        AImageReader_setImageListener(active->reader, &listener) != AMEDIA_OK ||
        AImageReader_getWindow(active->reader, &window) != AMEDIA_OK || !window) {
        closeCapture();
        return nullptr;
    }
    return ANativeWindow_toSurface(env, window);
}

extern "C" JNIEXPORT void JNICALL
Java_com_konpaku_autoapp_device_CaptureBridge_close(JNIEnv *, jobject) {
    closeCapture();
}

extern "C" JNIEXPORT void JNICALL
Java_com_konpaku_autoapp_device_CaptureBridge_shutdown(JNIEnv *env, jobject) {
    ShutdownPreview(env);
    closeCapture();
}

extern "C" JNIEXPORT void JNICALL
Java_com_konpaku_autoapp_device_CaptureBridge_attach(JNIEnv *env, jobject, jobject surface) {
    SetPreviewSurface(env, surface);
    if (surface) DispatchPreview(currentFrame());
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_konpaku_autoapp_device_CaptureBridge_hasFrame(JNIEnv *, jobject) {
    return currentFrame() ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_konpaku_autoapp_device_CaptureBridge_copy(JNIEnv *env, jobject, jobject bitmap, jlongArray stamp) {
    if (!stamp || env->GetArrayLength(stamp) < 3) return JNI_FALSE;
    ImagePtr frame;
    jlong captured[2];
    {
        std::lock_guard<std::mutex> lock(frameMutex);
        frame = latest;
        captured[0] = sequence.load();
        captured[1] = arrivedMs;
    }
    env->SetLongArrayRegion(stamp, 1, 2, captured);
    if (env->ExceptionCheck()) return JNI_FALSE;
    AHardwareBuffer *buffer = nullptr;
    AndroidBitmapInfo info{};
    if (!frame || AImage_getHardwareBuffer(frame.get(), &buffer) != AMEDIA_OK || !buffer ||
        AndroidBitmap_getInfo(env, bitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS ||
        info.format != ANDROID_BITMAP_FORMAT_RGBA_8888) return JNI_FALSE;

    AHardwareBuffer_Desc desc{};
    AHardwareBuffer_describe(buffer, &desc);
    if (desc.width < info.width || desc.height < info.height || desc.stride < info.width ||
        (desc.format != AHARDWAREBUFFER_FORMAT_R8G8B8A8_UNORM &&
         desc.format != AHARDWAREBUFFER_FORMAT_R8G8B8X8_UNORM)) return JNI_FALSE;

    void *source = nullptr;
    if (AHardwareBuffer_lock(buffer, AHARDWAREBUFFER_USAGE_CPU_READ_OFTEN, -1, nullptr, &source) != 0)
        return JNI_FALSE;

    void *dest = nullptr;
    bool ok = source && AndroidBitmap_lockPixels(env, bitmap, &dest) == ANDROID_BITMAP_RESULT_SUCCESS;
    if (ok) {
        for (uint32_t y = 0; y < info.height; ++y) {
            std::memcpy(static_cast<uint8_t *>(dest) + y * info.stride,
                        static_cast<uint8_t *>(source) + y * desc.stride * 4, info.width * 4);
        }
        AndroidBitmap_unlockPixels(env, bitmap);
    }
    AHardwareBuffer_unlock(buffer, nullptr);
    return ok ? JNI_TRUE : JNI_FALSE;
}
