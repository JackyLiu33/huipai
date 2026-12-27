package app.huipai

import android.graphics.Bitmap
import android.util.Log
import app.huipai.brain.Box
import app.huipai.brain.Face
import app.huipai.brain.Models
import app.huipai.brain.Moles
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** 脸上的一颗，在 [Patched.photo] 上的哪里、多大（像素）；[kept]：当痣留着，不然就是去掉了。[found]：不是人自己补点的。 */
data class Mark(val x: Float, val y: Float, val r: Float, val kept: Boolean, val found: Boolean = true)

/** 修过的一张脸，给人看去掉了哪些、留着哪些，好让他改。[photo] 是没去痘以前的样子，[mesh] 是脸上的点在 [photo] 上的位置，左右按照镜子的来。 */
class Patched(val photo: Bitmap, val marks: List<Mark>, val mesh: FloatArray)

/**
 * 修脸，照杂志修图师的路子：人原本的样子留着，只动临时的。痘和痘印换成旁边自己的好皮肤，深一块浅一块的地方匀一匀，泛红收一点，离太近拍大了的鼻子还原。
 * 痣、雀斑、毛孔、纹路、脸上的明暗都留着，不磨皮、不美白、不补光，脸型和五官不动。
 * @param focal 焦距有多少像素，不知道就是 0
 * @param mirrored 这张是照镜子的样子（自拍）
 */
fun Models.retouch(p: Bitmap, f: Face, focal: Float, moles: Moles, mirrored: Boolean): Patched {
    val s = 1.5f * max(f.box.w * p.width, f.box.h * p.height)
    val x = max(0, (f.box.cx * p.width - s / 2).roundToInt())
    val y = max(0, (f.box.cy * p.height - s / 2).roundToInt())
    val w = min(p.width, (f.box.cx * p.width + s / 2).roundToInt()) - x
    val h = min(p.height, (f.box.cy * p.height + s / 2).roundToInt()) - y
    val at = intArrayOf(x, y, w, h)
    fun inside(q: Pair<Float, Float>) = (q.first * p.width - x) / w to (q.second * p.height - y) / h
    val (x1, y1) = inside(f.box.x1 to f.box.y1)
    val (x2, y2) = inside(f.box.x2 to f.box.y2)
    val part = Dark.small(p, at, 768)
    val face = Face(Box(x1, y1, x2, y2), f.score, f.points.map(::inside))
    fun points(flip: Boolean) = mesh(part, 768, w, h, face, flip).also { for (i in it.indices) if (i % 3 < 2) it[i] += at[i % 3] }
    val mesh = points(false)
    val own = if (mirrored) mesh else points(true)

    // 给人看的只要脸，四周留一点，额头上面多留一点
    val xs = own.indices.filter { it % 3 == 0 }.map { own[it] }
    val ys = own.indices.filter { it % 3 == 1 }.map { own[it] }
    val m = .06f * (xs.max() - xs.min())
    val left = max(0, (xs.min() - m).toInt())
    val top = max(0, (ys.min() - 3 * m).toInt())
    val right = min(p.width, (xs.max() + m).toInt())
    val photo = Photos.view(Bitmap.createBitmap(p, left, top, right - left, min(p.height, (ys.max() + m).toInt()) - top), 1400f)
    val k = photo.width.toFloat() / (right - left)

    val specks = Dark.heal(p, at, mesh, spots(part), moles.on(own))
    Dark.soften(p, at, mesh, smooth(Dark.small(p, at, 512)), specks, focal)
    val marks = specks.asList().chunked(4) { (u, v, r, kept) -> Mark((x + u * w - left) * k, (y + v * h - top) * k, r * w * k, kept > 0) }
    if (BuildConfig.TRIAL) Log.i("Huipai", "spots " + marks.joinToString(" ") { "${it.x / photo.width},${it.y / photo.height},${if (it.kept) 1 else 0}" })
    return Patched(photo, marks, FloatArray(own.size) { when (it % 3) { 0 -> (own[it] - left) * k; 1 -> (own[it] - top) * k; else -> own[it] * k } })
}
