package io.personal.gallery

import android.content.Intent
import android.graphics.Color
import android.media.AudioManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.ViewTreeObserver
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.personal.gallery.data.MediaAccess
import io.personal.gallery.data.Permissions
import io.personal.gallery.ui.GalleryRoot
import io.personal.gallery.ui.theme.GalleryTheme

class MainActivity : ComponentActivity() {
    private val container: AppContainer get() = (application as GalleryApp).container
    private var canAskPermission by mutableStateOf(true)

    private val permissionRequest = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        updateAccess()
        if (Permissions.current(this) == MediaAccess.NONE) canAskPermission = Permissions.canAskAgain(this)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        // Кнопки громкости управляют звуком медиа, а не звонком.
        volumeControlStream = AudioManager.STREAM_MUSIC
        updateAccess()
        // Keep Android's launch window until Compose has applied the first usable screen.
        // Otherwise the splash disappears into an empty graphite frame and a loading spinner.
        var contentReady = false
        val decor = window.decorView
        decor.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                if (contentReady) decor.viewTreeObserver.removeOnPreDrawListener(this)
                return contentReady
            }
        })
        // Автоматически спрашиваем только при самом первом запуске; дальше — по кнопке, без навязчивых циклов.
        if (Permissions.current(this) == MediaAccess.NONE && !container.settings.permissionAskedOnce) {
            container.settings.permissionAskedOnce = true
            permissionRequest.launch(Permissions.requestList())
        }
        setContent {
            GalleryTheme {
                GalleryRoot(
                    container = container,
                    canAskPermission = canAskPermission,
                    onRequestAccess = ::requestAccess,
                    onReady = { contentReady = true },
                )
            }
        }
    }

    override fun onStart() {
        super.onStart()
        // Разрешение могли отозвать или выдать в настройках, пока приложение было в фоне.
        updateAccess()
        container.media.startObserving()
    }

    override fun onStop() {
        container.media.stopObserving()
        super.onStop()
    }

    private fun updateAccess() {
        container.media.setAccess(Permissions.current(this))
    }

    private fun requestAccess() {
        if (canAskPermission || Permissions.current(this) == MediaAccess.PARTIAL) {
            permissionRequest.launch(Permissions.requestList())
        } else {
            startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)),
            )
        }
    }
}
