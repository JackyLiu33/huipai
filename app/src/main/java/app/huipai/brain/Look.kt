package app.huipai.brain

import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/** 色调。[grain] 是胶片颗粒多少，[corner] 是四角压暗多少。顺序和 looks.bin 里的一样。 */
enum class Look(val title: String, val grain: Float = 0f, val corner: Float = 0f) {
    CLEAR("通透"), FILM("胶片", .035f, .16f), JAPAN("日系"), NIGHT("夜色"), CCD("CCD", .03f, .1f), MONO("黑白", .05f, .18f), PORTRAIT("人像"), FOOD("美食");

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

    /** 只有色调，取景时用。[picked]：人自己挑的，浓一点。 */
    fun table(l: Look, picked: Boolean) = of(l).let { t -> FloatArray(SIZE) { lerp(same(it), t[it], much(l, picked)) } }

    /** 成片用的：先把灯光染上去的黄去掉一点，再上色调。 */
    fun table(im: Img, l: Look, picked: Boolean): FloatArray {
        val gain = white(im)
        val k = much(l, picked)
        val look = of(l)
        val out = FloatArray(SIZE)
        val c = FloatArray(3)
        val t = FloatArray(3)
        for (i in 0 until SIZE step 3) {
            for (z in 0..2) c[z] = min(1f, same(i + z) * gain[z])
            look.at(c, t)
            for (z in 0..2) out[i + z] = lerp(c[z], t[z], k)
        }
        return out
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

        /** 什么都不改的那张表。 */
        private fun same(i: Int) = when (i % 3) { 0 -> i / 3 % N; 1 -> i / 3 / N % N; else -> i / 3 / N / N } / (N - 1f)
        private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t
    }
}
