package app.huipai.ui

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.dp
import app.huipai.brain.Step
import app.huipai.track.Cue
import app.huipai.track.Phase
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sin

/** 每一次屏幕刷新的时间，画动画用。 */
@Composable
fun clock(): () -> Long {
    var now by remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) { while (true) withFrameNanos { now = it } }
    return { now }
}

/** 让位置和颜色慢慢过去，不要一跳一跳。 */
private class Ease {
    var at = Offset.Unspecified
    var corners = listOf<Offset>()
    /** 0 = 还在带，1 = 对准了 */
    var ok = 0f
    var guide = 0f
    var since = 0L
    private var was = Phase.LOOK
    private var last = 0L

    fun step(now: Long, c: Cue, size: Size) {
        val dt = ((now - last) / 1e6f).coerceIn(0f, 60f)
        last = now
        if (c.phase != was) { was = c.phase; since = now }
        val fast = 1 - exp(-dt / 40)
        val slow = 1 - exp(-dt / 110)
        val ready = c.phase == Phase.READY || c.phase == Phase.ZOOM
        ok += ((if (ready) 1f else 0f) - ok) * slow
        guide += ((if (c.phase == Phase.LOOK || c.phase == Phase.STEP) 0f else 1f) - guide) * slow
        fun px(p: Pair<Float, Float>) = Offset(p.first * size.width, p.second * size.height)
        val to = c.dot?.let(::px)
        at = if (to == null) Offset.Unspecified else if (at == Offset.Unspecified) to else at + (to - at) * fast
        val cs = c.corners?.map(::px)
        corners = if (cs == null) emptyList() else if (corners.isEmpty()) cs else corners.zip(cs) { a, b -> a + (b - a) * fast }
    }
}

private val shade = Color(0x59000000)

/** 画在取景画面上的东西：圆环、圆点、建议取景框、水平线、三分线。 */
@Composable
fun Overlay(cue: () -> Cue, lean: () -> Float, turned: () -> Int, modifier: Modifier = Modifier) {
    val now = clock()
    val ease = remember { Ease() }
    Canvas(modifier) {
        val c = cue()
        val t = now()
        ease.step(t, c, size)
        val age = (t - ease.since) / 1e9f
        thirds(.16f * ease.guide)
        if (c.phase == Phase.GUIDE || c.phase == Phase.ZOOM) clipRect { brackets(ease.corners, C.amber.copy(alpha = .85f)) }
        when (c.phase) {
            Phase.STEP -> chevrons(c.step == Step.BACK, t)
            Phase.LOOK -> ring(Color.White.copy(alpha = .55f), 2.dp.toPx()).also { searching(t) }
            Phase.GUIDE -> {
                ring(Color.White, 3.dp.toPx())
                if (ease.at != Offset.Unspecified) { trail(ease.at, t); dot(ease.at, t) }
            }
            Phase.ZOOM, Phase.READY -> {
                // 对准的一瞬间打个勾，一秒后淡出，不挡着画面
                val fade = if (c.phase == Phase.ZOOM) 1f else (1.6f - age).coerceIn(.28f, 1f)
                drawCircle(C.green.copy(alpha = .22f * fade * ease.ok), R.toPx(), center)
                ring(lerp(Color.White, C.green, ease.ok).copy(alpha = fade), 4.dp.toPx())
                if (fade > .3f) tick(C.green.copy(alpha = (fade - .28f) / .72f), ease.ok)
            }
        }
        level(lean(), turned())
        roundCorners()
    }
}

private val R = 30.dp

private fun DrawScope.ring(color: Color, width: Float) {
    drawCircle(shade.copy(alpha = shade.alpha * color.alpha), R.toPx(), center, style = Stroke(width + 3.dp.toPx()))
    drawCircle(color, R.toPx(), center, style = Stroke(width))
}

private fun DrawScope.searching(t: Long) = drawArc(
    Color.White, (t / 1e9f * 300) % 360, 70f, false, center - Offset(R.toPx(), R.toPx()), Size(2 * R.toPx(), 2 * R.toPx()),
    style = Stroke(3.dp.toPx(), cap = StrokeCap.Round),
)

private fun DrawScope.dot(at: Offset, t: Long) {
    val beat = .5f + .5f * sin(t / 1e9f * 2 * PI.toFloat() * 1.1f)
    drawCircle(C.amber.copy(alpha = .28f * (1 - beat)), 13.dp.toPx() + 12.dp.toPx() * beat, at)
    drawCircle(shade, 13.5.dp.toPx(), at)
    drawCircle(Color.White, 12.dp.toPx(), at)
    drawCircle(C.amber, 9.5.dp.toPx(), at)
}

/** 从圆环指向圆点的一串小点，朝圆点流动。 */
private fun DrawScope.trail(at: Offset, t: Long) {
    val d = at - center
    val len = d.getDistance()
    val from = R.toPx() + 8.dp.toPx()
    val to = len - 18.dp.toPx()
    if (to <= from) return
    val gap = 12.dp.toPx()
    var p = from + (t / 1e9f * 1.6f % 1f) * gap
    while (p < to) {
        val a = ((p - from) / gap).coerceAtMost(1f)
        drawCircle(shade, 3.2.dp.toPx(), center + d * (p / len), alpha = a)
        drawCircle(Color.White, 2.2.dp.toPx(), center + d * (p / len), alpha = a)
        p += gap
    }
}

private fun DrawScope.brackets(q: List<Offset>, color: Color) {
    if (q.isEmpty()) return
    val path = Path()
    for (i in 0..3) {
        fun toward(o: Offset): Offset { val d = o - q[i]; return q[i] + d * (22.dp.toPx() / d.getDistance()) }
        val a = toward(q[(i + 3) % 4])
        val b = toward(q[(i + 1) % 4])
        path.moveTo(a.x, a.y); path.lineTo(q[i].x, q[i].y); path.lineTo(b.x, b.y)
    }
    drawPath(path, shade, style = Stroke(5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
    drawPath(path, color, style = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
}

private fun DrawScope.tick(color: Color, grow: Float) {
    val s = 11.dp.toPx() * grow
    val path = Path().apply { moveTo(center.x - s, center.y + s * .05f); lineTo(center.x - s * .25f, center.y + s * .75f); lineTo(center.x + s, center.y - s * .7f) }
    drawPath(path, color, style = Stroke(4.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
}

/** 后退（朝自己）或走近（朝前）的大箭头。 */
private fun DrawScope.chevrons(back: Boolean, t: Long) {
    drawCircle(Color(0x73000000), 44.dp.toPx(), center)
    val dir = if (back) 1f else -1f
    for (i in 0..2) {
        val phase = (t / 1e9f * 1.3f + (if (back) 2 - i else i) * -.18f).mod(1f)
        val y = center.y + (i - 1) * 16.dp.toPx()
        val w = 15.dp.toPx()
        val path = Path().apply { moveTo(center.x - w, y - dir * 5.dp.toPx()); lineTo(center.x, y + dir * 5.dp.toPx()); lineTo(center.x + w, y - dir * 5.dp.toPx()) }
        drawPath(path, C.amber.copy(alpha = .35f + .65f * (1 - phase)), style = Stroke(4.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

fun DrawScope.thirds(alpha: Float) {
    if (alpha < .01f) return
    for (i in 1..2) {
        drawLine(Color.White, Offset(size.width * i / 3, 0f), Offset(size.width * i / 3, size.height), 1.dp.toPx(), alpha = alpha)
        drawLine(Color.White, Offset(0f, size.height * i / 3), Offset(size.width, size.height * i / 3), 1.dp.toPx(), alpha = alpha)
    }
}

/** 歪了就露出一条真正的水平线，和手机这边的两小段对齐就正了。 */
private fun DrawScope.level(lean: Float, turned: Int) {
    val show = ((abs(lean) - 1.2f) / .8f).coerceIn(0f, 1f) * ((25 - abs(lean)) / 5).coerceIn(0f, 1f)
    if (show == 0f) return
    val a = R.toPx() + 10.dp.toPx()
    val b = a + 46.dp.toPx()
    for (s in intArrayOf(-1, 1)) {
        rotate(-turned.toFloat(), center) { drawLine(Color.White, center + Offset(s * b, 0f), center + Offset(s * (b + 14.dp.toPx()), 0f), 2.5.dp.toPx(), StrokeCap.Round, alpha = .8f * show) }
        rotate(-turned - lean, center) { drawLine(C.amber, center + Offset(s * a, 0f), center + Offset(s * (b - 6.dp.toPx()), 0f), 2.5.dp.toPx(), StrokeCap.Round, alpha = show) }
    }
}

/** 取景画面的圆角：用黑色把四个角盖住。 */
fun DrawScope.roundCorners() {
    val r = CornerRadius(20.dp.toPx())
    val path = Path().apply { fillType = PathFillType.EvenOdd; addRect(Rect(Offset.Zero, size)); addRoundRect(RoundRect(Rect(Offset.Zero, size), r)) }
    drawPath(path, Color.Black)
}

/** 请人帮拍里的虚线小人，头顶在 [head]，脚在 [foot]。 */
fun DrawScope.figure(head: Offset, foot: Offset, turned: Int, color: Color) {
    val h = (foot - head).getDistance()
    val mid = (head + foot) / 2f
    fun part(x1: Float, y1: Float, x2: Float, y2: Float, r: Float) = Path().apply {
        addRoundRect(RoundRect(mid.x + x1 * h, mid.y + (y1 - .5f) * h, mid.x + x2 * h, mid.y + (y2 - .5f) * h, CornerRadius(r * h)))
    }
    val body = listOf(part(-.13f, .165f, .13f, .56f, .075f), part(-.1f, .4f, -.006f, 1f, .046f), part(.006f, .4f, .1f, 1f, .046f), part(-.068f, 0f, .068f, .136f, .068f))
        .reduce { a, b -> Path().apply { op(a, b, PathOperation.Union) } }
    rotate(-turned.toFloat(), mid) {
        drawPath(body, color.copy(alpha = .14f))
        drawPath(body, shade, style = Stroke(4.dp.toPx()))
        drawPath(body, color, style = Stroke(2.2.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(8.dp.toPx(), 6.dp.toPx()))))
    }
}

/** 请人帮拍：圆环、圆点；圆点跑到画面外时，在边上画个箭头指过去。 */
fun DrawScope.follow(p: Pair<Float, Float>, ready: Boolean, t: Long) {
    val at = Offset(p.first * size.width, p.second * size.height)
    val pad = 34.dp.toPx()
    if (ready) {
        drawCircle(C.green.copy(alpha = .25f), R.toPx(), center)
        ring(C.green, 5.dp.toPx())
        tick(C.green, 1f)
        return
    }
    ring(Color.White, 4.dp.toPx())
    if (at.x in 0f..size.width && at.y in 0f..size.height) { trail(at, t); dot(at, t); return }
    val edge = Offset(at.x.coerceIn(pad, size.width - pad), at.y.coerceIn(pad, size.height - pad))
    val d = (edge - center).let { it / it.getDistance() }
    val n = Offset(-d.y, d.x)
    val push = 6.dp.toPx() * (.5f + .5f * sin(t / 1e9f * 6))
    val tip = edge + d * (12.dp.toPx() + push)
    drawCircle(C.amber, 26.dp.toPx(), edge + d * (push - 4.dp.toPx()))
    val path = Path().apply {
        val back = tip - d * 14.dp.toPx()
        moveTo((back + n * 12.dp.toPx()).x, (back + n * 12.dp.toPx()).y); lineTo(tip.x - d.x * 2.dp.toPx(), tip.y - d.y * 2.dp.toPx()); lineTo((back - n * 12.dp.toPx()).x, (back - n * 12.dp.toPx()).y)
    }
    drawPath(path, Color(0xFF241A00), style = Stroke(5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
}
