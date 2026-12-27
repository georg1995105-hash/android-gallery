package io.personal.gallery.ui.viewer

import android.view.SurfaceView
import androidx.compose.foundation.background
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.derivedStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.text.Cue
import androidx.media3.common.text.CueGroup
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.ui.SubtitleView
import coil3.compose.AsyncImage
import io.personal.gallery.core.MediaItem
import io.personal.gallery.core.RuFormats
import io.personal.gallery.data.media.MediaStoreSource
import io.personal.gallery.data.media.ThumbRequest
import io.personal.gallery.ui.theme.GalleryColors
import kotlinx.coroutines.delay
import androidx.media3.common.MediaItem as ExoMediaItem

/**
 * Видео: плеер создаётся только для текущей страницы и освобождается при уходе с неё
 * (декодер тяжёлых 4K-роликов не держится). Пауза при уходе приложения в фон.
 * Двойной тап: слева −10 с, справа +10 с, в центре — пауза/старт.
 */
@Composable
fun VideoPage(
    item: MediaItem,
    isCurrent: Boolean,
    controlsVisible: Boolean,
    onToggleControls: () -> Unit,
    onInteraction: () -> Unit,
    onHoldControls: (Boolean) -> Unit,
    onPlayer: (Player?) -> Unit,
    startPositionMs: Long = 0L,
    onSavePosition: (Long) -> Unit = {},
    onDismissProgress: (Float) -> Unit = {},
    onDismiss: () -> Unit = {},
    dismissEnabled: Boolean = false,
) {
    val uri = remember(item.id) { MediaStoreSource.uriOf(item) }
    if (!isCurrent) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            AsyncImage(
                model = remember(item.id) { ThumbRequest(uri, item.dateModifiedSec, 640) },
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize(),
            )
            PlayCircle(playing = false, onClick = {})
        }
        return
    }

    val context = LocalContext.current
    val player = remember(item.id) {
        ExoPlayer.Builder(context)
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(),
                true,
            )
            .setHandleAudioBecomingNoisy(true)
            .setSeekBackIncrementMs(10_000)
            .setSeekForwardIncrementMs(10_000)
            .build()
            .apply {
                repeatMode = Player.REPEAT_MODE_ONE
                setMediaItem(ExoMediaItem.fromUri(uri), startPositionMs)
                playWhenReady = true
                prepare()
            }
    }
    val currentOnPlayer by rememberUpdatedState(onPlayer)
    val currentOnSavePosition by rememberUpdatedState(onSavePosition)
    val initialRatio = if (item.displayWidth > 0 && item.displayHeight > 0) {
        item.displayWidth.toFloat() / item.displayHeight
    } else 16f / 9f
    var isPlaying by remember { mutableStateOf(false) }
    var durationMs by remember { mutableLongStateOf(item.durationMs.coerceAtLeast(0)) }
    var ratio by remember { mutableFloatStateOf(initialRatio) }
    var error by remember { mutableStateOf<String?>(null) }
    var cues by remember { mutableStateOf<List<Cue>>(emptyList()) }
    var seekFlash by remember { mutableStateOf<String?>(null) }

    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
            }

            override fun onPlaybackStateChanged(state: Int) {
                val d = player.duration
                if (d != C.TIME_UNSET && d > 0) durationMs = d
            }

            override fun onVideoSizeChanged(size: VideoSize) {
                if (size.width > 0 && size.height > 0) ratio = size.width * size.pixelWidthHeightRatio / size.height
            }

            override fun onPlayerError(e: PlaybackException) {
                error = when (e.errorCode) {
                    PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
                    PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
                    PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
                    PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
                    -> "Устройство не поддерживает кодек или параметры этого видео."
                    PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
                    PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
                    -> "Формат файла не поддерживается или файл повреждён."
                    else -> "Не удалось воспроизвести видео (${e.errorCodeName})."
                }
            }

            override fun onCues(cueGroup: CueGroup) {
                cues = cueGroup.cues
            }
        }
        player.addListener(listener)
        currentOnPlayer(player)
        onDispose {
            player.removeListener(listener)
            currentOnPlayer(null)
            // Позиция запоминается на время просмотра: при возврате к ролику воспроизведение продолжится с неё.
            val ended = player.playbackState == Player.STATE_ENDED
            currentOnSavePosition(if (ended) 0L else player.currentPosition)
            player.release()
        }
    }

    LaunchedEffect(seekFlash) {
        if (seekFlash != null) {
            delay(700)
            seekFlash = null
        }
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, player) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) player.pause() }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val view = LocalView.current
    DisposableEffect(isPlaying) {
        view.keepScreenOn = isPlaying
        onDispose { view.keepScreenOn = false }
    }

    fun togglePlay() {
        if (player.isPlaying) {
            player.pause()
        } else {
            if (player.playbackState == Player.STATE_ENDED) player.seekTo(0)
            player.play()
        }
    }

    Box(Modifier.fillMaxSize().testTag("video_${item.id}"), contentAlignment = Alignment.Center) {
        ViewerDismissFrame(
            itemId = item.id,
            enabled = dismissEnabled,
            onProgress = onDismissProgress,
            onCommit = { player.pause() },
            onDismiss = onDismiss,
            modifier = Modifier.pointerInput(player) {
                detectTapGestures(
                    onTap = { onToggleControls() },
                    onDoubleTap = { offset ->
                        when {
                            offset.x < size.width / 3f -> {
                                player.seekBack()
                                seekFlash = "−10 с"
                            }
                            offset.x > size.width * 2f / 3f -> {
                                player.seekForward()
                                seekFlash = "+10 с"
                            }
                            else -> togglePlay()
                        }
                        onInteraction()
                    },
                )
            },
        ) {
        Box(Modifier.aspectRatio(ratio)) {
            key(player) {
                AndroidView(
                    factory = { ctx -> SurfaceView(ctx).also { player.setVideoSurfaceView(it) } },
                    modifier = Modifier.fillMaxSize(),
                )
            }
            AndroidView(
                factory = { ctx -> SubtitleView(ctx) },
                update = { it.setCues(cues) },
                modifier = Modifier.fillMaxSize(),
            )
        }

        error?.let {
            Text(
                it,
                color = GalleryColors.PrimaryText,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .padding(32.dp)
                    .background(GalleryColors.SurfaceElevated, RoundedCornerShape(12.dp))
                    .padding(16.dp),
            )
        }

        seekFlash?.let {
            Text(
                it,
                color = Color.White,
                fontSize = 18.sp,
                modifier = Modifier.background(Color(0x99000000), RoundedCornerShape(20.dp)).padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }

        } // Seek and playback controls are siblings, outside the dismiss input frame.
        if (controlsVisible && error == null) {
            if (seekFlash == null) PlayCircle(playing = isPlaying, onClick = {
                togglePlay()
                onInteraction()
            })
            Column(
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(bottom = 58.dp, start = 16.dp, end = 16.dp),
            ) {
                PlaybackSeekBar(
                    player = player,
                    durationMs = durationMs,
                    onSeek = { target, exact ->
                        player.setSeekParameters(if (exact) SeekParameters.EXACT else SeekParameters.CLOSEST_SYNC)
                        player.seekTo(target)
                        onInteraction()
                    },
                    onHold = onHoldControls,
                )
            }
        }
    }
}

/**
 * Полоса воспроизведения. Позиция читается у плеера на каждом кадре (часы плеера интерполируются),
 * поэтому прогресс движется плавно и совпадает с реальной позицией и таймером.
 * Пока палец на полосе, показывается позиция пальца, а не плеера — анимация не спорит с перемоткой.
 * Касание и протягивание поглощаются, чтобы не листать соседние файлы.
 */
@Composable
private fun PlaybackSeekBar(
    player: Player,
    durationMs: Long,
    onSeek: (Long, Boolean) -> Unit,
    onHold: (Boolean) -> Unit,
) {
    var playerPositionMs by remember(player) { mutableLongStateOf(player.currentPosition) }
    var scrubFraction by remember { mutableStateOf<Float?>(null) }
    val currentDuration by rememberUpdatedState(durationMs)
    val currentOnSeek by rememberUpdatedState(onSeek)
    val currentOnHold by rememberUpdatedState(onHold)

    // Playback follows the platform media clock, not the Compose frame clock.
    // In particular a paused/ended player must not request frames indefinitely.
    DisposableEffect(player) {
        val handler = android.os.Handler(player.applicationLooper)
        val tick = object : Runnable {
            override fun run() {
                playerPositionMs = player.currentPosition
                if (player.isPlaying) handler.postDelayed(this, 125L)
            }
        }
        fun syncProgress() {
            handler.removeCallbacks(tick)
            tick.run()
        }
        val listener = object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                if (events.contains(Player.EVENT_IS_PLAYING_CHANGED) ||
                    events.contains(Player.EVENT_POSITION_DISCONTINUITY) ||
                    events.contains(Player.EVENT_PLAYBACK_STATE_CHANGED) ||
                    events.contains(Player.EVENT_TIMELINE_CHANGED)
                ) syncProgress()
            }
        }
        player.addListener(listener)
        syncProgress()
        onDispose {
            handler.removeCallbacks(tick)
            player.removeListener(listener)
        }
    }
    DisposableEffect(Unit) { onDispose { currentOnHold(false) } }

    val fraction by remember {
        derivedStateOf {
            scrubFraction ?: if (currentDuration > 0) (playerPositionMs.toFloat() / currentDuration).coerceIn(0f, 1f) else 0f
        }
    }
    val shownText by remember {
        derivedStateOf {
            val ms = scrubFraction?.let { (it * currentDuration).toLong() } ?: playerPositionMs
            RuFormats.duration(ms)
        }
    }
    val dragging = scrubFraction != null

    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(shownText, color = Color.White, fontSize = 13.sp)
        Canvas(
            Modifier
                .weight(1f)
                .height(48.dp)
                .padding(horizontal = 12.dp)
                .testTag("video_seek")
                .semantics {
                    progressBarRangeInfo = ProgressBarRangeInfo(fraction, 0f..1f)
                    setProgress(label = "Перемотка") { value ->
                        val target = (value.coerceIn(0f, 1f) * currentDuration).toLong()
                        currentOnSeek(target, true)
                        true
                    }
                }
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        if (currentDuration <= 0) return@awaitEachGesture
                        down.consume()
                        currentOnHold(true)
                        fun fractionAt(x: Float) = (x / size.width).coerceIn(0f, 1f)
                        var last = fractionAt(down.position.x)
                        scrubFraction = last
                        currentOnSeek((last * currentDuration).toLong(), false)
                        try {
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                if (!change.pressed) {
                                    change.consume()
                                    break
                                }
                                change.consume()
                                val f = fractionAt(change.position.x)
                                if (f != last) {
                                    last = f
                                    scrubFraction = f
                                    currentOnSeek((f * currentDuration).toLong(), false)
                                }
                            }
                        } finally {
                            // Точная позиция по отпусканию; дальше полоса снова следует за плеером без скачка назад.
                            val target = (last * currentDuration).toLong()
                            currentOnSeek(target, true)
                            playerPositionMs = target
                            scrubFraction = null
                            currentOnHold(false)
                        }
                    }
                },
        ) {
            val y = size.height / 2
            val trackH = 3.dp.toPx()
            val x = size.width * fraction
            drawLine(Color(0x55FFFFFF), Offset(0f, y), Offset(size.width, y), trackH, StrokeCap.Round)
            drawLine(GalleryColors.Accent, Offset(0f, y), Offset(x, y), trackH, StrokeCap.Round)
            drawCircle(Color.White, radius = (if (dragging) 9.dp else 7.dp).toPx(), center = Offset(x, y))
        }
        Text(RuFormats.duration(durationMs), color = Color.White, fontSize = 13.sp)
    }
}

@Composable
private fun PlayCircle(playing: Boolean, onClick: () -> Unit) {
    IconButton(
        onClick = onClick,
        modifier = Modifier
            .size(64.dp)
            .background(Color(0x99000000), CircleShape)
            .testTag("video_play_pause"),
    ) {
        Icon(
            if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow,
            contentDescription = if (playing) "Пауза" else "Воспроизвести",
            tint = Color.White,
            modifier = Modifier.size(36.dp),
        )
    }
}
