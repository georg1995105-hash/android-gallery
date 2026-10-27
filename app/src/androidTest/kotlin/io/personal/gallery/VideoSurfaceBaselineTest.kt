package io.personal.gallery

import android.Manifest
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.PixelCopy
import android.view.SurfaceView
import android.view.TextureView
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.rule.GrantPermissionRule
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Базовая проверка среды: показывает ли эмулятор кадр ExoPlayer в обычном TextureView и SurfaceView
 * без редактора. Нужна, чтобы отличать дефект предпросмотра редактора от ограничения эмулятора.
 */
@RunWith(AndroidJUnit4::class)
class VideoSurfaceBaselineTest {
    @get:Rule
    val permissions: GrantPermissionRule = if (Build.VERSION.SDK_INT >= 33) {
        GrantPermissionRule.grant(Manifest.permission.READ_MEDIA_VIDEO)
    } else GrantPermissionRule.grant(Manifest.permission.READ_EXTERNAL_STORAGE)

    private fun brightness(b: Bitmap): Int {
        var sum = 0L
        for (y in 0 until b.height) for (x in 0 until b.width) {
            val c = b.getPixel(x, y)
            sum += (Color.red(c) + Color.green(c) + Color.blue(c)) / 3
        }
        return (sum / (b.width * b.height)).toInt()
    }

    @Test
    fun reportsWhetherEmulatorShowsVideoInTextureAndSurfaceView() {
        val file = File(testContext.cacheDir, "baseline.mp4")
        TestVideo.write(file)
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            var player: ExoPlayer? = null
            var texture: TextureView? = null
            var surface: SurfaceView? = null
            scenario.onActivity { a ->
                val root = FrameLayout(a)
                texture = TextureView(a)
                surface = SurfaceView(a)
                root.addView(texture, FrameLayout.LayoutParams(320, 240))
                root.addView(surface, FrameLayout.LayoutParams(320, 240).apply { topMargin = 300 })
                a.setContentView(root)
            }
            for ((name, attach) in listOf<Pair<String, (ExoPlayer) -> Unit>>(
                "TextureView" to { p -> p.setVideoTextureView(texture) },
                "SurfaceView" to { p -> p.setVideoSurfaceView(surface) },
            )) {
                scenario.onActivity { a ->
                    player?.release()
                    player = ExoPlayer.Builder(a).build().also {
                        attach(it)
                        it.setMediaItem(MediaItem.fromUri(android.net.Uri.fromFile(file)))
                        it.prepare()
                        it.play()
                    }
                }
                Thread.sleep(2_000)
                val value = if (name == "TextureView") {
                    var v = -1
                    scenario.onActivity { v = texture?.getBitmap(64, 48)?.let(::brightness) ?: -2 }
                    v
                } else {
                    val bmp = Bitmap.createBitmap(64, 48, Bitmap.Config.ARGB_8888)
                    val done = CountDownLatch(1)
                    var ok = -3
                    scenario.onActivity { _ ->
                        PixelCopy.request(surface!!, bmp, { r -> ok = r; done.countDown() }, Handler(Looper.getMainLooper()))
                    }
                    done.await(5, TimeUnit.SECONDS)
                    if (ok == PixelCopy.SUCCESS) brightness(bmp) else -10 - ok
                }
                Log.i(TAG, "$name brightness=$value")
            }
            scenario.onActivity { player?.release() }
        }
        file.delete()
    }

    private companion object {
        const val TAG = "VideoSurfaceBaseline"
    }
}
