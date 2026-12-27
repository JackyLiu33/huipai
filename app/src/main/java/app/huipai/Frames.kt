package app.huipai

import android.graphics.Bitmap
import android.media.Image
import app.huipai.brain.Img
import app.huipai.track.Frame
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/** 预览此刻的明暗和颜色：64×48 格，线性 RGB，方向和感光元件一致。[hot] 是亮得发白的地方占多少。 */
class Tint(val w: Int, val h: Int, val rgb: FloatArray, val hot: Float)

/** 一帧画面，640×480，从相机那里抄下来的。[turn] 是顺时针转多少度，才和手机竖着拿时的屏幕一致；[mirror]：前置的，和照镜子一样左右翻过来。 */
class Glimpse(p: Image, private val turn: Int, private val mirror: Boolean) {
    val time = p.timestamp
    private val w = p.width
    private val h = p.height
    private val y = Plane(p.planes[0])
    private val u = Plane(p.planes[1])
    private val v = Plane(p.planes[2])

    private class Plane(p: Image.Plane) {
        val row = p.rowStride
        val step = p.pixelStride
        val data = p.buffer.let { b -> b.rewind(); ByteArray(b.remaining()).also { b.get(it) } }
        fun at(x: Int, y: Int) = data[y * row + x * step].toInt() and 255
    }

    /** 跟踪用的黑白小图，长边 160。 */
    fun small(): Frame {
        val k = max(w, h) / 160
        val sw = w / k
        val sh = h / k
        val (tw, th) = if (turn % 180 == 0) sw to sh else sh to sw
        return Frame(tw, th, FloatArray(tw * th) { i ->
            source(i % tw, i / tw, sw, sh, turn) { sx, sy ->
                var sum = 0
                for (j in 0 until k) for (l in 0 until k) sum += y.at(sx * k + l, sy * k + j)
                sum.toFloat() / (k * k)
            }
        })
    }

    /** 看构图用的彩色图，转成人在屏幕上看到的正方向。@param turned 手机顺时针横了多少度 @param step 隔几个点取一个 */
    fun upright(turned: Int, step: Int = 1): Img {
        val t = (turn + if (mirror) 360 - turned else turned) % 360
        val (tw, th) = if (t % 180 == 0) w / step to h / step else h / step to w / step
        return Img(tw, th, IntArray(tw * th) { i -> source(if (mirror) tw - 1 - i % tw else i % tw, i / tw, w / step, h / step, t) { x, y -> color(x * step, y * step) } })
    }

    fun tint(): Tint {
        val tw = 64
        val th = 48
        val kx = w / tw
        val ky = h / th
        val out = FloatArray(tw * th * 3)
        var hot = 0
        for (i in 0 until tw * th) {
            for (sy in i / tw * ky until (i / tw + 1) * ky) for (sx in i % tw * kx until (i % tw + 1) * kx) {
                val c = color(sx, sy)
                if (y.at(sx, sy) >= 250) hot++
                for (k in 0..2) out[i * 3 + k] += LINEAR[c shr 16 - 8 * k and 255]
            }
            for (k in 0..2) out[i * 3 + k] /= (kx * ky).toFloat()
        }
        return Tint(tw, th, out, hot / (w * h).toFloat())
    }

    private fun color(x: Int, y: Int): Int {
        val l = this.y.at(x, y)
        val a = u.at(x / 2, y / 2) - 128
        val b = v.at(x / 2, y / 2) - 128
        fun c(f: Float) = f.toInt().coerceIn(0, 255)
        return 0xFF shl 24 or (c(l + 1.402f * b) shl 16) or (c(l - .344f * a - .714f * b) shl 8) or c(l + 1.772f * a)
    }

    private companion object {
        val LINEAR = FloatArray(256) { val e = it / 255f; if (e <= .04045f) e / 12.92f else ((e + .055f) / 1.055f).pow(2.4f) }

        /** 顺时针转 [turn] 度以后，(x, y) 这个位置对应原图 w×h 里的哪一点。 */
        inline fun <T> source(x: Int, y: Int, w: Int, h: Int, turn: Int, f: (Int, Int) -> T): T = when (turn) {
            90 -> f(y, h - 1 - x)
            180 -> f(w - 1 - x, h - 1 - y)
            270 -> f(w - 1 - y, x)
            else -> f(x, y)
        }
    }
}

fun Img.bitmap(): Bitmap = Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)

/** 照片缩小到模型够用的大小。 */
fun Bitmap.img(side: Int = 960): Img {
    val k = min(1f, side.toFloat() / max(width, height))
    val b = if (k < 1) Bitmap.createScaledBitmap(this, (width * k).toInt(), (height * k).toInt(), true) else this
    return Img(b.width, b.height, IntArray(b.width * b.height).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height) })
}
