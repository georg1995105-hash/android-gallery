package io.personal.gallery

import io.personal.gallery.data.smart.GalleryAnalysisGate
import io.personal.gallery.data.smart.HeavyWork
import android.app.Application
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.memory.MemoryCache
import io.personal.gallery.data.FavoritesStore
import io.personal.gallery.data.SettingsStore
import io.personal.gallery.data.media.MediaRepository
import io.personal.gallery.data.media.ThumbnailFetcher
import io.personal.gallery.data.media.ThumbnailKeyer

class AppContainer(app: Application) {
    val settings = SettingsStore(app)
    val favorites = FavoritesStore(app)
    val media = MediaRepository(app, favorites)
    // Keep already-running incremental jobs and caches; pause their expensive
    // chunks while no main gallery Activity is visible.
    private val foregroundAnalysis = GalleryAnalysisGate(HeavyWork::begin)
    internal fun galleryStarted() = foregroundAnalysis.enter()
    internal fun galleryStopped() = foregroundAnalysis.leave()
    /** «Разобрать»: общий инкрементальный индекс, запускается после первой отрисовки галереи. */
    val analyzer by lazy { io.personal.gallery.data.cleanup.MediaAnalyzer(app) }
    /** Общий индекс поиска: готовится при открытии галереи, независимо от выбранной папки. */
    val searchIndex by lazy { io.personal.gallery.data.smart.SearchIndexer(app) }
    private val faceSession = lazy { io.personal.gallery.data.face.FaceAlbumSession(app) }
    internal val faceAlbums get() = faceSession.value
    internal fun pauseFaceAlbums() {
        if (faceSession.isInitialized()) faceSession.value.pause()
    }
}

class GalleryApp : Application(), SingletonImageLoader.Factory {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }

    // Только память: миниатюры уже кэширует Android, оригиналы читаются с устройства. Сеть не используется.
    override fun newImageLoader(context: PlatformContext): ImageLoader =
        ImageLoader.Builder(context)
            .components {
                add(io.personal.gallery.data.media.FaceCoverKeyer())
                add(io.personal.gallery.data.media.FaceCoverFetcher.Factory())
                add(ThumbnailKeyer())
                add(ThumbnailFetcher.Factory())
            }
            .memoryCache { MemoryCache.Builder().maxSizePercent(context, 0.25).build() }
            .diskCache(null)
            .build()
}
