package app.huipai

import android.graphics.Bitmap
import android.graphics.Rect
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.params.ColorSpaceTransform
import android.media.Image
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.roundToInt

/** 暗房，原生代码（src/main/cpp）：把一次连拍的原始数据合成一张照片，也给旧照片调光线。 */
object Dark {
    init { System.loadLibrary("dark") }

    external fun open(w: Int, h: Int, x: Int, y: Int, cw: Int, ch: Int, cfa: Int): Long
    external fun add(at: Long, raw: ByteBuffer, stride: Int)
    external fun drop(at: Long, which: Int)
    /** 出图多大，以半倍为单位：4 是放大拍的，3 是光线够、能多出细节的，2 是和原始数据一样大。 */
    external fun scale(at: Long, noise: Float): Int
    external fun develop(at: Long, facts: FloatArray, sc: Int, sr: Int, shade: FloatArray, pw: Int, ph: Int, preview: FloatArray, down: Float, turn: Int, k: Int, out: Bitmap): String?
    external fun close(at: Long)

    // 下面几样都直接改在照片上；box 是照片上的一块：左、上、宽、高

    /** 压亮处、提暗处。[subject] 是要拍的那块（左、上、右、下，0..1），[face]：它是不是脸。返回亮处压了几档、暗处提了几档；本来就好的不动，都是 0。 */
    external fun relight(photo: Bitmap, subject: FloatArray, face: Boolean): FloatArray
    /**
     * 去痘，痣留着。[mesh] 是脸上 478 个点，[prob] 是哪里有痘；[said] 是人点过的，三个数一处：照片上的 x、y，1 留着、0 去掉。
     * 返回找到的每一颗，四个数一颗：在这一块的左右、上下、多大（0..1），1 是当痣留着、0 是去掉了。
     */
    external fun heal(photo: Bitmap, box: IntArray, mesh: FloatArray, prob: FloatArray, said: FloatArray): FloatArray
    /** 深一块浅一块的地方匀一匀、泛红收一点、还原鼻子大小。[layer] 是网络给的提亮压暗层，[specks] 是 heal 找到的，留着的痣不动；[focal] 是焦距有多少像素，不知道就是 0。 */
    external fun soften(photo: Bitmap, box: IntArray, mesh: FloatArray, layer: FloatArray, specks: FloatArray, focal: Float)
    /** 加一点明暗的层次（[depth]），照色表 [lut] 换颜色，撒颗粒，把 [at]（主角在哪，0..1）四周压暗一点。 */
    external fun grade(photo: Bitmap, lut: FloatArray, grain: Float, corner: Float, at: FloatArray, depth: Float)
    /** 左右翻。 */
    external fun mirror(photo: Bitmap)
    /** 照片上的一块缩成 n×n：红、绿、蓝三份，0..1。这个不改照片。 */
    external fun small(photo: Bitmap, box: IntArray, n: Int): FloatArray
}

/** 进了多少光：快门 × 感光度。 */
fun CaptureResult.light() = (this[CaptureResult.SENSOR_EXPOSURE_TIME] ?: 1) * (this[CaptureResult.SENSOR_SENSITIVITY] ?: 1).toFloat()

/**
 * 正在攒的一次连拍。
 * @param zoom 放大了几倍：只留中间那一块
 * @param turn 顺时针转多少度才正
 */
class Burst(private val lens: CameraCharacteristics, private val w: Int, private val h: Int, zoom: Float, private val turn: Int, private val look: Tint) {
    /** 有效的那一块：有的手机给的原始数据，外面还带一圈没用的黑边。 */
    private val real = lens[CameraCharacteristics.SENSOR_INFO_PRE_CORRECTION_ACTIVE_ARRAY_SIZE]!!.takeIf { it.right <= w && it.bottom <= h } ?: Rect(0, 0, w, h)
    private val cw = (real.width() / zoom / 4).toInt() * 4
    private val ch = (real.height() / zoom / 4).toInt() * 4
    private val at = Dark.open(w, h, (real.left + (real.width() - cw) / 2) / 2 * 2, (real.top + (real.height() - ch) / 2) / 2 * 2, cw, ch, (lens[CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT] ?: 0) and 3)
    private val times = ArrayList<Long>()
    val size get() = times.size
    /** 每张大概多亮，隔几千个点取一个算的。这一组应该一样亮。 */
    private val levels = ArrayList<Float>()
    val uneven get() = levels.max() > 1.25f * levels.min()
    /** 感光元件报的各种数，找毛病用。 */
    var about = ""
        private set

    fun add(raw: Image) {
        val p = raw.planes[0]
        if (BuildConfig.TRIAL) kept += ByteArray(p.buffer.remaining()).also { b -> p.buffer.duplicate().get(b) } to p.rowStride
        Dark.add(at, p.buffer, p.rowStride / 2)
        val b = p.buffer.asShortBuffer()
        levels += (0 until b.limit() step 4001).map { b.get(it).toInt() and 0xFFFF }.average().toFloat() - lens[CameraCharacteristics.SENSOR_BLACK_LEVEL_PATTERN]!!.getOffsetForIndex(0, 0) + 1
        times += raw.timestamp
    }

    /** 合成。[shots] 是每一张的拍摄参数，[seen] 是按快门前预览的参数。返回照片和一句说明；洗出来不像样就是 null。 */
    fun develop(shots: List<CaptureResult>, seen: CaptureResult): Pair<Bitmap, String>? {
        // 有的手机改了曝光要过几张才生效：和大多数不一样的那几张不要
        val shot = shots.sortedBy { it.light() }[(shots.size - 1) / 2]
        val odd = times.indices.filter { i -> shots.any { it[CaptureResult.SENSOR_TIMESTAMP] == times[i] && abs(it.light() / shot.light() - 1) > .06f } }
        if (odd.size == size) return null
        for (i in odd.reversed()) Dark.drop(at, i)
        val black = shot[CaptureResult.SENSOR_DYNAMIC_BLACK_LEVEL] ?: lens[CameraCharacteristics.SENSOR_BLACK_LEVEL_PATTERN]!!.let { p -> FloatArray(4) { p.getOffsetForIndex(it % 2, it / 2).toFloat() } }
        val white = (shot[CaptureResult.SENSOR_DYNAMIC_WHITE_LEVEL] ?: lens[CameraCharacteristics.SENSOR_INFO_WHITE_LEVEL]!!).toFloat()
        // 白平衡用预览的：取景时看着是什么颜色，拍出来就是什么颜色
        val gain = seen[CaptureResult.COLOR_CORRECTION_GAINS]
        val g = gain?.let { (it.greenEven + it.greenOdd) / 2 } ?: 1f
        val neutral = floatArrayOf(good(g / (gain?.red ?: 2f)), 1f, good(g / (gain?.blue ?: 2f)))
        val iso = shot[CaptureResult.SENSOR_SENSITIVITY] ?: 100
        val noise = shot[CaptureResult.SENSOR_NOISE_PROFILE]?.takeIf { p -> p.all { it.first > 0 && it.first < .1 } }
        val step = (1.2 / (white - black[0])).pow(2)
        val shotNoise = noise?.map { it.first }?.average() ?: (8e-7 * iso)
        val readNoise = maxOf(noise?.map { it.second }?.average() ?: 0.0, step)
        val facts = black.take(4) + white + neutral.toList() + shotNoise.toFloat() + readNoise.toFloat() +
            listOf(CameraCharacteristics.SENSOR_COLOR_TRANSFORM1, CameraCharacteristics.SENSOR_COLOR_TRANSFORM2, CameraCharacteristics.SENSOR_FORWARD_MATRIX1, CameraCharacteristics.SENSOR_FORWARD_MATRIX2).flatMap { nine(lens[it]) } +
            (lens[CameraCharacteristics.SENSOR_REFERENCE_ILLUMINANT1] ?: 21).toFloat() + (lens[CameraCharacteristics.SENSOR_REFERENCE_ILLUMINANT2]?.toInt() ?: 21).toFloat()
        val map = shot[CaptureResult.STATISTICS_LENS_SHADING_CORRECTION_MAP]?.takeIf { lens[CameraCharacteristics.SENSOR_INFO_LENS_SHADING_APPLIED] != true && it.columnCount > 1 && it.rowCount > 1 }
        val shade = FloatArray(map?.gainFactorCount ?: 0).also { map?.copyGainFactors(it, 0) }

        val k = Dark.scale(at, shotNoise.toFloat())
        val (tw, th) = if (turn % 180 == 0) cw to ch else ch to cw
        val out = Bitmap.createBitmap(tw / 2 * k, th / 2 * k, Bitmap.Config.ARGB_8888)
        val down = log2(seen.light() * (seen[CaptureResult.CONTROL_POST_RAW_SENSITIVITY_BOOST] ?: 100) / 100 / shot.light())      // 比预览少曝了几档
        about = "有效 $real 黑 ${black.toList()} 白 $white 白点 ${neutral.toList()} 噪点 $shotNoise $readNoise（报的 ${shot[CaptureResult.SENSOR_NOISE_PROFILE]?.toList()}）标定 ${facts.drop(10)} " +
            "暗角图 ${map?.columnCount}×${map?.rowCount} ${shade.minOrNull()}～${shade.maxOrNull()} 畸变 ${shot[CaptureResult.LENS_DISTORTION]?.toList()} 曝光 ${shots.map { it.light() }} 亮度 $levels 预览 ${seen.light()}"
        if (BuildConfig.TRIAL) keep(facts, map?.columnCount ?: 0, map?.rowCount ?: 0, shade, down)
        val said = Dark.develop(at, facts.toFloatArray(), map?.columnCount ?: 0, map?.rowCount ?: 0, shade, look.w, look.h, look.rgb, down, turn, k, out) ?: return null
        return out to said + if (odd.isEmpty()) "" else "，另有 ${odd.size} 张曝光不对没用"
    }

    /** 内测时把这一组原样存下来，拿回电脑上用 tools/lab 的 dark 洗着看。 */
    private val kept = ArrayList<Pair<ByteArray, Int>>()
    private fun keep(facts: List<Float>, sc: Int, sr: Int, shade: FloatArray, down: Float) {
        val dir = File(System.getProperty("java.io.tmpdir")!!, "burst").apply { mkdirs() }
        kept.forEachIndexed { i, (b, row) -> File(dir, "$i.raw").outputStream().use { o -> for (y in 0 until h) o.write(b, y * row, w * 2) } }
        File(dir, "preview.ppm").outputStream().use { o -> o.write("P6\n${look.w} ${look.h}\n255\n".toByteArray()); o.write(ByteArray(look.rgb.size) { (255 * look.rgb[it].pow(1 / 2.2f)).roundToInt().toByte() }) }
        val sizes = "$w $h ${(lens[CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT] ?: 0) and 3}"
        File(dir, "meta.txt").writeText((listOf(sizes) + facts + kept.size + kept.indices.map { "$it.raw" } + sc + sr + shade.toList() + "down $down turn $turn zoom ${w / cw.toFloat()}").joinToString("\n"))
    }

    fun close() = Dark.close(at)

    private fun good(v: Float) = if (v.isFinite()) v.coerceIn(.15f, 2f) else .5f

    private fun nine(t: ColorSpaceTransform?) = List(9) { i -> t?.getElement(i % 3, i / 3)?.toFloat()?.takeIf { it.isFinite() } ?: 0f }
}
