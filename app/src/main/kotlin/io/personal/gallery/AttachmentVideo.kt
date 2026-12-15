package io.personal.gallery

import android.net.Uri
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.ContentDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.ui.PlayerView
import io.personal.gallery.ui.theme.GalleryColors

/** No service, remote player, playlist, network data source, storage write, or persisted URI. */
@Composable
@androidx.annotation.OptIn(UnstableApi::class)
internal fun AttachmentVideo(uri: Uri) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    var player by remember(uri) { mutableStateOf<ExoPlayer?>(null) }
    var positionMs by remember(uri) { mutableLongStateOf(0L) }
    var rendered by remember(uri) { mutableStateOf(false) }
    var playing by remember(uri) { mutableStateOf(false) }
    var failed by remember(uri) { mutableStateOf(false) }

    if (failed) {
        Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
            Text(
                "Не удалось открыть файл. Он повреждён, недоступен или формат не поддерживается.",
                color = GalleryColors.PrimaryText,
                textAlign = TextAlign.Center,
                modifier = Modifier.testTag("attachment_error"),
            )
        }
        return
    }

    DisposableEffect(uri, owner) {
        var active: ExoPlayer? = null
        fun releasePlayer() {
            active?.let {
                positionMs = if (it.playbackState == Player.STATE_ENDED) 0 else it.currentPosition
                player = null
                it.release()
            }
            active = null
            playing = false
        }

        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> {
                    rendered = false
                    try {
                        // A progressive container from the granted content URI only. Do not follow playlists
                        // or let media sniffing make network requests or open a filesystem path.
                        val source = ProgressiveMediaSource.Factory { ContentDataSource(context) }
                            .createMediaSource(MediaItem.fromUri(uri))
                        val instance = ExoPlayer.Builder(context)
                            .setAudioAttributes(
                                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
                                    .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(),
                                true,
                            )
                            .setHandleAudioBecomingNoisy(true)
                            .build()
                        active = instance
                        instance.addListener(object : Player.Listener {
                            override fun onPlayerError(error: PlaybackException) { failed = true }

                            override fun onTracksChanged(tracks: Tracks) {
                                if (tracks.groups.isNotEmpty() && !tracks.isTypeSelected(C.TRACK_TYPE_VIDEO)) {
                                    failed = true
                                }
                            }

                            override fun onRenderedFirstFrame() { rendered = true }
                            override fun onIsPlayingChanged(isPlaying: Boolean) { playing = isPlaying }
                        })
                        instance.setMediaSource(source, positionMs)
                        player = instance
                        instance.prepare()
                    } catch (_: RuntimeException) {
                        failed = true
                        releasePlayer()
                    }
                }
                Lifecycle.Event.ON_PAUSE -> active?.pause()
                Lifecycle.Event.ON_STOP -> releasePlayer()
                else -> Unit
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose {
            owner.lifecycle.removeObserver(observer)
            releasePlayer()
        }
    }

    AndroidView(
        modifier = Modifier.fillMaxSize().testTag(if (rendered) "attachment_video_frame" else "attachment_video"),
        factory = {
            PlayerView(it).apply {
                setShowBuffering(PlayerView.SHOW_BUFFERING_ALWAYS)
                setShowNextButton(false)
                setShowPreviousButton(false)
            }
        },
        update = {
            it.player = player
            it.keepScreenOn = playing
        },
        onRelease = {
            it.player = null
            it.keepScreenOn = false
        },
    )
}
