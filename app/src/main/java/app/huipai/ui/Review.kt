package app.huipai.ui

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import app.huipai.Compare
import app.huipai.R
import app.huipai.Studio

/** 对比和诊断：原图、建议构图并排，毛病在哪、为什么那样更好。 */
@Composable
fun Review(c: Compare, studio: Studio, onAnother: () -> Unit, onClose: () -> Unit) {
    var saved by remember { mutableStateOf<Boolean?>(null) }
    BackHandler(onBack = onClose)
    Column(Modifier.fillMaxSize().background(C.page).safeDrawingPadding()) {
        Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            RoundButton(R.drawable.ic_close, "关闭", onClick = onClose)
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
            T(c.title, 24, Modifier.padding(bottom = 16.dp), bold = true)
            // 竖的照片左右放，横的上下放，都尽量大
            val after = c.after
            when {
                after == null -> Shown(c.before, "", C.green, Modifier.fillMaxWidth())
                c.before.width <= c.before.height -> Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Shown(c.before, c.beforeName, C.dim, Modifier.weight(1f), c)
                    Shown(after, c.afterName, C.green, Modifier.weight(1f))
                }
                else -> Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Shown(c.before, c.beforeName, C.dim, Modifier.fillMaxWidth(), c)
                    Shown(after, c.afterName, C.green, Modifier.fillMaxWidth())
                }
            }
            if (c.faults.isNotEmpty()) Part("可以更好的地方") { for ((what, next) in c.faults) Line(R.drawable.ic_alert, C.amber, what, "下次：$next") }
            if (c.points.isNotEmpty()) Part(if (after == null) "好在哪" else "这样拍好在哪") { for (p in c.points) Line(R.drawable.ic_check, C.green, p) }
        }
        Column(Modifier.padding(horizontal = 20.dp, vertical = 14.dp), Arrangement.spacedBy(10.dp)) {
            if (c.fix != null) BigButton(when (saved) { null -> "存下建议版"; false -> "正在存…"; true -> "已存到相册，原图没动" }, on = saved == null) { saved = false; studio.save(c) { saved = true } }
            BigButton("再看一张旧照", color = C.raised, ink = C.text, onClick = onAnother)
        }
    }
}

@Composable
private fun Part(name: String, content: @Composable () -> Unit) = Column(Modifier.padding(top = 18.dp).fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(C.card).padding(horizontal = 16.dp, vertical = 12.dp)) {
    T(name, 14, Modifier.padding(bottom = 2.dp), C.faint, bold = true)
    content()
}

/** 一张照片，左上角带名字。原图上把建议留下的那一块框出来。 */
@Composable
private fun Shown(b: Bitmap, name: String, color: Color, modifier: Modifier, frameOf: Compare? = null) = Box(modifier.clip(RoundedCornerShape(16.dp)).background(C.card), Alignment.Center) {
    val f = frameOf?.fix?.takeIf { it.tilt == 0f }?.frame
    Image(
        remember(b) { b.asImageBitmap() }, name,
        (if (b.width <= b.height && name == "") Modifier.heightIn(max = 460.dp) else Modifier.fillMaxWidth()).aspectRatio(b.width.toFloat() / b.height).drawWithContent {
            drawContent()
            if (f != null) drawRoundRect(C.amber, Offset(f.x1 * size.width, f.y1 * size.height), Size(f.w * size.width, f.h * size.height), CornerRadius(6.dp.toPx()), Stroke(2.dp.toPx()))
        },
    )
    if (name != "") T(name, 12, Modifier.align(Alignment.TopStart).padding(8.dp).clip(CircleShape).background(Color(0xB3000000)).padding(horizontal = 10.dp, vertical = 3.dp), color, bold = true)
}
