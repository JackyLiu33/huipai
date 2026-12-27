package app.huipai.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import app.huipai.Mark
import app.huipai.Patched
import kotlin.math.hypot
import kotlin.math.max

/** 脸上哪些去掉、哪些留着，人说了算。[onDone] 给的是每张脸上改过的那几颗。 */
@Composable
fun Spots(faces: List<Patched>, onClose: () -> Unit, onDone: (Map<Patched, List<Mark>>) -> Unit) {
    var now by remember { mutableStateOf(faces.associateWith { it.marks }) }
    val changed = now.mapValues { (f, marks) -> marks - f.marks.toSet() }.filterValues { it.isNotEmpty() }
    Page(onClose, { BigButton(if (changed.isEmpty()) "点一下圈就能换" else "照这样改", on = changed.isNotEmpty()) { onDone(changed) } }) {
        T("白圈去掉，绿圈留着", 24, bold = true)
        T("点一下就换。没圈的地方也能点，点了就去掉。以后拍的每张照片都照你说的办。", 14, Modifier.padding(top = 2.dp, bottom = 14.dp), C.dim)
        for ((f, marks) in now) Spotted(f, marks) { now = now + (f to it) }
    }
}

/** 一张脸，没修以前的样子，每一颗都圈着。 */
@Composable
private fun Spotted(f: Patched, marks: List<Mark>, onChange: (List<Mark>) -> Unit) {
    val all by rememberUpdatedState(marks)
    val change by rememberUpdatedState(onChange)
    Image(
        remember(f) { f.photo.asImageBitmap() }, "脸",
        Modifier.padding(bottom = 12.dp).fillMaxWidth().aspectRatio(f.photo.width.toFloat() / f.photo.height).clip(RoundedCornerShape(16.dp)).pointerInput(f) {
            detectTapGestures { p ->
                val k = f.photo.width.toFloat() / size.width
                val m = all.minByOrNull { hypot(it.x - p.x * k, it.y - p.y * k) }?.takeIf { hypot(it.x - p.x * k, it.y - p.y * k) < max(it.r, 20.dp.toPx() * k) }
                change(when {
                    m == null -> all + Mark(p.x * k, p.y * k, .012f * f.photo.width, kept = false, found = false)
                    m.found -> all - m + m.copy(kept = !m.kept)
                    else -> all - m
                })
            }
        }.drawWithContent {
            drawContent()
            val k = size.width / f.photo.width
            for (m in marks) {
                val r = max(m.r * k, 9.dp.toPx())
                drawCircle(Color(0x59000000), r, Offset(m.x * k, m.y * k), style = Stroke(4.dp.toPx()))
                drawCircle(if (m.kept) C.green else Color.White, r, Offset(m.x * k, m.y * k), style = Stroke(if (m.kept) 2.5.dp.toPx() else 1.5.dp.toPx()))
            }
        },
    )
}
