// AV1 decoding with dav1d (VideoLAN) for devices without a hardware AV1 decoder; Kotlin side: player/av1/Dav1d*.kt.
// One Ctx per decoder: dav1d runs frame and tile threads itself, so a picture can come out a few frames after its data went
// in; finished pictures wait in `ready` with their timestamps. Pictures go to Kotlin as Dav1dPicture* (heap copies of dav1d's
// reference), are drawn into the Surface as YV12 and released when Media3 releases the output buffer.
#include <jni.h>
#include <android/native_window.h>
#include <android/native_window_jni.h>
#include "surface_out.h"
#include <dav1d/dav1d.h>
#include <algorithm>
#include <cerrno>
#include <cstring>
#include <deque>
#include <mutex>

namespace {

constexpr int kYv12 = 0x32315659;  // HAL_PIXEL_FORMAT_YV12: Y, then V, then U, chroma rows aligned to 16

struct Ctx {
    Dav1dContext* dav1d = nullptr;
    std::deque<Dav1dData> pending;     // samples dav1d did not take yet, oldest first
    std::deque<Dav1dPicture*> ready;   // decoded, not yet handed out
    std::mutex window_lock;            // render() runs on the playback thread, decode on the decoder thread
    jobject surface = nullptr;         // global ref of the Surface `window` belongs to
    ANativeWindow* window = nullptr;
    int geometry_w = 0, geometry_h = 0;
    bool cpu_connected = false;        // ANativeWindow_lock succeeded once: we are the Surface's producer
};

void drop_ready(Ctx* c) {
    for (Dav1dPicture* p : c->ready) { dav1d_picture_unref(p); delete p; }
    c->ready.clear();
}

// Takes one finished picture from dav1d into `ready`; false when none is finished (or on error, see *err).
// dav1d waits for its frame threads only when this is called twice without data in between (its "drain" mode).
bool collect(Ctx* c, int* err) {
    auto* p = new Dav1dPicture{};
    int r = dav1d_get_picture(c->dav1d, p);
    if (r == 0) { c->ready.push_back(p); return true; }
    delete p;
    if (r != DAV1D_ERR(EAGAIN)) *err = r;
    return false;
}

// Feeds the pending samples to dav1d, oldest first. When dav1d is full it hands out a picture first: the first try does not
// wait, the second one waits for the oldest frame in flight. Keeps up to `max_frame_delay` frames decoding in parallel.
int feed(Ctx* c) {
    while (!c->pending.empty()) {
        Dav1dData& d = c->pending.front();
        while (d.sz > 0) {
            int r = dav1d_send_data(c->dav1d, &d);
            if (r == 0) continue;
            if (r != DAV1D_ERR(EAGAIN)) return r;
            int err = 0;
            bool got = collect(c, &err);
            if (!got && !err) got = collect(c, &err);
            if (err) return err;
            if (!got) return 0;   // full without anything to hand out: try again with the next sample
        }
        c->pending.pop_front();
    }
    return 0;
}

void drop_pending(Ctx* c) {
    for (Dav1dData& d : c->pending) dav1d_data_unref(&d);
    c->pending.clear();
}

void release_window(JNIEnv* env, Ctx* c) {
    if (c->window) { if (c->cpu_connected) yt::disconnect_cpu(c->window); ANativeWindow_release(c->window); }
    if (c->surface) env->DeleteGlobalRef(c->surface);
    c->window = nullptr; c->surface = nullptr; c->geometry_w = c->geometry_h = 0; c->cpu_connected = false;
}

void copy_plane(uint8_t* dst, int dst_stride, const uint8_t* src, ptrdiff_t src_stride, int width, int height) {
    for (int y = 0; y < height; y++) memcpy(dst + y * dst_stride, src + y * src_stride, width);
}

}  // namespace

#define JNI(ret, name) extern "C" JNIEXPORT ret JNICALL Java_io_github_dhiegosilva_yourtube_player_av1_Dav1dNative_##name

JNI(jstring, version)(JNIEnv* env, jobject) { return env->NewStringUTF(dav1d_version()); }

JNI(jlong, open)(JNIEnv*, jobject, jint threads, jint max_frame_delay, jboolean apply_grain) {
    Dav1dSettings s;
    dav1d_default_settings(&s);
    s.n_threads = threads;
    s.max_frame_delay = max_frame_delay;
    s.apply_grain = apply_grain ? 1 : 0;
    s.logger.callback = nullptr;
    auto* c = new Ctx();
    if (dav1d_open(&c->dav1d, &s) != 0) { delete c; return 0; }
    return reinterpret_cast<jlong>(c);
}

JNI(void, close)(JNIEnv* env, jobject, jlong handle) {
    auto* c = reinterpret_cast<Ctx*>(handle);
    if (!c) return;
    drop_ready(c);
    drop_pending(c);
    dav1d_close(&c->dav1d);
    { std::lock_guard<std::mutex> g(c->window_lock); release_window(env, c); }
    delete c;
}

JNI(void, flush)(JNIEnv*, jobject, jlong handle) {
    auto* c = reinterpret_cast<Ctx*>(handle);
    drop_ready(c);
    drop_pending(c);
    dav1d_flush(c->dav1d);
}

// One sample (temporal unit) in; 0 or a negative dav1d error.
JNI(jint, send)(JNIEnv* env, jobject, jlong handle, jobject buffer, jint size, jlong time_us) {
    auto* c = reinterpret_cast<Ctx*>(handle);
    auto* src = static_cast<const uint8_t*>(env->GetDirectBufferAddress(buffer));
    if (src && size > 0) {
        Dav1dData d{};
        uint8_t* dst = dav1d_data_create(&d, size);
        if (!dst) return DAV1D_ERR(ENOMEM);
        memcpy(dst, src, size);   // Media3 reuses its input buffers
        d.m.timestamp = time_us;
        c->pending.push_back(d);
    }
    int r = feed(c);
    if (r < 0) { drop_pending(c); return r; }
    return 0;
}

// The oldest finished picture: Dav1dPicture* (meta = {timeUs, width, height}), 0 when none is ready, negative on error.
// Never waits: right after send() dav1d is not in drain mode, so a frame still decoding simply comes out with a later call.
JNI(jlong, next)(JNIEnv* env, jobject, jlong handle, jlongArray meta) {
    auto* c = reinterpret_cast<Ctx*>(handle);
    if (c->ready.empty()) { int err = 0; if (!collect(c, &err) && err) return err; }
    if (c->ready.empty()) return 0;
    Dav1dPicture* p = c->ready.front();
    c->ready.pop_front();
    jlong m[3] = {p->m.timestamp, p->p.w, p->p.h};
    env->SetLongArrayRegion(meta, 0, 3, m);
    return reinterpret_cast<jlong>(p);
}

JNI(void, releasePicture)(JNIEnv*, jobject, jlong picture) {
    auto* p = reinterpret_cast<Dav1dPicture*>(picture);
    if (!p) return;
    dav1d_picture_unref(p);
    delete p;
}

// Draws a picture into the Surface: 0, or -1 when the Surface refused.
JNI(jint, render)(JNIEnv* env, jobject, jlong handle, jlong picture, jobject surface) {
    auto* c = reinterpret_cast<Ctx*>(handle);
    auto* p = reinterpret_cast<Dav1dPicture*>(picture);
    if (!c || !p || !surface) return -1;
    std::lock_guard<std::mutex> g(c->window_lock);
    if (!c->surface || !env->IsSameObject(c->surface, surface)) {
        release_window(env, c);
        c->window = ANativeWindow_fromSurface(env, surface);
        if (!c->window) return -1;
        c->surface = env->NewGlobalRef(surface);
    }
    const bool rgb = yt::in_emulator();
    const int w = p->p.w, h = p->p.h;
    if (w != c->geometry_w || h != c->geometry_h) {
        if (ANativeWindow_setBuffersGeometry(c->window, w, h, rgb ? WINDOW_FORMAT_RGBX_8888 : kYv12) != 0) return -1;
        c->geometry_w = w; c->geometry_h = h;
    }
    ANativeWindow_Buffer b;
    if (ANativeWindow_lock(c->window, &b, nullptr) != 0) return -1;
    c->cpu_connected = true;
    const int cw = std::min(w, b.width), ch = std::min(h, b.height);
    const bool i420 = p->p.layout == DAV1D_PIXEL_LAYOUT_I420;
    if (rgb) {
        yt::yuv420_to_rgbx(static_cast<uint32_t*>(b.bits), b.stride, static_cast<uint8_t*>(p->data[0]), p->stride[0],
                           i420 ? static_cast<uint8_t*>(p->data[1]) : nullptr, i420 ? static_cast<uint8_t*>(p->data[2]) : nullptr,
                           p->stride[1], cw, ch);
    } else {
        auto* y = static_cast<uint8_t*>(b.bits);
        const int uv_stride = (b.stride / 2 + 15) & ~15;
        uint8_t* v = y + b.stride * b.height;
        uint8_t* u = v + uv_stride * ((b.height + 1) / 2);
        copy_plane(y, b.stride, static_cast<uint8_t*>(p->data[0]), p->stride[0], cw, ch);
        if (i420) {
            copy_plane(u, uv_stride, static_cast<uint8_t*>(p->data[1]), p->stride[1], (cw + 1) / 2, (ch + 1) / 2);
            copy_plane(v, uv_stride, static_cast<uint8_t*>(p->data[2]), p->stride[1], (cw + 1) / 2, (ch + 1) / 2);
        } else {   // monochrome (or a layout YV12 cannot hold): grey chroma
            memset(v, 128, uv_stride * ((b.height + 1) / 2) * 2);
        }
    }
    ANativeWindow_unlockAndPost(c->window);
    return 0;
}
