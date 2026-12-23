package com.illusion.app.work

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import com.illusion.app.IllusionApplication
import com.illusion.app.data.image.SmbImageUri
import com.illusion.app.data.repository.LibraryRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext

/** Warms Coil's disk cache for every poster/fanart/episode-thumbnail in the library, so grids and episode lists render instantly instead of loading images one by one over SMB. */
class PosterPreloadWorker(
    context: Context,
    params: WorkerParameters,
    private val libraryRepository: LibraryRepository
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        // Only the image columns, not whole rows - see MediaItemDao.getAllImagePaths.
        val items = libraryRepository.getAllImagePaths()
        val posterLoader = SingletonImageLoader.get(applicationContext)
        val fanartLoader = (applicationContext as IllusionApplication).fanartImageLoader
        // Posters and fanarts go through separate ImageLoaders (separate disk caches, see
        // IllusionApplication) so tagging each model with which loader executes it, rather than one
        // flat distinct() list like before the cache split.
        val posterModels = items.mapNotNull { SmbImageUri.resolve(it.sourceId, it.posterPath) }
            .distinct().map { it to posterLoader }
        val fanartModels = items.mapNotNull { SmbImageUri.resolve(it.sourceId, it.fanartPath) }
            .distinct().map { it to fanartLoader }
        // Episode screenshots (episodeThumbModel) used to be missing here entirely - Coil still
        // cached them normally once actually viewed (same smb-image:// pipeline, same
        // PosterCachePolicyInterceptor as posters/fanarts), but never pre-warmed like every other
        // image in the library, so the first visit to any season's episode list always paid a live
        // SMB fetch per thumbnail - felt uncached by comparison even though it technically wasn't.
        // Shares the poster loader/cache, not fanart's - comparable small-thumbnail size, not a
        // full backdrop.
        val episodeThumbModels = items.mapNotNull { SmbImageUri.resolve(it.sourceId, it.episodeThumbPath) }
            .distinct().map { it to posterLoader }
        val work = (posterModels + fanartModels + episodeThumbModels)
            // A recovered download's own content:// copy is already a local file - nothing to warm.
            .filterNot { (model, _) -> model is String && model.startsWith("content://") }
        // This runs after every successful scan, and by the second run nearly everything is on
        // disk already. Executing a request for those anyway made Coil read and DECODE each one at
        // full resolution just to throw the bitmap away - thousands of posters and 4K backdrops
        // per scan. Only what the disk cache doesn't have is requested.
        val pending = withContext(Dispatchers.IO) { work.filterNot { (model, imageLoader) -> isOnDisk(imageLoader, model) } }
        var done = work.size - pending.size
        setProgress(workDataOf(KEY_PROCESSED to done, KEY_TOTAL to work.size))

        coroutineScope {
            pending.chunked(CONCURRENCY).forEach { chunk ->
                chunk.map { (model, imageLoader: ImageLoader) ->
                    async {
                        runCatching {
                            // The bytes reach the disk cache in the fetcher, whole and before any
                            // decoding (see SmbImageFetcher; Coil's network fetcher does the same),
                            // so the decode that follows only has to be cheap: a tiny target size
                            // lets the decoder subsample, and the result is kept out of the memory
                            // cache - nothing on screen would ever ask for a bitmap this small.
                            imageLoader.execute(
                                ImageRequest.Builder(applicationContext)
                                    .data(model)
                                    .size(PRELOAD_DECODE_SIZE_PX, PRELOAD_DECODE_SIZE_PX)
                                    .memoryCachePolicy(CachePolicy.DISABLED)
                                    .build()
                            )
                        }
                    }
                }.awaitAll()
                done += chunk.size
                setProgress(workDataOf(KEY_PROCESSED to done, KEY_TOTAL to work.size))
            }
        }

        return Result.success()
    }

    /**
     * Whether [model]'s bytes are already in [imageLoader]'s disk cache. The key is the model's own
     * string form: PosterCachePolicyInterceptor sets `data.toString()` and SmbImageFetcher falls
     * back to `uri.toString()` for `smb-image://`, and Coil's network fetcher keys an http(s)
     * poster by its URL. A wrong guess here only means the image is requested like before.
     */
    private fun isOnDisk(imageLoader: ImageLoader, model: Any): Boolean = runCatching {
        val snapshot = imageLoader.diskCache?.openSnapshot(model.toString()) ?: return@runCatching false
        snapshot.close()
        true
    }.getOrDefault(false)

    companion object {
        const val KEY_PROCESSED = "processed"
        const val KEY_TOTAL = "total"
        private const val CONCURRENCY = 6
        private const val PRELOAD_DECODE_SIZE_PX = 32
    }
}
