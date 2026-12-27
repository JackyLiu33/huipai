package app.huipai.brain

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.nio.ByteBuffer
import java.nio.FloatBuffer
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

class Thing(val box: Box, val score: Float, val label: Int)

/** 人体检测的原始结果：框、把握、17 个关节点（x、y、把握，COCO 顺序）。 */
class Body(val box: Box, val score: Float, val kp: Array<FloatArray>)

/** 一张脸。[points] 依次是两只眼睛（画面左边的在前）、鼻尖、嘴、两只耳朵。都是画面里的 0..1。 */
class Face(val box: Box, val score: Float, val points: List<Pair<Float, Float>>)

/**
 * 十个模型，全部在手机上算：
 * - body：RTMO-t，找人和 17 个关节点
 * - things：D-FINE-N，认 80 种东西
 * - focus：U²-Net-P，都不认识时看画面里什么最显眼
 * - crop：GAIC 构图打分（来自 AlignAI Studio），给一批取景框打 1～5 分
 * - outline、erase：RTMDet-Ins 描出一个人的轮廓，MI-GAN 把那里照着周围补上（一键改好时才读，用完就放掉，省内存）
 * - face、mesh：BlazeFace 找脸，MediaPipe Face Mesh 给出脸上 478 个点
 * - spots、smooth：阿里达摩院的 ABPN，一个指出痘和痘印在哪，一个给出怎么把肤色匀开
 */
class Models(private val load: (String) -> ByteArray) {
    private val env = OrtEnvironment.getEnvironment()
    private val options = OrtSession.SessionOptions().apply { setIntraOpNumThreads(4) }
    private val body = env.createSession(load("body.onnx"), options)
    private val things = env.createSession(load("things.onnx"), options)
    private val focus = env.createSession(load("focus.onnx"), options)
    private val crop = env.createSession(load("crop.onnx"), options)
    /** 压小了存的权重，读进来时一次解开，后面算得快三成；算完就把内存还回去，不然一直占着一个多 G。 */
    private val loose = OrtSession.SessionOptions().apply { setIntraOpNumThreads(4); addConfigEntry("session.disable_quant_qdq", "1"); setCPUArenaAllocator(false); setMemoryPatternOptimization(false) }
    private val face by lazy { env.createSession(load("face.onnx"), options) }
    private val mesh by lazy { env.createSession(load("mesh.onnx"), options) }
    private val spots by lazy { env.createSession(load("spots.onnx"), loose) }
    private val smooth by lazy { env.createSession(load("smooth.onnx"), loose) }

    private fun tensor(data: FloatArray, vararg shape: Long) = OnnxTensor.createTensor(env, FloatBuffer.wrap(data), shape)

    fun bodies(im: Img): List<Body> {
        val n = 416
        val r = n.toFloat() / max(im.w, im.h)
        val nw = (im.w * r).roundToInt()
        val nh = (im.h * r).roundToInt()
        val p = im.planes(nw, nh)
        val x = FloatArray(3 * n * n) { 114f }
        for (c in 0..2) for (y in 0 until nh) p[2 - c].copyInto(x, c * n * n + y * n, y * nw, y * nw + nw)   // 这个模型吃 BGR
        tensor(x, 1, 3, n.toLong(), n.toLong()).use { t ->
            body.run(mapOf("input" to t)).use { o ->
                @Suppress("UNCHECKED_CAST") val d = (o[0].value as Array<Array<FloatArray>>)[0]
                @Suppress("UNCHECKED_CAST") val k = (o[1].value as Array<Array<Array<FloatArray>>>)[0]
                return d.indices.filter { d[it][4] >= .3f }.map { i ->
                    Body(Box(d[i][0] / nw, d[i][1] / nh, d[i][2] / nw, d[i][3] / nh), d[i][4],
                        Array(17) { floatArrayOf(k[i][it][0] / nw, k[i][it][1] / nh, k[i][it][2]) })
                }
            }
        }
    }

    fun things(im: Img): List<Thing> {
        val n = 640
        val x = im.planes(n, n).flatten(1 / 255f)
        tensor(x, 1, 3, n.toLong(), n.toLong()).use { t ->
            things.run(mapOf("pixel_values" to t)).use { o ->
                @Suppress("UNCHECKED_CAST") val l = (o[0].value as Array<Array<FloatArray>>)[0]
                @Suppress("UNCHECKED_CAST") val b = (o[1].value as Array<Array<FloatArray>>)[0]
                val all = l.indices.map { i ->
                    val c = l[i].indices.maxBy { l[i][it] }
                    val (cx, cy, w, h) = b[i]
                    Thing(Box(cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2).clip(), 1 / (1 + exp(-l[i][c])), c)
                }.filter { it.score > .4f }.sortedByDescending { it.score }
                val keep = ArrayList<Thing>()
                for (a in all) if (keep.none { it.label == a.label && it.box.iou(a.box) > .5f }) keep += a
                return keep
            }
        }
    }

    /** 320×320 的“显眼程度”，0..1。 */
    fun focus(im: Img): FloatArray {
        val n = 320
        val p = im.planes(n, n)
        val mean = floatArrayOf(.485f, .456f, .406f)
        val std = floatArrayOf(.229f, .224f, .225f)
        val x = FloatArray(3 * n * n) { i -> (p[i / (n * n)][i % (n * n)] / 255 - mean[i / (n * n)]) / std[i / (n * n)] }
        tensor(x, 1, 3, n.toLong(), n.toLong()).use { t ->
            focus.run(mapOf("input.1" to t)).use { o ->
                @Suppress("UNCHECKED_CAST") val m = (o[0].value as Array<Array<Array<FloatArray>>>)[0][0]
                return FloatArray(n * n) { m[it / n][it % n] }
            }
        }
    }

    /** 给每个取景框打构图分（1～5，越高越好）。框都要在画面里面。 */
    fun score(im: Img, frames: List<Box>): FloatArray {
        val n = 256
        val x = im.planes(n, n).flatten(1 / 255f)
        val out = FloatArray(frames.size)
        tensor(x, 1, 3, n.toLong(), n.toLong()).use { t ->
            for (from in frames.indices step BATCH) {
                val b = FloatArray(BATCH * 4) { if (it % 4 < 2) 0f else 1f }
                val part = frames.subList(from, minOf(frames.size, from + BATCH))
                part.forEachIndexed { i, f -> b[i * 4] = f.x1; b[i * 4 + 1] = f.y1; b[i * 4 + 2] = f.x2; b[i * 4 + 3] = f.y2 }
                tensor(b, 1, BATCH.toLong(), 4).use { bt ->
                    crop.run(mapOf("image" to t, "boxes" to bt)).use { o ->
                        @Suppress("UNCHECKED_CAST") (o[0].value as Array<FloatArray>)[0].copyInto(out, from, 0, part.size)
                    }
                }
            }
        }
        return out
    }

    /** 描出 [who] 这个人（连同他背的、拿的东西）的轮廓：每个点是不是他，往外多描一圈。没找到就是 null。 */
    private fun outline(im: Img, who: Box): BooleanArray? {
        val n = 640
        val r = n.toFloat() / max(im.w, im.h)
        val w = (im.w * r).roundToInt()
        val h = (im.h * r).roundToInt()
        val p = im.planes(w, h)
        val mean = floatArrayOf(103.53f, 116.28f, 123.675f)
        val std = floatArrayOf(57.375f, 57.12f, 58.395f)
        val x = FloatArray(3 * n * n) { (114 - mean[it / (n * n)]) / std[it / (n * n)] }
        for (c in 0..2) for (i in 0 until w * h) x[c * n * n + i / w * n + i % w] = (p[2 - c][i] - mean[c]) / std[c]        // 这个模型吃 BGR
        val g = 80
        val mask = env.createSession(load("outline.onnx"), options).use { model ->
            tensor(x, 1, 3, n.toLong(), n.toLong()).use { t ->
                model.run(mapOf("input" to t)).use { o ->
                    @Suppress("UNCHECKED_CAST") val d = (o[0].value as Array<Array<FloatArray>>)[0]
                    val label = (o[1].value as Array<*>)[0] as LongArray
                    fun box(i: Int) = Box(d[i][0] / w, d[i][1] / h, d[i][2] / w, d[i][3] / h)
                    val best = d.indices.filter { label[it] == 0L && d[it][4] > .25f }.maxByOrNull { box(it).iou(who) }?.takeIf { box(it).iou(who) > .3f } ?: return null
                    val his = d.indices.filter { Names.isHeld(label[it].toInt()) && d[it][4] > .25f && box(it).inter(box(best)) > MINE * box(it).area }
                    @Suppress("UNCHECKED_CAST") val m = (o[2].value as Array<Array<Array<FloatArray>>>)[0]
                    Array(g) { y -> FloatArray(g) { x -> (his + best).maxOf { m[it][y][x] } } }
                }
            }
        }
        // 80×80 的轮廓放大回来，再往外多描一圈：影子边、头发丝也带上
        val on = BooleanArray(im.w * im.h) { i ->
            val u = ((i % im.w + .5f) * r / 8 - .5f).coerceIn(0f, g - 1.001f)
            val v = ((i / im.w + .5f) * r / 8 - .5f).coerceIn(0f, g - 1.001f)
            val a = u - u.toInt()
            val b = v - v.toInt()
            val up = mask[v.toInt()]
            val down = mask[v.toInt() + 1]
            (up[u.toInt()] * (1 - a) + up[u.toInt() + 1] * a) * (1 - b) + (down[u.toInt()] * (1 - a) + down[u.toInt() + 1] * a) * b > -.6f
        }
        val k = max(2, (.05f * max(who.w * im.w, who.h * im.h)).roundToInt())
        fun spread(m: BooleanArray, step: Int, length: Int, lines: Int, start: Int) = BooleanArray(m.size).also { out ->
            for (l in 0 until lines) { var last = -k - 1; var next = -1
                for (i in 0 until length) {
                    if (next < i) { next = i; while (next < length && !m[l * start + next * step]) next++ }
                    if (m[l * start + i * step]) last = i
                    out[l * start + i * step] = i - last <= k || next - i <= k && next < length
                } }
        }
        return spread(spread(on, 1, im.w, im.h, im.w), im.w, im.h, im.w, 1)
    }

    /**
     * 把 [who] 这个人抹掉，照着周围补上。返回的图只有补过的地方有颜色，别处透明，盖到原图上就行。
     * 认不出他的轮廓就不动，返回 null。
     */
    fun erase(im: Img, who: Box): Img? {
        val hole = outline(im, who) ?: return null
        // 取远近不同的三块各补一次，留和另外两次最像的：偶尔冒出来的怪东西，只会在其中一次里出现
        val tries = env.createSession(load("erase.onnx"), options).use { s -> listOf(1.6f to false, 2.2f to true, 2.8f to false).map { (c, flip) -> fill(s, im, hole, c, flip) } }
        val small = tries.map { it.planes(64, 64) }
        return tries[tries.indices.minBy { i -> small.sumOf { o -> (0..2).sumOf { c -> o[c].indices.sumOf { abs(o[c][it] - small[i][c][it]).toDouble() } } } }]
    }

    /** 补一次：以洞为中心取一块正方形，边长是洞的 [c] 倍。洞贴着画面哪边，那边就照镜子接出去，让模型两边都有参照。[flip] 是左右翻过来补。 */
    private fun fill(model: OrtSession, im: Img, hole: BooleanArray, c: Float, flip: Boolean): Img {
        val n = 512
        val xs = hole.indices.filter { hole[it] }.map { it % im.w }
        val ys = hole.indices.filter { hole[it] }.map { it / im.w }
        val x1 = xs.min(); val x2 = xs.max(); val y1 = ys.min(); val y2 = ys.max()
        val s = min(c * max(x2 - x1, y2 - y1), im.h.toFloat())
        val x0 = when { x1 < 3 -> -s / 2; x2 > im.w - 4 -> im.w - s / 2; s > im.w -> (im.w - s) / 2; else -> ((x1 + x2 - s) / 2).coerceIn(0f, im.w - s) }
        val y0 = ((y1 + y2 - s) / 2).coerceIn(0f, im.h - s)
        val x = ByteBuffer.allocateDirect(3 * n * n)
        val m = ByteBuffer.allocateDirect(n * n)
        for (i in 0 until n * n) {
            val u = x0 + ((if (flip) n - 1 - i % n else i % n) + .5f) * s / n
            val a = (if (u < 0) -u else if (u >= im.w) 2 * im.w - u else u) - .5f
            val b = y0 + (i / n + .5f) * s / n - .5f
            val p = im.at(a, b)
            for (k in 0..2) x.put(k * n * n + i, (p shr 16 - 8 * k).toByte())
            m.put(i, if (hole[b.roundToInt().coerceIn(0, im.h - 1) * im.w + a.roundToInt().coerceIn(0, im.w - 1)]) 0 else -1)
        }
        OnnxTensor.createTensor(env, x, longArrayOf(1, 3, n.toLong(), n.toLong()), OnnxJavaType.UINT8).use { a ->
            OnnxTensor.createTensor(env, m, longArrayOf(1, 1, n.toLong(), n.toLong()), OnnxJavaType.UINT8).use { b ->
                model.run(mapOf("image" to a, "mask" to b)).use { o ->
                    val r = (o[0] as OnnxTensor).byteBuffer
                    fun byte(k: Int, i: Int) = r[k * n * n + i].toInt() and 255
                    val out = Img(n, n, IntArray(n * n) { byte(0, it) shl 16 or (byte(1, it) shl 8) or byte(2, it) })
                    return Img(im.w, im.h, IntArray(hole.size) { i ->
                        if (!hole[i]) 0 else {
                            val u = (i % im.w + .5f - x0) * n / s
                            0xFF shl 24 or out.at((if (flip) n - u else u) - .5f, (i / im.w + .5f - y0) * n / s - .5f)
                        }
                    })
                }
            }
        }
    }

    // ---------- 脸 ----------

    private fun OrtSession.run(x: FloatArray, n: Long) = tensor(x, 1, 3, n, n).use { t -> run(mapOf("t0" to t)) }
    private fun OrtSession.Result.floats(name: String) = (this[name].get() as OnnxTensor).floatBuffer.let { b -> FloatArray(b.remaining()).also(b::get) }

    /** 找脸，清楚的在前。[near]：人头大概在哪。离得远、脸小的，要凑近了看才找得到。 */
    fun faces(im: Img, near: List<Box> = emptyList()): List<Face> {
        val all = (listOf(Box.FULL) + near).flatMap { look(im, it) }.sortedByDescending { it.score }
        val keep = ArrayList<Face>()
        for (f in all) if (keep.none { it.box.iou(f.box) > .3f }) keep += f
        return keep
    }

    private fun look(im: Img, at: Box): List<Face> {
        val n = 128
        val x0 = (at.x1 * im.w).toInt()
        val y0 = (at.y1 * im.h).toInt()
        val part = if (at == Box.FULL) im else im.part(x0, y0, max(8, (at.w * im.w).toInt()), max(8, (at.h * im.h).toInt()))
        val s = max(part.w, part.h)
        val w = part.w * n / s
        val h = part.h * n / s
        val x = FloatArray(3 * n * n) { -1f }
        part.planes(w, h).forEachIndexed { c, p -> for (i in p.indices) x[(c * n + i / w) * n + i % w] = p[i] / 127.5f - 1 }
        face.run(x, n.toLong()).use { o ->
            val r = o.floats("t175")
            val score = o.floats("t174")
            // 两层格子：16×16 每格猜 2 次，8×8 每格猜 6 次
            return score.indices.filter { score[it] > 0 }.map { i ->
                val (g, cell) = if (i < 512) 16 to i / 2 else 8 to (i - 512) / 6
                fun u(v: Float) = ((v / n + (cell % g + .5f) / g) * s + x0) / im.w
                fun v(v: Float) = ((v / n + (cell / g + .5f) / g) * s + y0) / im.h
                val k = i * 16
                Face(Box(u(r[k] - r[k + 2] / 2), v(r[k + 1] - r[k + 3] / 2), u(r[k] + r[k + 2] / 2), v(r[k + 1] + r[k + 3] / 2)), 1 / (1 + exp(-score[i])), List(6) { u(r[k + 4 + 2 * it]) to v(r[k + 5 + 2 * it]) })
            }
        }
    }

    /**
     * 脸上的 478 个点：x、y、深浅，单位都是照片的像素，从这一块的左上角算起。
     * @param part 脸周围那一块，缩成了 [n]×[n]，原来是 [w]×[h] @param f 脸在这一块里的什么地方
     * @param flip 照镜子看：第几个点是左右翻过来以后的，位置还是没翻时的
     */
    fun mesh(part: FloatArray, n: Int, w: Int, h: Int, f: Face, flip: Boolean = false): FloatArray {
        // 按两只眼睛摆正了再看
        val (a, b) = f.points
        val turn = atan2((b.second - a.second) * h, (b.first - a.first) * w)
        val k = 1.5f * max(f.box.w * w, f.box.h * h) / 256
        val c = cos(turn) * k
        val s = sin(turn) * k
        fun side(i: Float) = if (flip) 127 - i else i - 128
        fun x(i: Float, j: Float) = f.box.cx * w + side(i) * c - (j - 128) * s
        fun y(i: Float, j: Float) = f.box.cy * h + side(i) * s + (j - 128) * c
        val m = 256 * 256
        val im = FloatArray(3 * m)
        for (i in 0 until m) {
            val u = ((x((i % 256).toFloat(), (i / 256).toFloat()) + .5f) * n / w - .5f).coerceIn(0f, n - 1.001f)
            val v = ((y((i % 256).toFloat(), (i / 256).toFloat()) + .5f) * n / h - .5f).coerceIn(0f, n - 1.001f)
            val at = v.toInt() * n + u.toInt()
            val p = u - u.toInt()
            val q = v - v.toInt()
            for (z in 0..2) { val o = z * n * n + at; im[z * m + i] = (part[o] * (1 - p) + part[o + 1] * p) * (1 - q) + (part[o + n] * (1 - p) + part[o + n + 1] * p) * q }
        }
        val o = mesh.run(im, 256).use { it.floats("t473") }
        return FloatArray(o.size) { val i = it / 3 * 3; when (it % 3) { 0 -> x(o[i], o[i + 1]); 1 -> y(o[i], o[i + 1]); else -> o[it] * k } }
    }

    /** 哪里有痘：768×768，每个点 0..1。 */
    fun spots(part: FloatArray) = spots.run(part, 768).use { it.floats("t76") }

    /** 怎么把肤色匀开：3×512×512，.5 是不动，大了提亮，小了压暗。 */
    fun smooth(part: FloatArray) = smooth.run(part, 512).use { it.floats("t78") }

    private fun Array<FloatArray>.flatten(k: Float) = this[0].size.let { n -> FloatArray(3 * n) { this[it / n][it % n] * k } }

    private companion object {
        const val BATCH = 640
    }
}
