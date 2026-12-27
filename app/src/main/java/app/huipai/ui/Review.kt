package app.huipai.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.net.Uri
import android.view.Surface
import android.view.TextureView
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import app.huipai.Compare
import app.huipai.Fix
import app.huipai.Fixed
import app.huipai.Made
import app.huipai.Photos
import app.huipai.R
import app.huipai.Studio
import app.huipai.brain.Caption
import app.huipai.brain.Look
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

/** 看一张照片。会拍拍的，看成片：换色调、配文案、发出去；旧照片，讲讲毛病，点「一键改好」就真的改出来。 */
@Composable
fun Review(c: Compare, studio: Studio, onAnother: () -> Unit, onClose: () -> Unit) = if (c.made != null) Finished(c, c.made, studio, onAnother, onClose) else Old(c, studio, onAnother, onClose)

/** 整页的架子：左上角关掉，中间能往下翻，按钮一直在最下面。底下要是还有一页，点不到它。 */
@Composable
fun Page(onClose: () -> Unit, buttons: @Composable ColumnScope.() -> Unit, content: @Composable ColumnScope.() -> Unit) {
    BackHandler(onBack = onClose)
    Column(Modifier.fillMaxSize().background(C.page).pointerInput(Unit) {}.safeDrawingPadding()) {
        Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) { RoundButton(R.drawable.ic_close, "关闭", onClick = onClose) }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp), content = content)
        Column(Modifier.padding(horizontal = 20.dp, vertical = 14.dp), Arrangement.spacedBy(10.dp), content = buttons)
    }
}

/** 交给别的 App：微信、Instagram…… */
private fun Context.send(uri: Uri) = startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("image/jpeg").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "发到哪里"))

@Composable
private fun Finished(c: Compare, first: Made, studio: Studio, onAnother: () -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    var m by remember { mutableStateOf(first) }
    var busy by remember { mutableStateOf(false) }
    var held by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf(false) }
    fun change(look: Look?, plain: Boolean, then: () -> Unit = {}) {
        busy = true
        studio.redo(m, look, plain) {
            if (it != null) { m = it; then() } else Toast.makeText(context, "没换成，这张照片可能已经删了", Toast.LENGTH_LONG).show()
            busy = false
        }
    }
    Page(onClose, {
        BigButton(if (busy) "正在换…" else "发出去", on = !busy) { context.send(m.shot.uri) }
        BigButton("修一张旧照片", color = C.raised, ink = C.text, onClick = onAnother)
    }) {
        val film by film(m.shot.uri)
        Box(Modifier.fillMaxWidth(), Alignment.Center) {
            Alone(m.view, if (busy) .5f else 1f, m.before.takeIf { held }, film?.let { m.shot.uri to it })
            if (busy) CircularProgressIndicator(color = C.amber)
        }
        Row(Modifier.fillMaxWidth().padding(top = 10.dp), Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally)) {
            T("按住这里看原图", 13, Modifier.clip(CircleShape).background(C.card).pointerInput(Unit) { detectTapGestures(onPress = { held = true; tryAwaitRelease(); held = false }) }.padding(horizontal = 18.dp, vertical = 8.dp), C.dim)
            // 重开过 App，去掉了哪些就不记得了：重新做一遍再给他看
            if (m.face && !m.plain) Missing(!busy) { if (m.patched.isEmpty()) change(m.look, false) { picking = m.patched.isNotEmpty() } else picking = true }
        }
        Strip(studio, m.before, Look.of(m.scene, m.face), m.look, m.plain, busy, { change(m.look, true) }) { change(it, false) }
        Captions { studio.captions(c, m.scene, m.face, it) }
        if (m.did.isNotEmpty()) Part("帮你做了什么") { for (d in m.did.values) Line(R.drawable.ic_check, C.green, d) }
        if (c.after != null) Part(c.title) {
            Row(Modifier.padding(vertical = 6.dp), Arrangement.spacedBy(10.dp)) { Shown(c.before, c.beforeName, C.dim, Modifier.weight(1f)); Shown(c.after, c.afterName, C.green, Modifier.weight(1f)) }
            for (p in c.points) Line(R.drawable.ic_check, C.green, p)
        }
        else if (c.points.isNotEmpty()) Part(c.title) { for (p in c.points) Line(R.drawable.ic_check, C.green, p) }
        Faults(c)
        T("原图在会拍里留 ${Photos.DAYS} 天，点上面的「原图」随时能换回去", 13, Modifier.padding(vertical = 16.dp), C.faint)
    }
    if (picking) Spots(m.patched, { picking = false }) {
        for ((f, marks) in it) studio.say(f, marks)
        picking = false
        change(m.look, false)
    }
}

/** 去痘去得不对（痣被去掉了、痘没去掉），从这里改。 */
@Composable
private fun Missing(on: Boolean, onClick: () -> Unit) = T("看去掉了哪些", 13, Modifier.clip(CircleShape).background(C.card).clickable(enabled = on, onClick = onClick).padding(horizontal = 18.dp, vertical = 8.dp), C.amber)

/** 色调：每一种都先在这张照片的小样上试给人看。[plain]：现在是原图；[onPlain] 是换回原图，旧照片没有这一项。 */
@Composable
private fun Strip(studio: Studio, photo: Bitmap, fit: Look, look: Look?, plain: Boolean, busy: Boolean, onPlain: (() -> Unit)?, onPick: (Look?) -> Unit) {
    var samples by remember { mutableStateOf(emptyMap<Look, Bitmap>()) }
    LaunchedEffect(photo) { studio.samples(photo) { samples = it } }
    @Composable
    fun Sample(b: Bitmap?, name: String, on: Boolean, pick: () -> Unit) = Column(Modifier.clip(RoundedCornerShape(12.dp)).clickable(enabled = !busy && !on, onClick = pick).padding(3.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(58.dp, 72.dp).clip(RoundedCornerShape(10.dp)).background(C.card).border(2.dp, if (on) C.amber else Color.Transparent, RoundedCornerShape(10.dp))) {
            if (b != null) Image(remember(b) { b.asImageBitmap() }, name, Modifier.fillMaxSize().padding(2.dp).clip(RoundedCornerShape(8.dp)), contentScale = ContentScale.Crop)
        }
        T(name, 12, Modifier.padding(top = 4.dp), if (on) C.amber else C.dim, bold = on)
    }
    Row(Modifier.fillMaxWidth().padding(top = 14.dp).horizontalScroll(rememberScrollState()), Arrangement.spacedBy(6.dp)) {
        if (onPlain != null) Sample(photo, "原图", plain, onPlain)
        Sample(samples[fit], "自动", !plain && look == null) { onPick(null) }
        for (l in Look.entries) Sample(samples[l], l.title, !plain && look == l) { onPick(l) }
    }
}

/** 文案：各种风格各一条，点一下就复制。不满意就换一批。 */
@Composable
private fun Captions(get: (Int) -> List<Caption>) {
    val context = LocalContext.current
    var round by remember { mutableIntStateOf(0) }
    var copied by remember { mutableStateOf<Caption?>(null) }
    val all = remember(round) { get(round) }
    Column(Modifier.padding(top = 18.dp).fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(C.card).padding(vertical = 6.dp)) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 6.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            T("文案，点一下就复制", 14, color = C.faint, bold = true)
            Row(Modifier.clip(CircleShape).clickable { round++ }.padding(horizontal = 12.dp, vertical = 9.dp), Arrangement.spacedBy(5.dp), Alignment.CenterVertically) { Glyph(R.drawable.ic_refresh, 17.dp, C.amber); T("换一批", 14, color = C.amber, bold = true) }
        }
        for (l in all) Row(
            Modifier.fillMaxWidth().clickable { context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("文案", l.text)); copied = l }.padding(horizontal = 16.dp, vertical = 9.dp),
            Arrangement.spacedBy(12.dp),
        ) {
            T(l.style, 12, Modifier.width(48.dp).padding(top = 2.dp), C.faint)
            T(l.text, 16, Modifier.weight(1f))
            if (l === copied) T("已复制", 13, Modifier.padding(top = 2.dp), C.green, bold = true) else Glyph(R.drawable.ic_copy, 18.dp, C.faint, Modifier.padding(top = 2.dp))
        }
    }
}

/** 一张旧照片：原图、建议构图并排，毛病在哪、为什么那样更好。 */
@Composable
private fun Old(c: Compare, studio: Studio, onAnother: () -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    var fixed by remember { mutableStateOf<Fixed?>(null) }
    var off by remember { mutableStateOf(emptySet<Fix>()) }
    var look by remember { mutableStateOf<Look?>(null) }
    var said by remember { mutableStateOf(emptyMap<Fix, String>()) }
    var busy by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var saved by remember { mutableStateOf<Uri?>(null) }
    /** 看过了，没有要改的。 */
    var fine by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf(false) }
    fun mend(skip: Set<Fix>, wear: Look?) {
        busy = true
        off = skip
        look = wear
        studio.fix(c, skip, wear) {
            if (it == null) Toast.makeText(context, "这张照片读不了，可能已经删了", Toast.LENGTH_LONG).show() else {
                said = said + it.did
                if (said.isEmpty()) fine = true else fixed = it
                saved = null
            }
            busy = false
        }
    }
    val f = fixed
    Page({ if (f != null) { fixed = null; off = emptySet(); look = null } else onClose() }, {
        val done = saved
        when {
            f == null -> BigButton(when { busy -> "正在改…"; fine -> if (c.faults.isEmpty()) "已经很好，不用改" else "这些只能下次拍好"; else -> "一键改好" }, on = !busy && !fine) { mend(emptySet(), null) }
            done != null -> BigButton("发出去") { context.send(done) }
            else -> BigButton(if (busy) "正在改…" else if (saving) "正在存…" else "存到相册", on = !busy && !saving && f.did.isNotEmpty()) {
                saving = true
                studio.save(c, f, look) { saving = false; saved = it; Toast.makeText(context, if (it != null) "已存到相册，原图没动" else "没存成，看看手机是不是满了", Toast.LENGTH_LONG).show() }
            }
        }
        BigButton("再看一张旧照", color = C.raised, ink = C.text, onClick = onAnother)
    }) {
        if (f == null) Judged(c) else {
            Mended(c, f, said, off, busy, { mend(it, look) }) {
                if (f.patched.isNotEmpty()) Row(Modifier.fillMaxWidth().padding(top = 10.dp), Arrangement.Center) { Missing(!busy) { picking = true } }
                Strip(studio, c.photo, Look.of(f.scene, f.face), look, false, busy || Fix.COLOR in off, null) { mend(off, it) }
            }
            Captions { studio.captions(c, f.scene, f.face, it) }
            Faults(c)
        }
    }
    if (picking && f != null) Spots(f.patched, { picking = false }) {
        for ((face, marks) in it) studio.say(face, marks)
        picking = false
        mend(off, look)
    }
}

/** 这张是实况的话，视频在文件里的什么地方。 */
@Composable
private fun film(uri: Uri): State<LongRange?> {
    val context = LocalContext.current
    return produceState(null, uri) { value = withContext(Dispatchers.IO) { try { Photos.film(context, uri) } catch (e: IOException) { null } catch (e: SecurityException) { null } } }
}

/** 诊断。拍的是实况的话，按住那张照片就会动。 */
@Composable
private fun Judged(c: Compare) {
    val film by film(c.uri)
    fun of(b: Bitmap) = film?.takeIf { b === c.photo }?.let { c.uri to it }
    T(c.title, 24, Modifier.padding(bottom = 16.dp), bold = true)
    // 竖的照片左右放，横的上下放，都尽量大
    val after = c.after
    when {
        after == null -> Alone(c.before, film = of(c.before))
        c.before.width <= c.before.height -> Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Shown(c.before, c.beforeName, C.dim, Modifier.weight(1f), c.frame, of(c.before))
            Shown(after, c.afterName, C.green, Modifier.weight(1f), film = of(after))
        }
        else -> Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Shown(c.before, c.beforeName, C.dim, Modifier.fillMaxWidth(), c.frame, of(c.before))
            Shown(after, c.afterName, C.green, Modifier.fillMaxWidth(), film = of(after))
        }
    }
    Faults(c)
    if (c.points.isNotEmpty()) Part(if (after == null) "好在哪" else "这样拍好在哪") { for (p in c.points) Line(R.drawable.ic_check, C.green, p) }
}

@Composable
private fun Faults(c: Compare) {
    if (c.faults.isNotEmpty()) Part("可以更好的地方") { for ((what, next) in c.faults) Line(R.drawable.ic_alert, C.amber, what, "下次：$next") }
}

/** 改好了：按住看原图；改了哪几样，不想要的可以关掉。[looks] 是挑色调的那一排。 */
@Composable
private fun Mended(c: Compare, f: Fixed, said: Map<Fix, String>, off: Set<Fix>, busy: Boolean, onChange: (Set<Fix>) -> Unit, looks: @Composable () -> Unit) {
    var held by remember { mutableStateOf(false) }
    T("改好了", 24, bold = true)
    T("按住照片，看原来的样子", 14, Modifier.padding(top = 2.dp, bottom = 14.dp), C.dim)
    Box(Modifier.fillMaxWidth().pointerInput(Unit) { detectTapGestures(onPress = { held = true; tryAwaitRelease(); held = false }) }, Alignment.Center) {
        Alone(f.view, if (busy) .5f else 1f, if (held) c.photo else null)
        if (busy) CircularProgressIndicator(color = C.amber)
    }
    looks()
    Part("改了什么") {
        for ((fix, words) in said) {
            val on = fix !in off
            Row(Modifier.fillMaxWidth().toggleable(on, !busy, Role.Switch) { onChange(if (it) off - fix else off + fix) }.padding(vertical = 4.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                T(words, 16, Modifier.weight(1f).padding(end = 12.dp), if (on) C.text else C.faint)
                Switch(on, null, Modifier.size(52.dp, 34.dp), colors = SwitchDefaults.colors(checkedThumbColor = Color(0xFF10341F), checkedTrackColor = C.green, uncheckedThumbColor = C.faint, uncheckedTrackColor = C.raised, uncheckedBorderColor = C.raised))
            }
        }
    }
}

@Composable
private fun Part(name: String, content: @Composable () -> Unit) = Column(Modifier.padding(top = 18.dp).fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(C.card).padding(horizontal = 16.dp, vertical = 12.dp)) {
    T(name, 14, Modifier.padding(bottom = 2.dp), C.faint, bold = true)
    content()
}

/** 单独一张大照片。按住时盖上原图，大小不变，免得画面跳。 */
@Composable
private fun Alone(b: Bitmap, alpha: Float = 1f, over: Bitmap? = null, film: Pair<Uri, LongRange>? = null) = Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(C.card), Alignment.Center) {
    val fit = (if (b.width <= b.height) Modifier.heightIn(max = 460.dp) else Modifier.fillMaxWidth()).aspectRatio(b.width.toFloat() / b.height)
    Image(remember(b) { b.asImageBitmap() }, "照片", fit.alpha(alpha))
    if (over != null) {
        Image(remember(over) { over.asImageBitmap() }, "原图", fit.background(C.card))
        Tag("原图", C.dim)
    }
    if (film != null) Film(film.first, film.second, fit)
}

/** 并排里的一张，左上角带名字。[frame] 是建议留下的那一块，框出来。 */
@Composable
private fun Shown(b: Bitmap, name: String, color: Color, modifier: Modifier, frame: app.huipai.brain.Box? = null, film: Pair<Uri, LongRange>? = null) = Box(modifier.clip(RoundedCornerShape(16.dp)).background(C.card), Alignment.Center) {
    Image(
        remember(b) { b.asImageBitmap() }, name,
        Modifier.fillMaxWidth().aspectRatio(b.width.toFloat() / b.height).drawWithContent {
            drawContent()
            if (frame != null) drawRoundRect(C.amber, Offset(frame.x1 * size.width, frame.y1 * size.height), Size(frame.w * size.width, frame.h * size.height), CornerRadius(6.dp.toPx()), Stroke(2.dp.toPx()))
        },
    )
    if (film != null) Film(film.first, film.second, Modifier.matchParentSize())
    Tag(name, color)
}

/** 实况：按住就在照片上播，松手停。[part] 是视频在文件里的位置。 */
@Composable
private fun BoxScope.Film(uri: Uri, part: LongRange, modifier: Modifier) {
    var held by remember { mutableStateOf(false) }
    Box(modifier.pointerInput(Unit) { detectTapGestures(onPress = { held = true; tryAwaitRelease(); held = false }) }) {
        if (held) AndroidView({ context ->
            TextureView(context).apply {
                isOpaque = false      // 第一帧出来以前，看到的还是照片
                surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                    private val player = MediaPlayer()
                    override fun onSurfaceTextureAvailable(s: SurfaceTexture, w: Int, h: Int) {
                        try { context.contentResolver.openFileDescriptor(uri, "r")!!.use { player.setDataSource(it.fileDescriptor, part.first, part.last + 1 - part.first) } } catch (e: IOException) { return }      // 刚刚删了
                        player.setSurface(Surface(s))
                        player.setOnPreparedListener { it.start() }
                        player.setOnErrorListener { _, _, _ -> true }
                        player.prepareAsync()
                    }
                    override fun onSurfaceTextureDestroyed(s: SurfaceTexture): Boolean { player.release(); return true }
                    override fun onSurfaceTextureSizeChanged(s: SurfaceTexture, w: Int, h: Int) = Unit
                    override fun onSurfaceTextureUpdated(s: SurfaceTexture) = Unit
                }
            }
        }, Modifier.fillMaxSize())
    }
    if (!held) T("实况，按住看", 12, Modifier.align(Alignment.BottomStart).padding(8.dp).clip(CircleShape).background(Color(0xB3000000)).padding(horizontal = 10.dp, vertical = 3.dp), C.amber, bold = true)
}

@Composable
private fun BoxScope.Tag(name: String, color: Color) = T(name, 12, Modifier.align(Alignment.TopStart).padding(8.dp).clip(CircleShape).background(Color(0xB3000000)).padding(horizontal = 10.dp, vertical = 3.dp), color, bold = true)
