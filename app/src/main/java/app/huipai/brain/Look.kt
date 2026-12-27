package app.huipai.brain

import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/** 色调。[grain] 是胶片颗粒多少，[corner] 是主角四周压暗多少，[depth] 是明暗的层次加几成。顺序和 looks.bin 里的一样。 */
enum class Look(val title: String, val grain: Float = 0f, val corner: Float = 0f, val depth: Float = 0f) {
    CLEAR("通透"), FILM("胶片", .035f, .16f), JAPAN("日系"), NIGHT("夜色"), CCD("CCD", .03f, .1f), MONO("黑白", .05f, .18f, .25f), PORTRAIT("人像", .02f, .15f, .2f), FOOD("美食");

    companion object {
        /** 照着拍的是什么来配：看得见脸就是人像，再看有没有吃的、是不是夜里，别的都要通透。 */
        fun of(s: Scene, face: Boolean) = if (face) PORTRAIT else if (s.dish >= 0) FOOD else if (s.heroes.isNotEmpty()) PORTRAIT else if (s.dark) NIGHT else CLEAR
    }
}

/**
 * 调色都用一张 33×33×33 的色表：每种颜色换成什么颜色，蓝变得最慢，每格红绿蓝 0..1。
 * 八种色调是照着 RawTherapee Film Simulation Collection 里的胶片调出来的，存在 looks.bin 里。
 */
class Looks(private val data: ByteArray) {
    private fun of(l: Look) = FloatArray(SIZE) { (data[l.ordinal * SIZE + it].toInt() and 255) / 255f }

    /** 上几成。黑白不能留一点颜色，得上满。 */
    private fun much(l: Look, picked: Boolean) = if (l == Look.MONO) 1f else if (picked) PICKED else AUTO

    /** 先提亮 [lift] 倍，再上色调。[picked]：人自己挑的，浓一点。成片（[im]）还要先把灯光染上去的黄去掉一点。 */
    fun table(l: Look, picked: Boolean, lift: Float, im: Img? = null): FloatArray {
        val gain = im?.let(::white) ?: floatArrayOf(1f, 1f, 1f)
        val k = much(l, picked)
        val look = of(l)
        val out = FloatArray(SIZE)
        val c = FloatArray(3)
        val t = FloatArray(3)
        for (i in 0 until SIZE step 3) {
            for (z in 0..2) c[z] = min(1f, same(i + z) * gain[z])
            brighten(c, lift)
            look.at(c, t)
            for (z in 0..2) out[i + z] = lerp(c[z], t[z], k)
        }
        return out
    }

    /** 有脸（[face]）的照片整张灰暗、连一处亮的都没有，该提亮几倍：提到最亮的地方接近白、或者脸够亮了为止，最多大半档。本来就亮的、没有脸的是 1。 */
    fun lift(im: Img, face: Box?): Float {
        if (face == null) return 1f
        val top = im.gray(128, 128).sorted().let { it[it.size * 995 / 1000] }
        val skin = im.part(((face.cx - .3f * face.w) * im.w).toInt().coerceAtLeast(0), ((face.cy - .2f * face.h) * im.h).toInt().coerceAtLeast(0), max(2, (.6f * face.w * im.w).toInt()), max(2, (.6f * face.h * im.h).toInt())).gray(16, 16).sorted()[128]
        return min(decode(.9f) / decode(top / 255), .32f / decode(max(8f, skin) / 255)).coerceIn(1f, 1.7f)
    }

    /** 提亮 [g] 倍，越亮的提得越少：全白的还是全白，不会糊成一片。 */
    private fun brighten(c: FloatArray, g: Float) {
        for (z in 0..2) c[z] = encode(decode(c[z]) * g)
        val u = (c.max() - KNEE) / (1 - KNEE)
        if (u <= 0) return
        val full = (encode(g) - KNEE) / (1 - KNEE)
        val k = (KNEE + (1 - KNEE) * u * (1 + u / (full * full)) / (1 + u)) / c.max()
        for (z in 0..2) c[z] *= k
    }

    /** 灯光把白的东西染黄了多少：找亮的、颜色淡的，往白里拉一半。只有白的偏黄、整张也偏黄才动：窗外发蓝、屋里发黄的，拉哪边都不对。 */
    private fun white(im: Img): FloatArray {
        val (r, g, b) = im.planes(128, 128)
        val l = FloatArray(r.size) { .299f * r[it] + .587f * g[it] + .114f * b[it] }
        val least = l.sorted()[l.size * 3 / 5]
        val pale = l.indices.filter { l[it] > least && l[it] < 247 && max(r[it], max(g[it], b[it])).let { hi -> hi - min(r[it], min(g[it], b[it])) < .32f * hi } }
        if (pale.size < .02f * l.size) return floatArrayOf(1f, 1f, 1f)
        val mean = floatArrayOf(r.of(pale), g.of(pale), b.of(pale))
        if (mean[0] < 1.03f * mean[2] || r.sum() < b.sum()) return floatArrayOf(1f, 1f, 1f)
        val k = FloatArray(3) { (mean.average().toFloat() / mean[it]).pow(.5f).coerceIn(.88f, 1.14f) }
        return FloatArray(3) { k[it] / sqrt(k[1]) }
    }

    private fun FloatArray.of(at: List<Int>) = at.sumOf { this[it].toDouble() }.toFloat() / at.size

    /** 查表：[c] 换成什么颜色，写在 [out] 里。 */
    private fun FloatArray.at(c: FloatArray, out: FloatArray) {
        val x = c[0] * (N - 1); val y = c[1] * (N - 1); val z = c[2] * (N - 1)
        val i = min(x.toInt(), N - 2); val j = min(y.toInt(), N - 2); val k = min(z.toInt(), N - 2)
        for (o in 0..2) {
            fun line(j: Int, k: Int) = (((k * N + j) * N + i) * 3 + o).let { lerp(this[it], this[it + 3], x - i) }
            out[o] = lerp(lerp(line(j, k), line(j + 1, k), y - j), lerp(line(j, k + 1), line(j + 1, k + 1), y - j), z - k)
        }
    }

    companion object {
        private const val N = 33
        private const val SIZE = N * N * N * 3
        /** 色调上几成：自动配的淡一点，自己挑的浓一点。 */
        private const val AUTO = .65f
        private const val PICKED = .85f
        /** 提亮时，比这更亮的就收着提。 */
        private const val KNEE = .75f

        /** 线性亮度 ↔ 照片里存的数值。 */
        private fun decode(e: Float) = if (e <= .04045f) e / 12.92f else ((e + .055f) / 1.055f).pow(2.4f)
        private fun encode(x: Float) = if (x <= .0031308f) 12.92f * x else 1.055f * x.pow(1 / 2.4f) - .055f

        /** 什么都不改的那张表。 */
        private fun same(i: Int) = when (i % 3) { 0 -> i / 3 % N; 1 -> i / 3 / N % N; else -> i / 3 / N / N } / (N - 1f)
        private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t
    }
}
