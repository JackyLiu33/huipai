package app.huipai.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

object C {
    val amber = Color(0xFFFFC53D)
    val green = Color(0xFF3EDC81)
    val red = Color(0xFFFF7A6B)
    val page = Color(0xFF0E0F11)
    val card = Color(0xFF1B1C20)
    val raised = Color(0xFF2A2C32)
    val text = Color(0xFFF4F5F7)
    val dim = Color(0xFFB6B9C1)
    val faint = Color(0xFF858994)
}

@Composable
fun Theme(content: @Composable () -> Unit) = MaterialTheme(
    colorScheme = darkColorScheme(primary = C.amber, surface = C.card, onSurface = C.text, background = Color.Black, onBackground = C.text),
    content = content,
)

@Composable
fun T(
    text: String, size: Int, modifier: Modifier = Modifier, color: Color = C.text,
    bold: Boolean = false, align: TextAlign? = null, lines: Int = Int.MAX_VALUE,
) = Text(
    text, modifier, color, fontSize = size.sp, lineHeight = (size * 1.42f).sp,
    fontWeight = if (bold) FontWeight.SemiBold else FontWeight.Normal, textAlign = align, maxLines = lines, overflow = TextOverflow.Ellipsis,
)

@Composable
fun Glyph(id: Int, size: Dp, tint: Color = C.text, modifier: Modifier = Modifier) = Icon(painterResource(id), null, modifier.size(size), tint)

/** 圆形图标按钮。 */
@Composable
fun RoundButton(icon: Int, name: String, tint: Color = C.text, angle: Float = 0f, onClick: () -> Unit) = Box(
    Modifier.size(44.dp).clip(CircleShape).clickable(onClickLabel = name, onClick = onClick), Alignment.Center,
) { Icon(painterResource(icon), name, Modifier.size(24.dp).rotate(angle), tint) }

/** 主按钮。 */
@Composable
fun BigButton(text: String, modifier: Modifier = Modifier, color: Color = C.amber, ink: Color = Color(0xFF241A00), on: Boolean = true, onClick: () -> Unit) = Box(
    modifier.fillMaxWidth().height(52.dp).clip(RoundedCornerShape(26.dp)).background(if (on) color else C.raised).clickable(enabled = on, onClick = onClick),
    Alignment.Center,
) { T(text, 16, color = if (on) ink else C.dim, bold = true) }

/** 图标 + 一两行字，可以点。 */
@Composable
fun Line(icon: Int, tint: Color, title: String, more: String? = null, onClick: (() -> Unit)? = null) = Row((if (onClick == null) Modifier else Modifier.clickable(onClick = onClick)).fillMaxWidth().padding(vertical = 9.dp), Arrangement.spacedBy(12.dp)) {
    Glyph(icon, 22.dp, tint)
    Column(Modifier.weight(1f)) {
        T(title, 16)
        if (more != null) T(more, 14, color = C.dim)
    }
}
