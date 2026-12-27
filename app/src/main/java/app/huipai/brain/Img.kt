package app.huipai.brain

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** 归一化的框：画面左上角是 (0,0)，右下角是 (1,1)。建议的取景框可以伸到画面外面。 */
data class Box(val x1: Float, val y1: Float, val x2: Float, val y2: Float) {
    val w get() = x2 - x1
    val h get() = y2 - y1
    val cx get() = (x1 + x2) / 2
    val cy get() = (y1 + y2) / 2
    val area get() = max(0f, w) * max(0f, h)
    fun inter(o: Box) = max(0f, min(x2, o.x2) - max(x1, o.x1)) * max(0f, min(y2, o.y2) - max(y1, o.y1))
    fun iou(o: Box) = inter(o).let { it / (area + o.area - it + 1e-9f) }
    fun union(o: Box) = Box(min(x1, o.x1), min(y1, o.y1), max(x2, o.x2), max(y2, o.y2))
    fun has(x: Float, y: Float) = x in x1..x2 && y in y1..y2
    operator fun contains(p: Pair<Float, Float>) = has(p.first, p.second)
    /** 两个框隔多远，挨着或重叠是 0。 */
    fun gap(o: Box) = hypot(max(0f, max(o.x1 - x2, x1 - o.x2)), max(0f, max(o.y1 - y2, y1 - o.y2)))
    fun clip() = Box(x1.coerceIn(0f, 1f), y1.coerceIn(0f, 1f), x2.coerceIn(0f, 1f), y2.coerceIn(0f, 1f))

    companion object {
        val FULL = Box(0f, 0f, 1f, 1f)
    }
}

/** 一张已经摆正的图，ARGB 像素。不依赖安卓，电脑上也能跑同一份代码。 */
class Img(val w: Int, val h: Int, val px: IntArray) {
    val aspect get() = w.toFloat() / h

    /** 两个像素之间也能取的颜色（双线性），超出边的按边上的算。 */
    fun at(x: Float, y: Float): Int {
        val u = x.coerceIn(0f, w - 1.001f)
        val v = y.coerceIn(0f, h - 1.001f)
        val i = v.toInt() * w + u.toInt()
        val a = ((u - u.toInt()) * 256).toInt()
        val b = ((v - v.toInt()) * 256).toInt()
        fun c(k: Int) = (((px[i] shr k and 255) * (256 - a) + (px[i + 1] shr k and 255) * a) * (256 - b) + ((px[i + w] shr k and 255) * (256 - a) + (px[i + w + 1] shr k and 255) * a) * b) shr 16
        return c(16) shl 16 or (c(8) shl 8) or c(0)
    }

    fun part(x: Int, y: Int, w: Int, h: Int): Img {
        val r = min(this.w, x + w) - x
        val d = min(this.h, y + h) - y
        return Img(r, d, IntArray(r * d) { px[(y + it / r) * this.w + x + it % r] })
    }

    /** 缩到 tw×th，返回 R、G、B 三个平面（0..255）。缩小时按面积平均，放大时双线性。 */
    fun planes(tw: Int, th: Int): Array<FloatArray> {
        val out = Array(3) { FloatArray(tw * th) }
        val xs = weights(w, tw)
        val ys = weights(h, th)
        val row = Array(3) { FloatArray(tw) }
        for (y in 0 until th) {
            row.forEach { it.fill(0f) }
            val (y0, wy) = ys[y]
            for (j in wy.indices) {
                val base = (y0 + j) * w
                val fy = wy[j]
                for (x in 0 until tw) {
                    val (x0, wx) = xs[x]
                    for (i in wx.indices) {
                        val p = px[base + x0 + i]
                        val f = wx[i] * fy
                        row[0][x] += (p shr 16 and 255) * f
                        row[1][x] += (p shr 8 and 255) * f
                        row[2][x] += (p and 255) * f
                    }
                }
            }
            for (c in 0..2) row[c].copyInto(out[c], y * tw)
        }
        return out
    }

    fun gray(tw: Int, th: Int): FloatArray {
        val (r, g, b) = planes(tw, th)
        return FloatArray(tw * th) { .299f * r[it] + .587f * g[it] + .114f * b[it] }
    }

    private fun weights(n: Int, t: Int): Array<Pair<Int, FloatArray>> {
        val s = n.toFloat() / t
        return Array(t) { i ->
            if (s > 1f) {
                val a = i * s
                val b = (i + 1) * s
                val i0 = floor(a).toInt()
                val i1 = min(n, ceil(b - 1e-4f).toInt())
                i0 to FloatArray(i1 - i0) { k -> (min(b, i0 + k + 1f) - max(a, (i0 + k).toFloat())) / s }
            } else {
                val c = ((i + .5f) * s - .5f).coerceIn(0f, n - 1f)
                val i0 = min(floor(c).toInt(), max(0, n - 2))
                if (n == 1) 0 to floatArrayOf(1f) else i0 to floatArrayOf(1 - (c - i0), c - i0)
            }
        }
    }
}
