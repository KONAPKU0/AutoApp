#pragma once
#include "bridge_capture.h"

void SetPreviewSurface(JNIEnv *env, jobject surface);
void ShutdownPreview(JNIEnv *env);
void DispatchPreview(const ImagePtr &image);
void DrainPreviewQueue();
void BlankPreview(int64_t expectedFrameCount);
