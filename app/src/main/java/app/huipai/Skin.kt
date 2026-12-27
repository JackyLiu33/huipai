package app.huipai

import android.graphics.Bitmap
import app.huipai.brain.Box
import app.huipai.brain.Face
import app.huipai.brain.Models
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 微 P：别人看不出修过。痘和痘印换成旁边自己的好皮肤，皱纹、泛红淡一些，脸上补一点光，离太近拍大了的鼻子还原。痣和毛孔留着，脸型和五官不动。
 * @param focal 焦距有多少像素，不知道就是 0
 */
fun Models.retouch(p: Bitmap, f: Face, focal: Float) {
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
    val mesh = mesh(part, 768, w, h, Face(Box(x1, y1, x2, y2), f.score, f.points.map(::inside)))
    for (i in mesh.indices) if (i % 3 < 2) mesh[i] += at[i % 3]
    val moles = Dark.heal(p, at, mesh, spots(part))
    Dark.soften(p, at, mesh, smooth(Dark.small(p, at, 512)), moles, focal)
}
