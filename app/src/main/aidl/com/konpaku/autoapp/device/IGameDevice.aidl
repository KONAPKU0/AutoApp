package com.konpaku.autoapp.device;

import android.view.Surface;

interface IGameDevice {
    // Returns a non-primary display ID, or -1 if the game cannot be hosted.
    int start(String pkg, int width, int height, int dpi) = 1;
    void preview(in Surface surface) = 2;
    boolean valid(String pkg) = 3;
    // JPEG, null for unavailable, empty for manual-only authentication or billing UI.
    byte[] frame() = 4;
    boolean touch(int action, int x, int y, int contact) = 5;
    void stop() = 6;
    // In-memory local playback only. Do not persist, export, or use for cloud requests.
    byte[] localFrame(String pkg) = 7;
    // Coordinates bytes with [capture session, frame sequence, monotonic arrival ms, local-only].
    // Empty pkg disallows local-only images. Never persist a local-only reply.
    byte[] snapshot(String pkg, out long[] stamp) = 8;
    // Shizuku BinderContainer.USER_SERVICE_TRANSACTION_destroy.
    void destroy() = 16777114;
}
