#pragma once

#include <jni.h>
#include <android/log.h>
#include <media/NdkImage.h>
#include <memory>

#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, "AutoApp.Capture", __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, "AutoApp.Capture", __VA_ARGS__)
using ImagePtr = std::shared_ptr<AImage>;
int64_t GetFrameCount();
