package app.huipai.brain

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 从旧照片里看出歪了几度（正 = 要逆时针转回来）。取景时用手机的重力感应，不用这个。
 * 把边缘像素往各个角度投影，直线多的方向投影最尖。只在很有把握、又是手抖那种小角度时才说歪。
 */
fun tiltOf(im: Img): Float {
    val r = 300f / max(im.w, im.h)
    val w = (im.w * r).roundToInt()
    val h = (im.h * r).roundToInt()
    val g = im.gray(w, h)
    val n = w * h
    val gx = FloatArray(n)
    val gy = FloatArray(n)
    val m = FloatArray(n)
    for (y in 1 until h - 1) for (x in 1 until w - 1) {
        val i = y * w + x
        gx[i] = g[i - w + 1] + 2 * g[i + 1] + g[i + w + 1] - g[i - w - 1] - 2 * g[i - 1] - g[i + w - 1]
        gy[i] = g[i + w - 1] + 2 * g[i + w] + g[i + w + 1] - g[i - w - 1] - 2 * g[i - w] - g[i - w + 1]
        m[i] = hypot(gx[i], gy[i])
    }
    val limit = max(40f, m.copyOf().apply { sort() }[(n * .86f).toInt()])
    val at = (0 until n).filter { m[it] > limit }
    if (at.size < 300) return 0f

    // 一组直线：每个边缘点的偏角 dev、投影坐标 (u, v)、画面在这个方向有多长
    fun lines(dev: (Int) -> Float, u: (Int) -> Int, v: (Int) -> Int, length: Int): Pair<Float, Float> {
        val pts = at.filter { abs(dev(it)) < 16 }
        val sharp = FloatArray(49)
        for (k in sharp.indices) {
            val a = -12 + k * .5f
            val c = cos(Math.toRadians(a.toDouble()))
            val s = sin(Math.toRadians(a.toDouble()))
            val bins = IntArray(2 * (w + h))
            var count = 0
            for (i in pts) if (abs(dev(i) - a) < 3.5f) { bins[(u(i) * c + v(i) * s).roundToInt() + w + h]++; count++ }
            if (count >= 60) sharp[k] = bins.sortedDescending().take(6).sumOf { it * it }.toFloat()
        }
        val k = sharp.indices.maxBy { sharp[it] }
        if (sharp[k] == 0f) return 0f to 0f
        val rest = sharp.filter { it > 0 }.sorted()
        return -12 + k * .5f to sqrt(sharp[k] / 6) / length * sqrt(sharp[k] / (rest[rest.size / 2] + 1))
    }

    val deg = 57.29578f
    val (av, cv) = lines({ atan2(gy[it] * sign(gx[it] + 1e-6f), abs(gx[it])) * deg }, { it % w }, { it / w }, h)
    val (ah, ch) = lines({ atan2(-gx[it] * sign(gy[it] + 1e-6f), abs(gy[it])) * deg }, { it / w }, { -(it % w) }, w)
    val sure = 1.1f
    val (a, c) = when {
        cv > sure && ch > sure && abs(av - ah) <= 1.5f -> (av * cv + ah * ch) / (cv + ch) to cv + ch
        cv > sure * 1.35f && cv > ch -> av to cv
        ch > sure * 1.5f && ch > cv -> ah to ch
        else -> 0f to 0f
    }
    return if (c >= 1.8f && abs(a) in 1.5f..4.5f) a else 0f
}
