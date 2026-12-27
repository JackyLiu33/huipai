#include <android/bitmap.h>
#include <jni.h>

#include <cstdio>

#include "dark.h"

using namespace dark;

namespace {

/// 锁住位图，用完自动放开。
struct Pixels {
    JNIEnv* e;
    jobject b;
    AndroidBitmapInfo i{};
    uint8_t* p = nullptr;
    Pixels(JNIEnv* env, jobject bitmap) : e(env), b(bitmap) { AndroidBitmap_getInfo(e, b, &i); AndroidBitmap_lockPixels(e, b, reinterpret_cast<void**>(&p)); }
    ~Pixels() { AndroidBitmap_unlockPixels(e, b); }
};

std::vector<float> floats(JNIEnv* e, jfloatArray a) { std::vector<float> v(size_t(e->GetArrayLength(a))); e->GetFloatArrayRegion(a, 0, jsize(v.size()), v.data()); return v; }

jfloatArray array(JNIEnv* e, const float* v, jsize n) { jfloatArray a = e->NewFloatArray(n); if (n > 0) e->SetFloatArrayRegion(a, 0, n, v); return a; }

/// N 个 N 个地读
template <size_t N>
std::vector<std::array<float, N>> every(const std::vector<float>& v) { std::vector<std::array<float, N>> o(v.size() / N); for (size_t i = 0; i < o.size() * N; ++i) o[i / N][i % N] = v[i]; return o; }

Face person(JNIEnv* e, jintArray box, jfloatArray mesh) {
    std::array<jint, 4> b{};
    e->GetIntArrayRegion(box, 0, 4, b.data());
    return {b[0], b[1], b[2], b[3], every<3>(floats(e, mesh))};
}

}  // namespace

extern "C" {

JNIEXPORT jlong JNICALL Java_app_huipai_Dark_open(JNIEnv*, jobject, jint w, jint h, jint x, jint y, jint cw, jint ch, jint cfa) {
    Sensor s;
    s.w = w; s.h = h; s.x = x; s.y = y; s.cw = cw; s.ch = ch; s.cfa = cfa;
    return reinterpret_cast<jlong>(new Burst(std::move(s)));
}

JNIEXPORT void JNICALL Java_app_huipai_Dark_add(JNIEnv* e, jobject, jlong at, jobject buffer, jint stride) {
    reinterpret_cast<Burst*>(at)->add(static_cast<const uint16_t*>(e->GetDirectBufferAddress(buffer)), stride);
}

JNIEXPORT void JNICALL Java_app_huipai_Dark_drop(JNIEnv*, jobject, jlong at, jint which) { reinterpret_cast<Burst*>(at)->drop(which); }

JNIEXPORT jint JNICALL Java_app_huipai_Dark_scale(JNIEnv*, jobject, jlong at, jfloat noise) { return reinterpret_cast<Burst*>(at)->scale(noise); }

/// @param facts 黑电平×4、白电平、白点×3、噪点×2、颜色标定 9×4、两个光源
/// @return 一句说明；洗出来和预览不像同一个画面就是 null
JNIEXPORT jstring JNICALL Java_app_huipai_Dark_develop(JNIEnv* e, jobject, jlong at, jfloatArray facts, jint sc, jint sr, jfloatArray shade, jint pw, jint ph, jfloatArray preview, jfloat down, jint turn, jint k, jobject bitmap) {
    Burst& b = *reinterpret_cast<Burst*>(at);
    Sensor& s = b.sensor;
    const std::vector<float> f = floats(e, facts), q = floats(e, preview);
    const float* p = f.data();
    const auto take = [&](auto& to) { for (float& v : to) v = *p++; };
    take(s.black); s.white = *p++; take(s.neutral); s.shot = *p++; s.read = *p++; take(s.cm1); take(s.cm2); take(s.fm1); take(s.fm2); s.ill1 = int(*p++); s.ill2 = int(*p++);
    s.sc = sc; s.sr = sr; s.shade = floats(e, shade);
    Preview v{pw, ph, {}};
    for (size_t i = 0; i + 2 < q.size(); i += 3) v.px.push_back({q[i], q[i + 1], q[i + 2]});
    const int n = b.size();
    Pixels o(e, bitmap);
    const Report r = b.develop(v, down, turn, k, o.p, int(o.i.stride));
    if (r.like < .6f) return nullptr;
    char t[240];
    std::snprintf(t, sizeof t, "%d 张合成 %d 张，手移 %.0f，噪点 %.1e %.1e，提亮 %.1f 档，颜色修正 %.2f，像预览 %.2f，用时 %d+%d+%d+%d+%d", n, r.used, double(r.moved), double(r.shot), double(r.read), double(r.gain), double(r.fit), double(r.like), r.ms[0], r.ms[1], r.ms[2], r.ms[3], r.ms[4]);
    return e->NewStringUTF(t);
}

JNIEXPORT void JNICALL Java_app_huipai_Dark_close(JNIEnv*, jobject, jlong at) { delete reinterpret_cast<Burst*>(at); }

JNIEXPORT jfloatArray JNICALL Java_app_huipai_Dark_relight(JNIEnv* e, jobject, jobject bitmap, jfloatArray subject, jboolean face) {
    Pixels p(e, bitmap);
    const std::vector<float> s = floats(e, subject);
    const auto r = relight(p.p, int(p.i.width), int(p.i.height), int(p.i.stride), {s[0], s[1], s[2], s[3]}, face);
    return array(e, r.data(), 2);
}

JNIEXPORT jfloatArray JNICALL Java_app_huipai_Dark_small(JNIEnv* e, jobject, jobject bitmap, jintArray box, jint n) {
    Pixels p(e, bitmap);
    std::array<jint, 4> b{};
    e->GetIntArrayRegion(box, 0, 4, b.data());
    const std::vector<float> o = small(p.p, int(p.i.stride), b[0], b[1], b[2], b[3], n);
    return array(e, o.data(), jsize(o.size()));
}

/// @param box 脸那一块：左、上、宽、高（像素）
JNIEXPORT jfloatArray JNICALL Java_app_huipai_Dark_heal(JNIEnv* e, jobject, jobject bitmap, jintArray box, jfloatArray mesh, jfloatArray prob, jfloatArray said) {
    Pixels p(e, bitmap);
    const std::vector<Speck> m = heal(p.p, int(p.i.stride), person(e, box, mesh), floats(e, prob).data(), every<3>(floats(e, said)));
    return array(e, m.empty() ? nullptr : m[0].data(), jsize(m.size() * 4));
}

JNIEXPORT void JNICALL Java_app_huipai_Dark_soften(JNIEnv* e, jobject, jobject bitmap, jintArray box, jfloatArray mesh, jfloatArray layer, jfloatArray specks, jfloat focal) {
    Pixels p(e, bitmap);
    soften(p.p, int(p.i.stride), person(e, box, mesh), floats(e, layer).data(), every<4>(floats(e, specks)), focal);
}

JNIEXPORT void JNICALL Java_app_huipai_Dark_grade(JNIEnv* e, jobject, jobject bitmap, jfloatArray lut, jfloat grain, jfloat corner, jfloatArray at, jfloat depth) {
    Pixels p(e, bitmap);
    const std::vector<float> c = floats(e, at);
    grade(p.p, int(p.i.width), int(p.i.height), int(p.i.stride), floats(e, lut).data(), grain, corner, {c[0], c[1]}, depth);
}

JNIEXPORT void JNICALL Java_app_huipai_Dark_mirror(JNIEnv* e, jobject, jobject bitmap) {
    Pixels p(e, bitmap);
    mirror(p.p, int(p.i.width), int(p.i.height), int(p.i.stride));
}

}  // extern "C"
