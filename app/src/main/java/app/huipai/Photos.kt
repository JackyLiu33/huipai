package app.huipai

import android.content.ContentUris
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
import app.huipai.brain.Look
import app.huipai.brain.Looks
import app.huipai.brain.Models
import app.huipai.brain.Moles
import app.huipai.brain.Repair
import app.huipai.brain.Scene
import java.io.File
import java.io.FileInputStream
import java.text.SimpleDateFormat
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** 能改的几样，按改的先后排。 */
enum class Fix { LEVEL, ERASE, CROP, LIGHT, FACE, COLOR }

/** 改好的照片：[photo] 是原尺寸，[view] 是给屏幕看的。[did] 是改了哪几样、分别怎么说。[face]：里面看得见脸；[patched] 是修过的每一张。 */
class Fixed(val photo: Bitmap, val view: Bitmap, val did: Map<Fix, String>, val scene: Scene, val face: Boolean, val patched: List<Patched>)

/**
 * 拍的一张：成片在相册里（[uri]），拍下来的原样留在 App 里（[raw]），随时能换回去、换一种色调。
 * 当时手机歪了几度、是不是自拍、焦距是长边的几倍，都写在 [raw] 的文件名里。
 */
class Shot(val uri: Uri, val raw: File) {
    private val told = raw.nameWithoutExtension.split(" ")
    val key get() = told[0]
    val tilt get() = told[1].toFloat()
    val selfie get() = told[2] == "1"
    val focal get() = told[3].toFloat()
}

/** 读照片、存照片。照片里不写位置。除了会拍自己刚做的成片，相册里的照片从不改动，存的都是新文件。 */
object Photos {
    private const val SIDE = 6144
    /** 写在照片信息的“软件”一栏：光线调过了，和成片（调色、修脸也都做过了，后面跟着色调的名字）。做过的不再做一遍。 */
    private const val LIT = "Huipai"
    private const val DONE = "Huipai+"
    private const val DATE = "yyyy:MM:dd HH:mm:ss"

    private fun now(p: String) = SimpleDateFormat(p, Locale.US).format(Date())

    /** 给新拍的一张起个名字。 */
    fun key() = now("yyyyMMdd_HHmmssSSS")

    /**
     * 存进相册。有 [film] 就是实况：视频跟在照片后面，照片是视频里的第几微秒。[over]：换掉相册里会拍自己存的那张。
     * 整个写好了才让相册看见：有的相册只在刚看到的时候认一次是不是实况。名字也照着起，有的老相册看名字才认。
     */
    fun save(c: Context, jpeg: ByteArray, film: Pair<ByteArray, Long>? = null, key: String = key(), over: Uri? = null): Uri {
        val uri = over ?: c.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, if (film != null) "MVIMG_${key}_会拍MP" else "会拍_$key")
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, "DCIM/会拍")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        })!!
        c.contentResolver.openOutputStream(uri, "wt")!!.buffered().use { if (film == null) it.write(jpeg) else Pack.write(jpeg, film.first, max(0, film.second), it) }
        if (over == null) c.contentResolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
        return uri
    }

    /** 还没做好的照片先在这里留个底。做到一半 App 被关掉了，下次打开时补存进相册。 */
    private fun spares(c: Context) = File(c.filesDir, "spare").apply { mkdirs() }

    fun spare(c: Context, jpeg: ByteArray) = File(spares(c), "${System.nanoTime()}.jpg").apply { writeBytes(jpeg) }

    fun rescue(c: Context) = spares(c).listFiles()!!.forEach { save(c, it.readBytes()); it.delete() }

    // ---------- 拍下来的原样 ----------

    /** 留多少天。 */
    const val DAYS = 30
    private fun raws(c: Context) = File(c.filesDir, "raw").apply { mkdirs() }

    fun keep(c: Context, jpeg: ByteArray, key: String, tilt: Float, selfie: Boolean, focal: Float) = File(raws(c), "$key $tilt ${if (selfie) 1 else 0} $focal.jpg").apply { writeBytes(jpeg) }

    fun tidy(c: Context) = raws(c).listFiles()!!.filter { it.lastModified() < System.currentTimeMillis() - DAYS * 86_400_000L }.forEach { it.delete() }

    /** 现在一共占了多少兆。 */
    fun kept(c: Context) = raws(c).listFiles()!!.sumOf { it.length() } / 1_000_000

    /** 这张是会拍拍的、原样还留着的话，找出来。 */
    fun shot(c: Context, uri: Uri): Shot? {
        val key = about(c, uri).getAttribute(ExifInterface.TAG_IMAGE_UNIQUE_ID)?.trim()?.takeIf { it.length > 10 } ?: return null
        val raw = raws(c).listFiles()!!.find { it.name.startsWith("$key ") } ?: return null
        // 从别处点进来的地址不一定让改，换成相册里自己那张的
        val mine = c.contentResolver.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, arrayOf(MediaStore.Images.Media._ID), "${MediaStore.Images.Media.DISPLAY_NAME} LIKE ?", arrayOf("%$key%"), null)!!
            .use { if (it.moveToFirst()) ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, it.getLong(0)) else null }
        return mine?.let { Shot(it, raw) }
    }

    // ---------- 实况 ----------

    /** 实况的那段视频在文件里从哪里到哪里；不是实况就是 null。 */
    fun film(c: Context, uri: Uri): LongRange? = part(c, uri)?.first

    /** 把那段视频取出来，连同照片是其中第几微秒。 */
    fun clip(c: Context, uri: Uri): Pair<ByteArray, Long>? = part(c, uri)?.let { (range, at) ->
        c.contentResolver.openFileDescriptor(uri, "r")!!.use { f -> FileInputStream(f.fileDescriptor).run { channel.position(range.first); readBytes() } to at }
    }

    private fun part(c: Context, uri: Uri): Pair<LongRange, Long>? = c.contentResolver.openFileDescriptor(uri, "r")!!.use { f ->
        val head = ByteArray(1 shl 18)
        Pack.video(head, FileInputStream(f.fileDescriptor).read(head))?.let { (n, at) -> f.statSize - n until f.statSize to at }
    }

    fun film(c: Context, p: Piece) = temp(c) { p.mp4(it); it.readBytes() }

    // ---------- 照片信息 ----------

    private inline fun <T> temp(c: Context, f: (File) -> T): T {
        val t = File.createTempFile("huipai", null, c.cacheDir)
        return try { f(t) } finally { t.delete() }
    }

    fun about(c: Context, uri: Uri) = c.contentResolver.openInputStream(uri)!!.use { ExifInterface(it) }

    /** 光线调过没有、是不是成片。 */
    val ExifInterface.lit get() = getAttribute(ExifInterface.TAG_SOFTWARE)?.startsWith(LIT) == true
    val ExifInterface.done get() = getAttribute(ExifInterface.TAG_SOFTWARE)?.startsWith(DONE) == true
    /** 成片用的是人挑的哪种色调；自动配的是 null。 */
    val ExifInterface.look get() = getAttribute(ExifInterface.TAG_SOFTWARE)?.trim()?.let { s -> Look.entries.find { s == DONE + it.name } }

    /** 什么时候拍的。 */
    val ExifInterface.time get() = getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)?.let { try { LocalDateTime.parse(it, DateTimeFormatter.ofPattern(DATE)) } catch (e: DateTimeParseException) { null } }

    /** 焦距是长边的几倍，没写就是 0。裁过的照片对不上，但只用来还原鼻子大小，差一点没关系。 */
    val ExifInterface.focal get() = getAttributeInt(ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM, 0) / 34.6f

    private fun jpeg(c: Context, photo: Bitmap, tell: ExifInterface.() -> Unit) = temp(c) { f ->
        f.outputStream().use { photo.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        ExifInterface(f).apply {
            tell()
            saveAttributes()
        }
        f.readBytes()
    }

    /** 拍下来的原样。[lit] 光线调过没有，[shot] 是拍摄参数。 */
    fun raw(c: Context, photo: Bitmap, key: String, lit: Boolean, shot: CaptureResult) = jpeg(c, photo) {
        val now = now(DATE)
        setAttribute(ExifInterface.TAG_DATETIME, now)
        setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, now)
        setAttribute(ExifInterface.TAG_IMAGE_UNIQUE_ID, key)
        if (lit) setAttribute(ExifInterface.TAG_SOFTWARE, LIT)
        setAttribute(ExifInterface.TAG_MAKE, Build.MANUFACTURER)
        setAttribute(ExifInterface.TAG_MODEL, Build.MODEL)
        shot[CaptureResult.SENSOR_EXPOSURE_TIME]?.let { setAttribute(ExifInterface.TAG_EXPOSURE_TIME, (it / 1e9).toString()) }
        shot[CaptureResult.SENSOR_SENSITIVITY]?.let { setAttribute(ExifInterface.TAG_ISO_SPEED_RATINGS, it.toString()) }
        shot[CaptureResult.LENS_APERTURE]?.let { setAttribute(ExifInterface.TAG_F_NUMBER, it.toString()) }
        shot[CaptureResult.LENS_FOCAL_LENGTH]?.let { setAttribute(ExifInterface.TAG_FOCAL_LENGTH, "${(it * 1000).roundToInt()}/1000") }
    }

    /** 改好的。拍摄时间、参数照抄原来那张 [from]，位置不抄。[look] 是人挑的色调。 */
    fun done(c: Context, photo: Bitmap, from: ExifInterface, look: Look?) = jpeg(c, photo) {
        for (t in COPIED) from.getAttribute(t)?.let { setAttribute(t, it) }
        setAttribute(ExifInterface.TAG_SOFTWARE, DONE + look?.name.orEmpty())
    }

    private val COPIED = listOf(ExifInterface.TAG_DATETIME, ExifInterface.TAG_DATETIME_ORIGINAL, ExifInterface.TAG_IMAGE_UNIQUE_ID, ExifInterface.TAG_MAKE, ExifInterface.TAG_MODEL,
        ExifInterface.TAG_EXPOSURE_TIME, ExifInterface.TAG_ISO_SPEED_RATINGS, ExifInterface.TAG_F_NUMBER, ExifInterface.TAG_FOCAL_LENGTH, ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM)

    // ---------- 读和改 ----------

    fun load(c: Context, uri: Uri, side: Int = SIDE) = load(ImageDecoder.createSource(c.contentResolver, uri), side)

    /** 读一张照片（已经按拍摄方向摆正），长边不超过 [side]。 */
    fun load(from: ImageDecoder.Source, side: Int = SIDE): Bitmap =
        ImageDecoder.decodeBitmap(from) { d, info, _ ->
            d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            d.isMutableRequired = true
            val k = side.toFloat() / max(info.size.width, info.size.height)
            if (k < 1) d.setTargetSize((info.size.width * k).roundToInt(), (info.size.height * k).roundToInt())
        }.also { if (Build.VERSION.SDK_INT >= 34) it.gainmap = null }      // 有的照片另带一张亮度图，改过以后就对不上了

    /** 另抄一份屏幕上看的大小。 */
    fun view(b: Bitmap, side: Float = 1600f): Bitmap = min(1f, side / max(b.width, b.height)).let { Bitmap.createScaledBitmap(b, (b.width * it).roundToInt(), (b.height * it).roundToInt(), true) }.let { if (it === b) b.copy(Bitmap.Config.ARGB_8888, false) else it }

    /**
     * 照着 [r] 改 [b]（改完 [b] 就不能再用了）。[off] 里的不做；光线已经调过的（[lit]），只有脸太暗才再调。
     * @param look 人挑的色调；没挑就是 null，照着拍的是什么来配
     * @param focal 焦距是长边的几倍，不知道就是 0
     * @param moles 人在脸上点过的，照他说的办 @param mirrored 这张是照镜子的样子（自拍）
     */
    fun fix(b: Bitmap, r: Repair, off: Set<Fix>, lit: Boolean, models: Models, looks: Looks, look: Look?, focal: Float, moles: Moles, mirrored: Boolean): Fixed {
        val did = LinkedHashMap<Fix, String>()
        val far = focal * max(b.width, b.height)
        var p = b
        fun swap(q: Bitmap) { if (q !== p) p.recycle(); p = q }
        if (r.tilt != 0f) {
            swap(level(p, r.tilt))
            did[Fix.LEVEL] = "扶正了 ${abs(r.tilt).roundToInt()} 度"
        }
        if (Fix.ERASE !in off && r.erase.count { erase(p, it, models) } > 0) did[Fix.ERASE] = "抹掉了边上切到一半的人"
        val f = if (Fix.CROP in off) Box.FULL else r.frame
        if (f != Box.FULL) {
            swap(crop(p, f))
            did[Fix.CROP] = "裁掉了" + listOfNotNull("上面".takeIf { f.y1 > .02f }, "下面".takeIf { f.y2 < .98f }, "左边".takeIf { f.x1 > .02f }, "右边".takeIf { f.x2 < .98f }).ifEmpty { listOf("边上") }.joinToString("、") + "多余的"
        }
        if (!p.isMutable) swap(p.copy(Bitmap.Config.ARGB_8888, true))

        fun inside(q: Box) = Box((q.x1 - f.x1) / f.w, (q.y1 - f.y1) / f.h, (q.x2 - f.x1) / f.w, (q.y2 - f.y1) / f.h).clip()
        val small = p.img()
        val faces = models.faces(small, r.scene.heads.map(::inside).filter { it.area > 0 }).filter { it.box.w > .03f }
        val main = faces.maxByOrNull { it.box.area }?.box?.takeIf { it.w > .06f }
        if (Fix.LIGHT !in off) {
            // 有脸就看脸够不够亮（取脸中间那块皮肤），没有就看主角
            val at = main?.let { q -> Box(.85f * q.x1 + .15f * q.x2, .75f * q.y1 + .25f * q.y2, .15f * q.x1 + .85f * q.x2, .1f * q.y1 + .9f * q.y2).clip() } ?: r.scene.box?.let(::inside) ?: Box.FULL
            if (!lit || main != null && small.part((at.x1 * small.w).toInt(), (at.y1 * small.h).toInt(), max(2, (at.w * small.w).toInt()), max(2, (at.h * small.h).toInt())).gray(16, 16).sorted()[128] < 112) {
                val (down, up) = Dark.relight(p, floatArrayOf(at.x1, at.y1, at.x2, at.y2), main != null)
                if (down + up > 0) did[Fix.LIGHT] = when { down > .3f && up > .3f -> "亮处压下来，${if (main != null) "脸" else "暗处"}提亮了"; down > .3f -> "亮处压下来了"; up > .3f -> "${if (main != null) "脸" else "暗处"}提亮了"; else -> "光线调匀了一点" }
            }
        }
        val patched = if (Fix.FACE in off) emptyList() else faces.take(6).map { models.retouch(p, it, far, moles, mirrored) }
        if (patched.isNotEmpty()) did[Fix.FACE] = (if (patched.any { f -> f.marks.any { !it.kept } }) "去了痘，" else "") + "肤色匀了一点，" + patched.sumOf { it.marks.count(Mark::kept) }.let { if (it > 0) "留着 $it 颗痣" else "毛孔和纹路没动" }
        if (Fix.COLOR !in off) {
            val l = look ?: Look.of(r.scene, faces.isNotEmpty())
            val im = p.img()
            val lift = if (Fix.LIGHT in off) 1f else looks.lift(im, main)
            Dark.grade(p, looks.table(l, look != null, lift, im), l.grain, l.corner, floatArrayOf(main?.cx?.coerceIn(.3f, .7f) ?: .5f, main?.cy?.coerceIn(.3f, .7f) ?: .5f), l.depth)
            did[Fix.COLOR] = "配了「${l.title}」色调" + if (lift > 1.15f) "，整张提亮了" else ""
        }
        return Fixed(p, view(p), did, r.scene, faces.isNotEmpty(), patched)
    }

    /** 抹掉 [who]：取他周围一大块，交给模型补，补好的地方盖回来。 */
    private fun erase(b: Bitmap, who: Box, models: Models): Boolean {
        val g = max(who.w * b.width, who.h * b.height) * 1.6f
        val x1 = max(0f, who.cx * b.width - g).toInt()
        val y1 = max(0f, who.cy * b.height - g).toInt()
        val w = min(b.width.toFloat(), who.cx * b.width + g).toInt() - x1
        val h = min(b.height.toFloat(), who.cy * b.height + g).toInt() - y1
        val part = view(Bitmap.createBitmap(b, x1, y1, w, h), 1024f)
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
