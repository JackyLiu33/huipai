package app.huipai.ui

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import app.huipai.Compare
import app.huipai.Help
import app.huipai.R
import app.huipai.Studio
import app.huipai.brain.Look
import app.huipai.brain.Step
import app.huipai.track.Phase
import app.huipai.track.Relay
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.roundToInt

/** 拍照的主界面。[onOld] 是去挑一张旧照片。 */
@Composable
fun Shoot(studio: Studio, onOld: () -> Unit, onReview: (Compare) -> Unit, onMore: () -> Unit) {
    val help = studio.help
    var who by remember { mutableStateOf(Who()) }
    // 横着拿时，图标和字跟着转正
    val angle by animateFloatAsState(when (studio.turned) { 90 -> -90f; 270 -> 90f; 180 -> 180f; else -> 0f }, tween(260), label = "angle")
    BackHandler(help != Help.OFF) { studio.helpEnd() }

    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (help == Help.OFF) {
                if (studio.cam.flashes) RoundButton(if (studio.flash) R.drawable.ic_flash_on else R.drawable.ic_flash_off, "闪光灯", if (studio.flash) C.amber else C.text, angle, studio::toggleFlash)
                Spacer(Modifier.weight(1f))
                Chip("实况", studio.live, onClick = studio::toggleLive)
                Spacer(Modifier.width(8.dp))
                Chip("教练", studio.coaching, onClick = studio::toggleCoach)
                Spacer(Modifier.width(8.dp))
                if (!studio.selfie) Chip("请人帮拍", false, R.drawable.ic_help) { who = Who(turned = studio.turned); studio.helpStart() }
                RoundButton(R.drawable.ic_more, "更多", angle = angle, onClick = onMore)
            } else {
                RoundButton(R.drawable.ic_close, "结束帮拍", angle = angle, onClick = studio::helpEnd)
                T(if (help == Help.GO) "结束 Exit" else "请人帮拍", 15, color = C.dim)
            }
        }

        Box(Modifier.fillMaxWidth().aspectRatio(3 / 4f)) {
            key(studio.cam) { AndroidView({ studio.cam.view }, Modifier.fillMaxSize()) }
            Box(
                Modifier.fillMaxSize()
                    .pointerInput(help) { if (help != Help.SET) detectTapGestures { studio.focus(it.x / size.width, it.y / size.height, it) } }
                    .pointerInput(help) { if (help == Help.OFF) touches(studio) },
            )
            when {
                help != Help.OFF -> HelpOverlay(studio, who) { who = it }
                studio.coaching && !studio.selfie -> Overlay({ studio.cue }, { studio.lean }, { studio.turned }, Modifier.fillMaxSize())
                else -> Plain(Modifier.fillMaxSize())
            }
            FocusMark(studio)
            if (help == Help.OFF && studio.coaching && studio.turned % 180 != 0) Upright(angle) { Hint(studio, Modifier.align(Alignment.TopCenter).padding(14.dp), true) }
            if (studio.lenses.size > 1) Lenses(studio, angle, Modifier.align(Alignment.BottomCenter).padding(bottom = 14.dp))
            LookName(studio)
            Blink(studio.clicks)
            if (help == Help.OFF) JustShot(studio, onReview)
        }

        if (help == Help.OFF) Looks(studio)
        Box(Modifier.fillMaxWidth().weight(1f).padding(horizontal = 20.dp), Alignment.Center) {
            when {
                help != Help.OFF -> HelpWords(studio)
                !studio.coaching -> T("教练已关。点上面的「教练」打开", 14, color = C.faint)
                studio.turned % 180 == 0 -> Hint(studio, Modifier, false)
            }
        }

        if (help == Help.SET) BigButton("定好了，交给对方", Modifier.padding(start = 28.dp, end = 28.dp, bottom = 34.dp), onClick = studio::helpPin)
        else Row(Modifier.fillMaxWidth().padding(start = 26.dp, end = 26.dp, bottom = 18.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            val last = studio.last
            val busy = studio.developing > 0
            if (last == null && !busy) { if (help == Help.OFF) Side("修旧照", angle, onOld) { Glyph(R.drawable.ic_diagnose, 26.dp) } else Spacer(Modifier.width(72.dp)) }
            else Side(if (busy) "成片中" else "刚拍的", angle, { if (last != null) onReview(last) }) {
                if (last != null) Image(remember(last) { last.photo.asImageBitmap() }, null, Modifier.fillMaxSize().alpha(if (busy) .4f else 1f), contentScale = ContentScale.Crop)
                if (busy) CircularProgressIndicator(Modifier.size(26.dp), C.amber, 3.dp)
            }
            val ready by remember { derivedStateOf { if (studio.help == Help.GO) { studio.beat; studio.relay?.stage == Relay.Stage.READY } else studio.coaching && studio.cue.phase == Phase.READY } }
            Shutter(ready, studio.shooting || studio.full, studio::shoot)
            if (help == Help.OFF) Side(if (studio.selfie) "后置" else "自拍", angle, studio::flip) { Glyph(R.drawable.ic_flip, 28.dp) } else Spacer(Modifier.width(72.dp))
        }
    }
}

/** 两个手指捏：变焦。一个手指左右滑：换色调。动了就不算点。 */
private suspend fun PointerInputScope.touches(studio: Studio) = awaitEachGesture {
    awaitFirstDown(false)
    var moved = Offset.Zero
    var fingers = 1
    do {
        val e = awaitPointerEvent()
        fingers = maxOf(fingers, e.changes.size)
        if (fingers > 1) e.calculateZoom().let { if (it != 1f) studio.pinch(it) } else moved += e.changes[0].positionChange()
        if (fingers > 1 || moved.getDistance() > viewConfiguration.touchSlop) e.changes.forEach { it.consume() }
    } while (e.changes.any { it.pressed })
    if (fingers == 1 && abs(moved.x) > 44.dp.toPx() && abs(moved.x) > 2 * abs(moved.y)) studio.wear(if (moved.x < 0) 1 else -1)
}

/** 色调。点一个就换上，画面当场就变。 */
@Composable
private fun Looks(studio: Studio) {
    val all = listOf(null) + Look.entries
    val at = all.indexOf(studio.chosen)
    val row = rememberLazyListState()
    LaunchedEffect(at) { row.animateScrollToItem(maxOf(0, at - 2)) }
    LazyRow(Modifier.fillMaxWidth().padding(top = 8.dp), row, PaddingValues(horizontal = 12.dp)) {
        items(all.size) { i ->
            val l = all[i]
            val on = i == at
            T(if (l != null) l.title else if (on) "自动 · ${studio.worn.title}" else "自动", 14, Modifier.clip(CircleShape).background(if (on) C.raised else Color.Transparent).clickable { studio.wear(l) }.padding(horizontal = 14.dp, vertical = 6.dp), if (on) C.amber else C.dim, bold = on)
        }
    }
}

/** 滑动换色调时，画面上闪一下名字。 */
@Composable
private fun BoxScope.LookName(studio: Studio) {
    val first = remember { studio.chosen }
    var changed by remember { mutableStateOf(false) }
    val a = remember { Animatable(0f) }
    LaunchedEffect(studio.chosen) {
        if (studio.chosen != first) changed = true
        if (changed) { a.snapTo(1f); delay(600); a.animateTo(0f, tween(350)) }
    }
    if (a.value > 0) T(studio.chosen?.title ?: "自动", 26, Modifier.align(Alignment.TopCenter).padding(top = 84.dp).alpha(a.value).clip(RoundedCornerShape(20.dp)).background(Color(0x73000000)).padding(horizontal = 22.dp, vertical = 8.dp), bold = true)
}

@Composable
private fun Chip(text: String, on: Boolean, icon: Int? = null, onClick: () -> Unit) = Row(
    Modifier.height(34.dp).clip(CircleShape).background(if (on) C.amber else C.raised).clickable(onClick = onClick).padding(horizontal = 13.dp),
    Arrangement.spacedBy(5.dp), Alignment.CenterVertically,
) {
    val ink = if (on) Color(0xFF241A00) else C.text
    if (icon != null) Glyph(icon, 17.dp, ink) else Box(Modifier.size(9.dp).clip(CircleShape).background(if (on) ink else C.faint))
    T(text, 13, color = ink, bold = true)
}

/** 提示：大字说怎么动，小字说为什么。 */
@Composable
private fun Hint(studio: Studio, modifier: Modifier, floating: Boolean) {
    val title by remember { derivedStateOf { studio.cue.title } }
    val why by remember { derivedStateOf { studio.cue.why } }
    val phase by remember { derivedStateOf { studio.cue.phase } }
    val step by remember { derivedStateOf { studio.cue.step } }
    val color by animateColorAsState(when (phase) { Phase.READY, Phase.ZOOM -> C.green; Phase.STEP -> C.amber; else -> C.text }, label = "hint")
    Column(
        if (floating) modifier.clip(RoundedCornerShape(18.dp)).background(Color(0x8C000000)).padding(horizontal = 18.dp, vertical = 10.dp) else modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (step != null) Glyph(if (step == Step.BACK) R.drawable.ic_back else R.drawable.ic_closer, 24.dp, color, Modifier.padding(end = 4.dp))
            Crossfade(title, animationSpec = tween(140), label = "title") { T(it, if (floating) 19 else 21, color = color, bold = true) }
        }
        Crossfade(why, animationSpec = tween(140), label = "why") { T(it, if (floating) 14 else 15, Modifier.padding(top = 2.dp), C.dim) }
    }
}

/** 横着拿手机时，把里面的内容整个转正。 */
@Composable
private fun Upright(angle: Float, content: @Composable BoxScope.() -> Unit) = Box(
    Modifier.fillMaxSize().layout { m, c ->
        val p = m.measure(Constraints.fixed(c.maxHeight, c.maxWidth))
        layout(c.maxWidth, c.maxHeight) { p.place((c.maxWidth - p.width) / 2, (c.maxHeight - p.height) / 2) }
    }.rotate(angle),
    content = content,
)

@Composable
private fun Plain(modifier: Modifier) = Canvas(modifier) {
    thirds(.16f)
    roundCorners()
}

@Composable
private fun Lenses(studio: Studio, angle: Float, modifier: Modifier) {
    val z = studio.zoom
    val at = studio.lenses.lastOrNull { it <= z + .01f } ?: studio.lenses.first()
    fun short(v: Float) = if (v >= 1 && (v * 10).roundToInt() % 10 == 0) "${v.roundToInt()}" else if (v < 1) "." + (v * 10).roundToInt() else "%.1f".format(v)
    Row(modifier.clip(CircleShape).background(Color(0x59000000)).padding(4.dp), Arrangement.spacedBy(2.dp), Alignment.CenterVertically) {
        for (l in studio.lenses) {
            val on = l == at
            Box(Modifier.size(if (on) 38.dp else 32.dp).clip(CircleShape).background(if (on) Color(0x80000000) else Color.Transparent).clickable { studio.lens(l) }, Alignment.Center) {
                T(if (on) short(z) + "×" else short(l), if (on) 13 else 12, Modifier.rotate(angle), if (on) C.amber else C.text, bold = true)
            }
        }
    }
}

@Composable
private fun Side(name: String, angle: Float, onClick: () -> Unit, content: @Composable BoxScope.() -> Unit) = Column(
    Modifier.width(72.dp).clip(RoundedCornerShape(16.dp)).clickable(onClick = onClick), horizontalAlignment = Alignment.CenterHorizontally,
) {
    Box(Modifier.size(54.dp).rotate(angle).clip(RoundedCornerShape(16.dp)).background(C.raised), Alignment.Center, content = content)
    T(name, 12, Modifier.padding(top = 5.dp), C.dim)
}

@Composable
private fun Shutter(ready: Boolean, busy: Boolean, onClick: () -> Unit) {
    val touch = remember { MutableInteractionSource() }
    val pressed by touch.collectIsPressedAsState()
    val ring by animateColorAsState(if (ready) C.green else Color.White, label = "ring")
    val inner by animateFloatAsState(if (pressed || busy) .82f else 1f, tween(90), label = "inner")
    val now = clock()
    Box(Modifier.size(86.dp), Alignment.Center) {
        // 可以拍的时候，外面一圈轻轻往外散
        Canvas(Modifier.fillMaxSize()) {
            if (ready) { val k = now() / 1e9f % 1.4f / 1.4f; drawCircle(C.green.copy(alpha = .5f * (1 - k)), size.minDimension / 2 * (.92f + .22f * k)) }
        }
        Box(Modifier.size(78.dp).clip(CircleShape).background(Color.Black).border(4.dp, ring, CircleShape).clickable(touch, null, onClick = onClick).semantics { contentDescription = "拍照" }, Alignment.Center) {
            Box(Modifier.size(62.dp).scale(inner).clip(CircleShape).background(Color.White))
        }
    }
}

/** 按快门时画面黑一下。 */
@Composable
private fun Blink(clicks: Int) {
    val a = remember { Animatable(0f) }
    LaunchedEffect(clicks) { if (clicks > 0) { a.snapTo(.9f); a.animateTo(0f, tween(220)) } }
    if (a.value > 0) Box(Modifier.fillMaxSize().alpha(a.value).background(Color.Black))
}

/** 点了哪里对焦。 */
@Composable
private fun BoxScope.FocusMark(studio: Studio) {
    val at = studio.focused ?: return
    val a = remember { Animatable(0f) }
    LaunchedEffect(at) { a.snapTo(1f); delay(700); a.animateTo(0f, tween(300)) }
    if (a.value > 0) Box(Modifier.align(Alignment.TopStart).offset { IntOffset(at.x.roundToInt() - 32.dp.roundToPx(), at.y.roundToInt() - 32.dp.roundToPx()) }.size(64.dp).alpha(a.value).border(1.5.dp, C.amber, RoundedCornerShape(14.dp)))
}

/** 成片做好了：前后对比的小卡片，几秒后自己收起来。 */
@Composable
private fun BoxScope.JustShot(studio: Studio, onReview: (Compare) -> Unit) {
    var show by remember { mutableStateOf(false) }
    LaunchedEffect(studio.lastAt) { if (studio.lastAt > 0) { show = true; delay(5000); show = false } }
    AnimatedVisibility(show, Modifier.align(Alignment.BottomCenter), enter = slideInVertically { it } + fadeIn(), exit = slideOutVertically { it } + fadeOut()) {
        val c = studio.last ?: return@AnimatedVisibility
        Row(
            Modifier.fillMaxWidth().padding(10.dp).clip(RoundedCornerShape(20.dp)).background(Color(0xF21B1C20)).clickable { show = false; onReview(c) }.padding(12.dp),
            Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
        ) {
            Small(c.before, c.beforeName)
            Small(c.photo, "成片")
            Column(Modifier.weight(1f).padding(start = 4.dp)) {
                T(c.title, 15, bold = true, lines = 2)
                T("已存到相册。点开配文案、换色调", 13, Modifier.padding(top = 4.dp), C.amber)
            }
        }
    }
}

@Composable
private fun Small(b: Bitmap, name: String) = Column(horizontalAlignment = Alignment.CenterHorizontally) {
    Image(remember(b) { b.asImageBitmap() }, name, Modifier.height(78.dp).clip(RoundedCornerShape(10.dp)))
    T(name, 11, Modifier.padding(top = 3.dp), C.dim)
}
