package app.huipai.brain

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.nio.FloatBuffer
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.roundToInt

class Thing(val box: Box, val score: Float, val label: Int)

/** 人体检测的原始结果：框、把握、17 个关节点（x、y、把握，COCO 顺序）。 */
class Body(val box: Box, val score: Float, val kp: Array<FloatArray>)

/**
 * 四个模型，全部在手机上算：
 * - body：RTMO-t，找人和 17 个关节点
 * - things：D-FINE-N，认 80 种东西
 * - focus：U²-Net-P，都不认识时看画面里什么最显眼
 * - crop：GAIC 构图打分（来自 AlignAI Studio），给一批取景框打 1～5 分
 */
class Models(load: (String) -> ByteArray) {
    private val env = OrtEnvironment.getEnvironment()
    private val options = OrtSession.SessionOptions().apply { setIntraOpNumThreads(4) }
    private val body = env.createSession(load("body.onnx"), options)
    private val things = env.createSession(load("things.onnx"), options)
    private val focus = env.createSession(load("focus.onnx"), options)
    private val crop = env.createSession(load("crop.onnx"), options)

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

    private fun Array<FloatArray>.flatten(k: Float) = this[0].size.let { n -> FloatArray(3 * n) { this[it / n][it % n] * k } }

    private companion object {
        const val BATCH = 640
    }
}
