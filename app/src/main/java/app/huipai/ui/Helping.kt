package app.huipai.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.huipai.Help
import app.huipai.Studio
import app.huipai.track.Coach
import app.huipai.track.Relay
import kotlin.math.abs

/** 你打算站在哪：脚的位置和身高，按人看到的正方向，0..1。默认站右边三分之一、全身。 */
data class Who(val x: Float = .66f, val foot: Float = .94f, val tall: Float = .62f, val turned: Int = 0)

/** 定画面时可以拖动虚线小人；交出去以后，小人和圆点都粘在景物上。 */
@Composable
fun HelpOverlay(studio: Studio, who: Who, onWho: (Who) -> Unit) {
    val now = clock()
    val latest by rememberUpdatedState(who)
    val setting = studio.help == Help.SET
    Canvas(Modifier.fillMaxSize().pointerInput(setting) {
        if (setting) detectTransformGestures { _, pan, zoom, _ ->
            val w = latest
            val (dx, dy) = when (w.turned) {      // 手指在屏幕上的移动，换成横着看时的方向
                90 -> -pan.y / size.height to pan.x / size.width
                270 -> pan.y / size.height to -pan.x / size.width
                180 -> -pan.x / size.width to -pan.y / size.height
                else -> pan.x / size.width to pan.y / size.height
            }
            onWho(w.copy(x = (w.x + dx).coerceIn(.08f, .92f), foot = (w.foot + dy).coerceIn(.4f, 1.3f), tall = (w.tall * zoom).coerceIn(.2f, 1.3f)))
        }
    }) {
        val t = now()
        val relay = studio.relay
        fun place(u: Float, v: Float): Offset {
            val p = Coach.toView(u, v, who.turned).let { (x, y) -> relay?.at(x, y) ?: (x to y) }
            return Offset(p.first * size.width, p.second * size.height)
        }
        thirds(.16f)
        clipRect { figure(place(who.x, who.foot - who.tall), place(who.x, who.foot), who.turned, if (relay?.stage == Relay.Stage.READY) C.green else C.amber) }
        if (relay != null) follow(relay.at(.5f, .5f), relay.stage == Relay.Stage.READY, t)
        roundCorners()
    }
}

/** 接过手机的人不一定看得懂中文，所以英文在上、中文在下。 */
@Composable
fun HelpWords(studio: Studio) {
    if (studio.help == Help.SET) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            T("先把画面摆成你想要的样子", 20, bold = true)
            T("把虚线小人拖到你要站的地方，两指能放大缩小", 15, Modifier.padding(top = 3.dp), C.dim, align = TextAlign.Center)
        }
        return
    }
    studio.beat
    val r = studio.relay ?: return
    val (x, y) = r.at(.5f, .5f)
    val ready = r.stage == Relay.Stage.READY
    val (en, zh) = when {
        ready -> "Perfect — press the button" to "好了，按下面的按钮"
        r.stage == Relay.Stage.FAR && abs(x - .5f) > abs(y - .5f) -> if (x > .5f) "Turn right" to "往右转" else "Turn left" to "往左转"
        r.stage == Relay.Stage.FAR -> if (y > .5f) "Tilt down" to "往下一点" else "Tilt up" to "往上一点"
        abs(r.roll) > 45 -> "Rotate the phone" to "把手机转个方向拿"
        r.scale > 1.25f -> "Take a step back" to "往后退一步"
        r.scale < .8f -> "Take a step forward" to "往前走一步"
        else -> "Move the ring onto the yellow dot" to "移动手机，用圆环套住黄点"
    }
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        T(en, 22, color = if (ready) C.green else C.text, bold = true, align = TextAlign.Center)
        T(zh, 15, Modifier.padding(top = 3.dp), C.dim)
        T(if (studio.clicks > 0) "Photos taken 已拍 ${studio.clicks}" else "Ask them to stand in the outline 让他站进虚线里", 13, Modifier.padding(top = 5.dp), C.faint)
    }
}
