package app.huipai.ui

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.huipai.Compare
import app.huipai.Fix
import app.huipai.Fixed
import app.huipai.R
import app.huipai.Studio

/** 对比和诊断：原图、建议构图并排，毛病在哪、为什么那样更好。点「一键改好」就真的改出来。 */
@Composable
fun Review(c: Compare, studio: Studio, onAnother: () -> Unit, onClose: () -> Unit) {
    var fixed by remember { mutableStateOf<Fixed?>(null) }
    var off by remember { mutableStateOf(emptySet<Fix>()) }
    var said by remember { mutableStateOf(emptyMap<Fix, String>()) }
    var busy by remember { mutableStateOf(false) }
    var saved by remember { mutableStateOf<Boolean?>(null) }
    /** 看过了，没有要改的。 */
    var fine by remember { mutableStateOf(false) }
    fun mend(skip: Set<Fix>) {
        busy = true
        off = skip
        studio.fix(c, skip) {
            said = said + it.did
            if (said.isEmpty()) fine = true else fixed = it
            saved = null
            busy = false
        }
    }
    val back = { if (fixed != null) { fixed = null; off = emptySet() } else onClose() }
    BackHandler(onBack = back)
    Column(Modifier.fillMaxSize().background(C.page).safeDrawingPadding()) {
        Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            RoundButton(R.drawable.ic_close, "关闭", onClick = back)
        }
        val f = fixed
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
            if (f == null) Judged(c) else Mended(c, f, said, off, busy) { mend(it) }
        }
        Column(Modifier.padding(horizontal = 20.dp, vertical = 14.dp), Arrangement.spacedBy(10.dp)) {
            if (f == null) BigButton(when { busy -> "正在改…"; fine -> if (c.faults.isEmpty()) "已经很好，不用改" else "这些只能下次拍好"; else -> "一键改好" }, on = !busy && !fine) { mend(emptySet()) }
            else BigButton(when { busy -> "正在改…"; saved == null -> "存到相册"; saved == false -> "正在存…"; else -> "已存到相册，原图没动" }, on = !busy && saved == null && f.did.isNotEmpty()) { saved = false; studio.save(f) { saved = true } }
            BigButton("再看一张旧照", color = C.raised, ink = C.text, onClick = onAnother)
        }
    }
}

/** 诊断。 */
@Composable
private fun Judged(c: Compare) {
    T(c.title, 24, Modifier.padding(bottom = 16.dp), bold = true)
    // 竖的照片左右放，横的上下放，都尽量大
    val after = c.after
    when {
        after == null -> Alone(c.before)
        c.before.width <= c.before.height -> Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Shown(c.before, c.beforeName, C.dim, Modifier.weight(1f), c.frame)
            Shown(after, c.afterName, C.green, Modifier.weight(1f))
        }
        else -> Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Shown(c.before, c.beforeName, C.dim, Modifier.fillMaxWidth(), c.frame)
            Shown(after, c.afterName, C.green, Modifier.fillMaxWidth())
        }
    }
    Faults(c)
    if (c.points.isNotEmpty()) Part(if (after == null) "好在哪" else "这样拍好在哪") { for (p in c.points) Line(R.drawable.ic_check, C.green, p) }
}

@Composable
private fun Faults(c: Compare) {
    if (c.faults.isNotEmpty()) Part("可以更好的地方") { for ((what, next) in c.faults) Line(R.drawable.ic_alert, C.amber, what, "下次：$next") }
}

/** 改好了：按住看原图；改了哪几样，不想要的可以关掉。 */
@Composable
private fun Mended(c: Compare, f: Fixed, said: Map<Fix, String>, off: Set<Fix>, busy: Boolean, onChange: (Set<Fix>) -> Unit) {
    var held by remember { mutableStateOf(false) }
    T("改好了", 24, bold = true)
    T("按住照片，看原来的样子", 14, Modifier.padding(top = 2.dp, bottom = 14.dp), C.dim)
    Box(Modifier.fillMaxWidth().pointerInput(Unit) { detectTapGestures(onPress = { held = true; tryAwaitRelease(); held = false }) }, Alignment.Center) {
        Alone(f.view, if (busy) .5f else 1f, if (held) c.photo else null)
        if (busy) CircularProgressIndicator(color = C.amber)
    }
    Part("改了什么") {
        for ((fix, words) in said) {
            val on = fix !in off
            Row(Modifier.fillMaxWidth().toggleable(on, !busy, Role.Switch) { onChange(if (it) off - fix else off + fix) }.padding(vertical = 4.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                T(words, 16, Modifier.weight(1f).padding(end = 12.dp), if (on) C.text else C.faint)
                Switch(on, null, Modifier.size(52.dp, 34.dp), colors = SwitchDefaults.colors(checkedThumbColor = Color(0xFF10341F), checkedTrackColor = C.green, uncheckedThumbColor = C.faint, uncheckedTrackColor = C.raised, uncheckedBorderColor = C.raised))
            }
        }
    }
    Faults(c)
}

@Composable
private fun Part(name: String, content: @Composable () -> Unit) = Column(Modifier.padding(top = 18.dp).fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(C.card).padding(horizontal = 16.dp, vertical = 12.dp)) {
    T(name, 14, Modifier.padding(bottom = 2.dp), C.faint, bold = true)
    content()
}

/** 单独一张大照片。按住时盖上原图，大小不变，免得画面跳。 */
@Composable
private fun Alone(b: Bitmap, alpha: Float = 1f, over: Bitmap? = null) = Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(C.card), Alignment.Center) {
    val fit = (if (b.width <= b.height) Modifier.heightIn(max = 460.dp) else Modifier.fillMaxWidth()).aspectRatio(b.width.toFloat() / b.height)
    Image(remember(b) { b.asImageBitmap() }, "照片", fit.alpha(alpha))
    if (over != null) {
        Image(remember(over) { over.asImageBitmap() }, "原图", fit.background(C.card))
        Tag("原图", C.dim)
    }
}

/** 并排里的一张，左上角带名字。[frame] 是建议留下的那一块，框出来。 */
@Composable
private fun Shown(b: Bitmap, name: String, color: Color, modifier: Modifier, frame: app.huipai.brain.Box? = null) = Box(modifier.clip(RoundedCornerShape(16.dp)).background(C.card), Alignment.Center) {
    Image(
        remember(b) { b.asImageBitmap() }, name,
        Modifier.fillMaxWidth().aspectRatio(b.width.toFloat() / b.height).drawWithContent {
            drawContent()
            if (frame != null) drawRoundRect(C.amber, Offset(frame.x1 * size.width, frame.y1 * size.height), Size(frame.w * size.width, frame.h * size.height), CornerRadius(6.dp.toPx()), Stroke(2.dp.toPx()))
        },
    )
    Tag(name, color)
}

@Composable
private fun BoxScope.Tag(name: String, color: Color) = T(name, 12, Modifier.align(Alignment.TopStart).padding(8.dp).clip(CircleShape).background(Color(0xB3000000)).padding(horizontal = 10.dp, vertical = 3.dp), color, bold = true)
