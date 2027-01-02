package io.personal.gallery

import io.personal.gallery.data.smart.StartupFrameGate
import io.personal.gallery.data.smart.StartupContentPhase
import io.personal.gallery.data.smart.HeavyWork
import io.personal.gallery.ui.common.StartupFrameObserver
import kotlinx.coroutines.flow.MutableStateFlow
import android.content.Intent
import android.graphics.Color
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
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
    private val startupReady = MutableStateFlow(false)
    private val startupGate = StartupFrameGate({ startupReady.value = it }, HeavyWork::begin)
    private var startupObserver: StartupFrameObserver? = null
    private var armedStartupGeneration: Long? = null

    private val permissionRequest = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        // A paused permission sheet returns through onResume. A result delivered while
        // already resumed must refresh the visible rows even if the grant enum is unchanged.
        if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) updateAccess()
        if (Permissions.current(this) != MediaAccess.FULL) canAskPermission = Permissions.canAskAgain(this)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        // Android 12+ hands the splash view to this Activity after its content is ready.
        // Remove it immediately instead of running the default splash exit reveal.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            splashScreen.setOnExitAnimationListener { splashView -> splashView.remove() }
        }
        // Keep the gallery's own opening transition still; the launcher manages its task animation.
        if (Build.VERSION.SDK_INT >= 34) {
            overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
        // Кнопки громкости управляют звуком медиа, а не звонком.
        volumeControlStream = AudioManager.STREAM_MUSIC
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
                    startupReady = startupReady,
                    onStartupContentApplied = ::onStartupContentApplied,
                )
            }
        }
    }

    override fun onStart() {
        super.onStart()
        container.media.startObserving()
    }

    override fun onResume() {
        // Acquire before lifecycle RESUMED observers can dispatch optional work.
        startupObserver?.close()
        startupObserver = null
        armedStartupGeneration = null
        startupGate.begin()
        // Grants can change between onStart and onResume, even without a media edit.
        updateAccess()
        super.onResume()
        // GalleryRoot will arm the observer only after its content (not
        // merely the initial loading frame) has actually been applied.
    }

    private fun onStartupContentApplied(phase: StartupContentPhase) {
        val generation = startupGate.contentApplied(phase)
        if (generation != armedStartupGeneration) {
            startupObserver?.close()
            startupObserver = null
            armedStartupGeneration = null
        }
        if (generation != null && startupObserver == null) {
            armedStartupGeneration = generation
            startupObserver = StartupFrameObserver(window.decorView) {
                if (startupGate.submitted(generation)) {
                    startupObserver = null
                    armedStartupGeneration = null
                }
            }.also { it.start() }
        }
    }

    override fun onPause() {
        closeStartupObserver()
        super.onPause()
    }

    override fun onDestroy() {
        closeStartupObserver()
        super.onDestroy()
    }

    private fun closeStartupObserver() {
        startupObserver?.close()
        startupObserver = null
        armedStartupGeneration = null
        startupGate.cancel()
    }

    override fun onStop() {
        container.media.stopObserving()
        super.onStop()
    }

    private fun updateAccess() {
        container.media.setAccess(Permissions.current(this))
    }

    private fun requestAccess() {
        if (canAskPermission || Permissions.current(this).canReselect) {
            permissionRequest.launch(Permissions.requestList())
        } else {
            startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)),
            )
        }
    }
}
