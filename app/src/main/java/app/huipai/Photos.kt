package app.huipai

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Paint
import android.net.Uri
import android.provider.MediaStore
import app.huipai.brain.Box
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** 照片怎么改：先转正几度，再裁哪一块。 */
class Fix(val tilt: Float, val frame: Box)

/** 读照片、存照片。存的都是新文件，从不改动原图；照片里不写位置。 */
object Photos {
    val ALL: Uri = MediaStore.Images.Media.EXTERNAL_CONTENT_URI

    fun entry() = ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, "会拍_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()))
        put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
        put(MediaStore.Images.Media.RELATIVE_PATH, "DCIM/会拍")
    }

    /** 读一张照片（已经按拍摄方向摆正），长边不超过 [side]。 */
    fun load(c: Context, uri: Uri, side: Int): Bitmap =
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(c.contentResolver, uri)) { d, info, _ ->
            d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val k = side.toFloat() / max(info.size.width, info.size.height)
            if (k < 1) d.setTargetSize((info.size.width * k).roundToInt(), (info.size.height * k).roundToInt())
        }

    fun saveFixed(c: Context, uri: Uri, fix: Fix): Uri {
        val b = crop(level(load(c, uri, 4096), fix.tilt), fix.frame)
        val out = c.contentResolver.insert(ALL, entry())!!
        c.contentResolver.openOutputStream(out)!!.use { b.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        return out
    }

    /** 把歪了 [deg] 度的照片转正，再裁成原来的比例，不留黑角。 */
    fun level(b: Bitmap, deg: Float): Bitmap {
        if (deg == 0f) return b
        val s = abs(sin(Math.toRadians(deg.toDouble()))).toFloat()
        val c = cos(Math.toRadians(deg.toDouble())).toFloat()
        val k = min(b.width / (b.width * c + b.height * s), b.height / (b.width * s + b.height * c))
        val out = Bitmap.createBitmap((b.width * k).toInt(), (b.height * k).toInt(), Bitmap.Config.ARGB_8888)
        val m = Matrix().apply {
            postTranslate(-b.width / 2f, -b.height / 2f)
            postRotate(-deg)
            postTranslate(out.width / 2f, out.height / 2f)
        }
        Canvas(out).drawBitmap(b, m, Paint(Paint.FILTER_BITMAP_FLAG))
        return out
    }

    fun crop(b: Bitmap, f: Box): Bitmap {
        val x = (f.x1 * b.width).toInt()
        val y = (f.y1 * b.height).toInt()
        return Bitmap.createBitmap(b, x, y, min(b.width - x, (f.w * b.width).roundToInt()), min(b.height - y, (f.h * b.height).roundToInt()))
    }
}
