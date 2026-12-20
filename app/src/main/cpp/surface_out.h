// Shared by the native video decoders (dav1d_jni.cc, vpx_jni.cc), which draw their pictures into the player's Surface with the
// CPU (ANativeWindow_lock): the two things that path needs beyond the NDK.
#pragma once
#include <android/native_window.h>
#include <sys/system_properties.h>
#include <cstddef>
#include <cstdint>

namespace yt {

// ANativeWindow_lock connects the Surface as a CPU producer, and that connection outlives our reference: MediaCodec (the
// planner's fallback to another codec, on the same Surface) would then fail with EINVAL. The NDK has no call to undo it, so this
// goes through the ANativeWindow struct (frozen ABI, system/window.h) the way libgui's native_window_api_disconnect() does.
struct WindowAbi {
    struct { int magic, version; void* reserved[4]; void (*incRef)(void*); void (*decRef)(void*); } common;
    const uint32_t flags; const int min_swap, max_swap; const float xdpi, ydpi; intptr_t oem[4];
    void* set_swap_interval; void* dequeue_old; void* lock_old; void* queue_old; void* query;
    int (*perform)(ANativeWindow*, int, ...);
};

inline void disconnect_cpu(ANativeWindow* w) {
    constexpr int kWindowMagic = ('_' << 24) | ('w' << 16) | ('n' << 8) | 'd';
    constexpr int kApiDisconnect = 14, kApiCpu = 2;   // NATIVE_WINDOW_API_DISCONNECT, NATIVE_WINDOW_API_CPU
    auto* abi = reinterpret_cast<WindowAbi*>(w);
    if (w && abi->common.magic == kWindowMagic && abi->perform) abi->perform(w, kApiDisconnect, kApiCpu);
}

// The emulator's gralloc corrupts memory with CPU-written YV12 buffers (Android's own SoftwareRenderer avoids YV12 there for
// the same reason), so in the emulator pictures go out as RGBX instead. Same test as Android's runningInEmulator().
inline bool in_emulator() {
    static const bool qemu = [] {
        char v[PROP_VALUE_MAX] = {};
        if (__system_property_get("ro.kernel.qemu", v) > 0 && v[0] == '1') return true;
        return __system_property_get("ro.boot.qemu", v) > 0 && v[0] == '1';
    }();
    return qemu;
}

// YUV 4:2:0 (BT.709, limited range) to RGBX_8888; u/v null = grey. Emulator only, so plain C is fine.
inline void yuv420_to_rgbx(uint32_t* dst, int dst_stride, const uint8_t* y_plane, ptrdiff_t y_stride, const uint8_t* u_plane,
                           const uint8_t* v_plane, ptrdiff_t uv_stride, int width, int height) {
    auto clamp = [](int x) { return x < 0 ? 0 : x > 255 ? 255 : x; };
    for (int row = 0; row < height; row++) {
        const uint8_t* y = y_plane + row * y_stride;
        const uint8_t* u = u_plane ? u_plane + (row / 2) * uv_stride : nullptr;
        const uint8_t* v = v_plane ? v_plane + (row / 2) * uv_stride : nullptr;
        uint32_t* out = dst + row * dst_stride;
        for (int x = 0; x < width; x++) {
            const int l = 298 * (y[x] - 16), cb = u ? u[x / 2] - 128 : 0, cr = v ? v[x / 2] - 128 : 0;
            out[x] = clamp((l + 459 * cr + 128) >> 8) | clamp((l - 55 * cb - 136 * cr + 128) >> 8) << 8 |
                     clamp((l + 541 * cb + 128) >> 8) << 16 | 0xFF000000u;
        }
    }
}

}  // namespace yt
