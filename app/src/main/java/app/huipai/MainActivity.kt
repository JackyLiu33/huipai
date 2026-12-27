package app.huipai

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.huipai.ui.App
import app.huipai.ui.Theme

class MainActivity : ComponentActivity() {
    private lateinit var studio: Studio

    /** 从相册“分享”过来要诊断的照片。 */
    private var shared by mutableStateOf<Uri?>(null)

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        enableEdgeToEdge(SystemBarStyle.dark(0), SystemBarStyle.dark(0))
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        studio = Studio(this)
        shared = sharedPhoto(intent)
        setContent { Theme { App(studio, shared) { shared = null } } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        shared = sharedPhoto(intent)
    }

    private fun sharedPhoto(i: Intent) = if (i.action == Intent.ACTION_SEND) i.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java) else null

    /** 取景时音量键也能拍；看实况的时候，音量键还是调音量。 */
    override fun onKeyDown(code: Int, e: KeyEvent): Boolean {
        if (!studio.watching || code != KeyEvent.KEYCODE_VOLUME_DOWN && code != KeyEvent.KEYCODE_VOLUME_UP) return super.onKeyDown(code, e)
        if (e.repeatCount == 0) studio.shoot()
        return true
    }
}
