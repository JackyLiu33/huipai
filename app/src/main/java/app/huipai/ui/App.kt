package app.huipai.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.huipai.BuildConfig
import app.huipai.Compare
import app.huipai.Photos
import app.huipai.R
import app.huipai.Studio

private const val DOWNLOAD = "https://github.com/JackyLiu33/huipai/raw/download/huipai.apk"

@Composable
fun App(studio: Studio, shared: Uri?, taken: () -> Unit) {
    var review by remember { mutableStateOf<Compare?>(null) }
    var reviewing by remember { mutableStateOf(false) }
    val open = { c: Compare -> review = c; reviewing = true }
    var busy by remember { mutableStateOf(false) }
    var more by remember { mutableStateOf(false) }
    val context = LocalContext.current
    fun diagnose(uri: Uri) {
        busy = true
        studio.judge(uri) {
            busy = false
            if (it != null) open(it) else Toast.makeText(context, "这张照片读不了，换一张试试", Toast.LENGTH_LONG).show()
        }
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { if (it != null) diagnose(it) }
    val choose = { pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
    LaunchedEffect(shared) { if (shared != null) { diagnose(shared); taken() } }
    // 实况要录声音，第一次用的时候问一次；不给也行，那就没有声音
    val mic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    val covered = reviewing || more || busy
    LaunchedEffect(covered) { studio.cover(covered) }
    LaunchedEffect(studio.allowed, studio.live) { if (studio.allowed && studio.asksMic()) mic.launch(Manifest.permission.RECORD_AUDIO) }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (studio.allowed) Shoot(studio, choose, open) { more = true } else Welcome(studio)
        AnimatedVisibility(reviewing, enter = fadeIn() + slideInVertically { it / 6 }, exit = fadeOut() + slideOutVertically { it / 6 }) {
            review?.let { key(it) { Review(it, studio, choose) { reviewing = false } } }
        }
        if (busy) Box(Modifier.fillMaxSize().background(Color(0xCC000000)), Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                CircularProgressIndicator(color = C.amber)
                T("正在看这张照片", 15, Modifier.padding(top = 16.dp), C.dim)
            }
        }
        More(more, studio, choose) { more = false }
    }
}

/** 第一次打开：说清楚怎么用、要什么权限。 */
@Composable
private fun Welcome(studio: Studio) {
    val context = LocalContext.current
    var refused by remember { mutableStateOf(false) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { studio.granted(it); refused = !it }
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Spacer(Modifier.weight(1f))
        Demo(Modifier.fillMaxWidth().height(190.dp))
        T("会拍", 34, Modifier.padding(top = 20.dp), bold = true)
        T("按一下，直接能发", 17, Modifier.padding(top = 4.dp, bottom = 26.dp), C.dim)
        Line(R.drawable.ic_check, C.green, "圆点亮了，移动手机，用圆环套住它")
        Line(R.drawable.ic_bulb, C.amber, "拍完自动修好", "转正、调光调色、去掉痘痘，你原本的样子留着")
        Line(R.drawable.ic_tap, C.text, "左右滑换色调，点哪里拍哪里")
        Line(R.drawable.ic_lock, C.dim, "照片只留在手机里", "没有联网权限，修图也在手机里做")
        Spacer(Modifier.weight(1f))
        if (refused) T("没有相机权限就拍不了。点下面的按钮，再点 Permissions → Camera → Allow only while using the app", 14, Modifier.padding(bottom = 14.dp), C.red)
        BigButton(if (refused) "去打开相机权限" else "开始", Modifier.padding(bottom = 20.dp)) {
            if (refused) {
                refused = false
                context.settings()
            } else ask.launch(Manifest.permission.CAMERA)
        }
    }
}

/** 打开系统里这个 App 的那一页，权限在那里改。 */
private fun Context.settings() = startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))

/** 演示：圆点滑进圆环，变绿。 */
@Composable
private fun Demo(modifier: Modifier) {
    val now = clock()
    Canvas(modifier) {
        val t = now() / 1e9f % 3.4f
        val k = ((t - .5f) / 1.3f).coerceIn(0f, 1f).let { it * it * (3 - 2 * it) }
        val ok = ((t - 1.8f) / .25f).coerceIn(0f, 1f)
        val from = center + Offset(74.dp.toPx(), -44.dp.toPx())
        val r = 34.dp.toPx()
        drawCircle(C.green.copy(alpha = .22f * ok), r, center)
        drawCircle(lerp(Color.White, C.green, ok), r, center, style = Stroke(5.dp.toPx()))
        drawCircle(lerp(C.amber, C.green, ok), 12.dp.toPx(), center + (from - center) * (1 - k))
    }
}

/** 修旧照、更新、隐私、致谢。 */
@Composable
private fun More(open: Boolean, studio: Studio, onOld: () -> Unit, close: () -> Unit) {
    val context = LocalContext.current
    BackHandler(open, close)
    AnimatedVisibility(open, enter = fadeIn(), exit = fadeOut()) {
        Box(Modifier.fillMaxSize().background(Color(0x99000000)).clickable(remember { MutableInteractionSource() }, null, onClick = close))
    }
    Box(Modifier.fillMaxSize(), Alignment.BottomCenter) {
        AnimatedVisibility(open, Modifier.statusBarsPadding().padding(top = 40.dp), enter = slideInVertically { it }, exit = slideOutVertically { it }) {
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp)).background(C.card)
                    .clickable(remember { MutableInteractionSource() }, null) {}.verticalScroll(rememberScrollState()).navigationBarsPadding().padding(24.dp),
                Arrangement.spacedBy(2.dp),
            ) {
                T("会拍 ${BuildConfig.VERSION_NAME}", 20, bold = true)
                Line(R.drawable.ic_diagnose, C.amber, "修一张旧照片", "挑一张，一键改好，再配文案") { close(); onOld() }
                Line(R.drawable.ic_lock, C.green, "照片只留在这台手机上", "没有联网权限，修脸也在手机里做，照片里不写拍摄位置" + if (studio.live && studio.hears) "。取景时会用麦克风录实况的声音，没按快门的马上就丢掉" else "")
                val kept = remember(open) { Photos.kept(context) }
                if (kept > 0) Line(R.drawable.ic_bulb, C.text, "原图留 ${Photos.DAYS} 天", "现在占了 $kept MB，到期自动清掉，相册里的成片不受影响")
                if (studio.live && !studio.hears) Line(R.drawable.ic_alert, C.amber, "实况现在没有声音", "点这里打开：Permissions → Microphone → Allow only while using the app") { context.settings() }
                val told = "会拍 ${BuildConfig.VERSION_NAME}，${if (studio.allowed) studio.cam.way else "相机没打开"}，${studio.report}\n${studio.details}"
                Line(R.drawable.ic_copy, C.text, "照片不对劲？点这里复制拍摄信息", studio.report.let { if (it.length > 40) it.take(40) + "…" else it }) { context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("拍摄信息", told)); Toast.makeText(context, "复制好了，发给帮你做这个 App 的人", Toast.LENGTH_LONG).show() }
                Line(R.drawable.ic_heart, C.amber, "用到的开源成果", "修皮肤 ABPN（阿里达摩院）、找脸 MediaPipe、认人 RTMO 和 RTMDet、认东西 D-FINE、找主角 U²-Net、取景磨皮 GPUPixel、实况 Grafika（都是 Apache 2.0）；胶片色彩 RawTherapee Film Simulation Collection（CC BY-SA 4.0）；连拍合成 Luma、构图打分 AlignAI Studio、抹掉路人 MI-GAN、实况 MotionSaver（MIT）；图标 Material Symbols")
                BigButton("下载最新版", Modifier.padding(top = 12.dp)) {
                    close()
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(DOWNLOAD)))
                }
                T("会用浏览器打开下载。下好以后点开它，再点 Update", 13, Modifier.padding(top = 8.dp), C.faint)
            }
        }
    }
}
