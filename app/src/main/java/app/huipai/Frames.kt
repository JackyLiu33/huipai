package app.huipai

import android.graphics.Bitmap
import androidx.camera.core.ImageProxy
import app.huipai.brain.Img
import app.huipai.track.Frame
import kotlin.math.max
import kotlin.math.min

private class Plane(p: ImageProxy.PlaneProxy) {
    val row = p.rowStride
    val step = p.pixelStride
    val data = p.buffer.let { b -> b.rewind(); ByteArray(b.remaining()).also { b.get(it) } }
    fun at(x: Int, y: Int) = data[y * row + x * step].toInt() and 255
}

/** 顺时针转 [turn] 度以后，(x, y) 这个位置对应原图 w×h 里的哪一点。 */
private inline fun <T> source(x: Int, y: Int, w: Int, h: Int, turn: Int, f: (Int, Int) -> T): T = when (turn) {
    90 -> f(y, h - 1 - x)
    180 -> f(w - 1 - x, h - 1 - y)
    270 -> f(w - 1 - y, x)
    else -> f(x, y)
}

/** 跟踪用的黑白小图，长边 160，方向和手机竖着拿时的屏幕一致。 */
fun ImageProxy.small(): Frame {
    val y = Plane(planes[0])
    val k = max(width, height) / 160
    val w = width / k
    val h = height / k
    val turn = imageInfo.rotationDegrees
    val (tw, th) = if (turn % 180 == 0) w to h else h to w
    return Frame(tw, th, FloatArray(tw * th) { i ->
        source(i % tw, i / tw, w, h, turn) { sx, sy ->
            var sum = 0
            for (j in 0 until k) for (l in 0 until k) sum += y.at(sx * k + l, sy * k + j)
            sum.toFloat() / (k * k)
        }
    })
}

/** 看构图用的彩色图，转成人看到的正方向。@param turned 手机顺时针横了多少度 */
fun ImageProxy.upright(turned: Int): Img {
    val (yp, up, vp) = planes.map { Plane(it) }
    val w = width
    val h = height
    val turn = (imageInfo.rotationDegrees + turned) % 360
    val (tw, th) = if (turn % 180 == 0) w to h else h to w
    return Img(tw, th, IntArray(tw * th) { i ->
        source(i % tw, i / tw, w, h, turn) { x, y ->
            val l = yp.at(x, y)
            val u = up.at(x / 2, y / 2) - 128
            val v = vp.at(x / 2, y / 2) - 128
            val r = (l + 1.402f * v).toInt().coerceIn(0, 255)
            val g = (l - .344f * u - .714f * v).toInt().coerceIn(0, 255)
            val b = (l + 1.772f * u).toInt().coerceIn(0, 255)
            0xFF shl 24 or (r shl 16) or (g shl 8) or b
        }
    })
}

fun Img.bitmap(): Bitmap = Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)

/** 照片缩小到模型够用的大小。 */
fun Bitmap.img(): Img {
    val k = min(1f, 960f / max(width, height))
    val b = if (k < 1) Bitmap.createScaledBitmap(this, (width * k).toInt(), (height * k).toInt(), true) else this
    return Img(b.width, b.height, IntArray(b.width * b.height).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height) })
}
