package app.huipai

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.hardware.camera2.CaptureResult
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import app.huipai.brain.Box
import app.huipai.brain.Models
import app.huipai.brain.Repair
import java.io.File
import java.io.FileInputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** 一键改好能改的几样。 */
enum class Fix { LEVEL, ERASE, CROP, LIGHT }

/** 改好的照片：[photo] 是原尺寸，[view] 是给屏幕看的。[did] 是改了哪几样、分别怎么说。[lit] 是光线调过没有。 */
class Fixed(val photo: Bitmap, val view: Bitmap, val did: Map<Fix, String>, val lit: Boolean)

/** 读照片、存照片。存的都是新文件，从不改动原图；照片里不写位置。 */
object Photos {
    private const val SIDE = 6144
    private const val LIT = "Huipai"

    private fun stamp(p: String) = SimpleDateFormat(p, Locale.US).format(Date())

    /**
     * 存进相册。有 [film] 就是实况：视频跟在照片后面，照片是视频里的第 [at] 微秒。
     * 整个写好了才让相册看见：有的相册只在刚看到的时候认一次是不是实况。名字也照着起，有的老相册看名字才认。
     */
    fun save(c: Context, jpeg: ByteArray, film: ByteArray? = null, at: Long = 0): Uri {
        val uri = c.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, stamp("yyyyMMdd_HHmmss").let { if (film != null) "MVIMG_${it}_会拍MP" else "会拍_$it" })
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, "DCIM/会拍")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        })!!
        c.contentResolver.openOutputStream(uri)!!.buffered().use { if (film == null) it.write(jpeg) else Pack.write(jpeg, film, max(0, at), it) }
        c.contentResolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
        return uri
    }

    /** 还在合成的照片先在这里留个底。合成到一半 App 被关掉了，下次打开时补存进相册。 */
    private fun spares(c: Context) = File(c.filesDir, "spare").apply { mkdirs() }

    fun spare(c: Context, jpeg: ByteArray) = File(spares(c), "${System.nanoTime()}.jpg").apply { writeBytes(jpeg) }

    fun rescue(c: Context) = spares(c).listFiles()!!.forEach { save(c, it.readBytes()); it.delete() }

    /** 实况的那段视频在文件里从哪里到哪里；不是实况就是 null。 */
    fun film(c: Context, uri: Uri): LongRange? = c.contentResolver.openFileDescriptor(uri, "r")!!.use { f ->
        val head = ByteArray(1 shl 18)
        val n = Pack.video(head, FileInputStream(f.fileDescriptor).read(head))
        (f.statSize - n until f.statSize).takeIf { n > 0 }
    }

    fun film(c: Context, p: Piece) = temp(c) { p.mp4(it); it.readBytes() }

    private inline fun <T> temp(c: Context, f: (File) -> T): T {
        val t = File.createTempFile("huipai", null, c.cacheDir)
        return try { f(t) } finally { t.delete() }
    }

    /** 这张的光线是不是已经调过了（会拍自己合成的，或者改好过的）。调过就别再调一遍。 */
    fun lit(c: Context, uri: Uri) = c.contentResolver.openInputStream(uri)!!.use { ExifInterface(it).getAttribute(ExifInterface.TAG_SOFTWARE) == LIT }

    /** @param lit 光线调过没有，记在照片信息里 @param shot 拍摄参数，也写进照片信息里 */
    fun jpeg(c: Context, photo: Bitmap, lit: Boolean, shot: CaptureResult? = null) = temp(c) { f ->
        f.outputStream().use { photo.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        ExifInterface(f).apply {
            val now = stamp("yyyy:MM:dd HH:mm:ss")
            setAttribute(ExifInterface.TAG_DATETIME, now)
            setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, now)
            if (lit) setAttribute(ExifInterface.TAG_SOFTWARE, LIT)
            if (shot != null) {
                setAttribute(ExifInterface.TAG_MAKE, Build.MANUFACTURER)
                setAttribute(ExifInterface.TAG_MODEL, Build.MODEL)
                shot[CaptureResult.SENSOR_EXPOSURE_TIME]?.let { setAttribute(ExifInterface.TAG_EXPOSURE_TIME, (it / 1e9).toString()) }
                shot[CaptureResult.SENSOR_SENSITIVITY]?.let { setAttribute(ExifInterface.TAG_ISO_SPEED_RATINGS, it.toString()) }
                shot[CaptureResult.LENS_APERTURE]?.let { setAttribute(ExifInterface.TAG_F_NUMBER, it.toString()) }
                shot[CaptureResult.LENS_FOCAL_LENGTH]?.let { setAttribute(ExifInterface.TAG_FOCAL_LENGTH, "${(it * 1000).roundToInt()}/1000") }
            }
            saveAttributes()
        }
        f.readBytes()
    }

    /** 读一张照片（已经按拍摄方向摆正），长边不超过 [side]。 */
    fun load(c: Context, uri: Uri, side: Int = SIDE): Bitmap =
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(c.contentResolver, uri)) { d, info, _ ->
            d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            d.isMutableRequired = true
            val k = side.toFloat() / max(info.size.width, info.size.height)
            if (k < 1) d.setTargetSize((info.size.width * k).roundToInt(), (info.size.height * k).roundToInt())
        }.also { if (Build.VERSION.SDK_INT >= 34) it.gainmap = null }      // 有的照片另带一张亮度图，改过以后就对不上了

    /** 照着 [r] 改 [b]（会直接改在它上面）。[off] 里的不做；光线已经调过的（[lit]）不再调。 */
    fun fix(b: Bitmap, r: Repair, off: Set<Fix>, lit: Boolean, models: Models): Fixed {
        val did = LinkedHashMap<Fix, String>()
        var p = b
        if (r.tilt != 0f) {
            p = level(p, r.tilt)
            did[Fix.LEVEL] = "扶正了 ${abs(r.tilt).roundToInt()} 度"
        }
        if (Fix.ERASE !in off && r.erase.count { erase(p, it, models) } > 0) did[Fix.ERASE] = "抹掉了边上切到一半的人"
        val f = r.frame
        if (Fix.CROP !in off && f != Box.FULL) {
            p = crop(p, f)
            did[Fix.CROP] = "裁掉了" + listOfNotNull("上面".takeIf { f.y1 > .02f }, "下面".takeIf { f.y2 < .98f }, "左边".takeIf { f.x1 > .02f }, "右边".takeIf { f.x2 < .98f }).ifEmpty { listOf("边上") }.joinToString("、") + "多余的"
        }
        if (Fix.LIGHT !in off && !lit) {
            if (!p.isMutable) p = p.copy(Bitmap.Config.ARGB_8888, true)
            val (down, up) = Dark.relight(p)
            if (down + up > 0) did[Fix.LIGHT] = when { down > .3f && up > .3f -> "亮处压下来，暗处提亮了"; down > .3f -> "亮处压下来了"; up > .3f -> "暗处提亮了"; else -> "光线调匀了一点" }
        }
        val k = min(1f, 1600f / max(p.width, p.height))
        return Fixed(p, Bitmap.createScaledBitmap(p, (p.width * k).roundToInt(), (p.height * k).roundToInt(), true), did, lit || Fix.LIGHT in did)
    }

    /** 抹掉 [who]：取他周围一大块，交给模型补，补好的地方盖回来。 */
    private fun erase(b: Bitmap, who: Box, models: Models): Boolean {
        val g = max(who.w * b.width, who.h * b.height) * 1.6f
        val x1 = max(0f, who.cx * b.width - g).toInt()
        val y1 = max(0f, who.cy * b.height - g).toInt()
        val w = min(b.width.toFloat(), who.cx * b.width + g).toInt() - x1
        val h = min(b.height.toFloat(), who.cy * b.height + g).toInt() - y1
        val k = min(1f, 1024f / max(w, h))
        val part = Bitmap.createScaledBitmap(Bitmap.createBitmap(b, x1, y1, w, h), (w * k).roundToInt(), (h * k).roundToInt(), true)
        val patch = models.erase(part.img(1024), Box((who.x1 * b.width - x1) / w, (who.y1 * b.height - y1) / h, (who.x2 * b.width - x1) / w, (who.y2 * b.height - y1) / h).clip()) ?: return false
        Canvas(b).drawBitmap(patch.bitmap(), null, RectF(x1.toFloat(), y1.toFloat(), (x1 + w).toFloat(), (y1 + h).toFloat()), Paint(Paint.FILTER_BITMAP_FLAG))
        return true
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
