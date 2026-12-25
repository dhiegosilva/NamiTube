// MilkDrop through projectM (tools/build-projectm.sh): the JNI side of ui/MilkdropView.kt. All calls come from the view's GL
// thread with its OpenGL ES 3 context current. Presets are switched from Kotlin (its own timer, order and "switched off" list),
// so projectM's own preset timer and beat-driven hard cuts are off.
#include <jni.h>
#include <projectM-4/projectM.h>

namespace {

struct Ctx {
    projectm_handle pm = nullptr;
    bool failed = false;   // set by projectM while the last preset loaded
};

void on_failed(const char*, const char*, void* user) { static_cast<Ctx*>(user)->failed = true; }

}  // namespace

#define JNI(ret, name) extern "C" JNIEXPORT ret JNICALL Java_io_github_dhiegosilva_namitube_ui_MilkdropNative_##name

JNI(jlong, create)(JNIEnv* env, jobject, jstring textures, jint width, jint height, jint mesh_w, jint mesh_h, jint fps, jdouble blend) {
    projectm_handle pm = projectm_create();
    if (!pm) return 0;   // no OpenGL ES 3, or the shaders did not compile
    auto* c = new Ctx();
    c->pm = pm;
    projectm_set_preset_switch_failed_event_callback(pm, on_failed, c);
    const char* dir = env->GetStringUTFChars(textures, nullptr);
    const char* dirs[] = {dir};
    projectm_set_texture_search_paths(pm, dirs, 1);
    env->ReleaseStringUTFChars(textures, dir);
    projectm_set_window_size(pm, width, height);
    projectm_set_mesh_size(pm, mesh_w, mesh_h);
    projectm_set_fps(pm, fps);
    projectm_set_soft_cut_duration(pm, blend);
    projectm_set_hard_cut_enabled(pm, false);
    projectm_set_preset_locked(pm, true);
    projectm_set_aspect_correction(pm, true);
    return reinterpret_cast<jlong>(c);
}

JNI(void, destroy)(JNIEnv*, jobject, jlong handle) {
    auto* c = reinterpret_cast<Ctx*>(handle);
    if (!c) return;
    projectm_destroy(c->pm);
    delete c;
}

JNI(void, resize)(JNIEnv*, jobject, jlong handle, jint width, jint height) {
    projectm_set_window_size(reinterpret_cast<Ctx*>(handle)->pm, width, height);
}

JNI(void, settings)(JNIEnv*, jobject, jlong handle, jint mesh_w, jint mesh_h, jint fps, jdouble blend) {
    projectm_handle pm = reinterpret_cast<Ctx*>(handle)->pm;
    projectm_set_mesh_size(pm, mesh_w, mesh_h);
    projectm_set_fps(pm, fps);
    projectm_set_soft_cut_duration(pm, blend);
}

// A preset's text (.milk); false when projectM could not use it.
JNI(jboolean, load)(JNIEnv* env, jobject, jlong handle, jstring data, jboolean smooth) {
    auto* c = reinterpret_cast<Ctx*>(handle);
    c->failed = false;
    const char* text = env->GetStringUTFChars(data, nullptr);
    projectm_load_preset_data(c->pm, text, smooth);
    env->ReleaseStringUTFChars(data, text);
    return !c->failed;
}

// The sound since the last frame: `frames` stereo frames, interleaved L R, -1..1.
JNI(void, pcm)(JNIEnv* env, jobject, jlong handle, jfloatArray samples, jint frames) {
    auto* s = static_cast<float*>(env->GetPrimitiveArrayCritical(samples, nullptr));
    if (!s) return;
    projectm_pcm_add_float(reinterpret_cast<Ctx*>(handle)->pm, s, frames, PROJECTM_STEREO);
    env->ReleasePrimitiveArrayCritical(samples, s, JNI_ABORT);
}

JNI(void, render)(JNIEnv*, jobject, jlong handle) { projectm_opengl_render_frame(reinterpret_cast<Ctx*>(handle)->pm); }
