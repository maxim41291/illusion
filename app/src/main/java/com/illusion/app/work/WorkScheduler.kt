package com.illusion.app.work

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

object WorkScheduler {
    private const val ONE_TIME_SCAN_WORK_NAME = "library_scan_manual"
    const val POSTER_PRELOAD_WORK_NAME = "poster_preload"
    private fun downloadWorkName(stableId: String) = "download_$stableId"

    /** Runs a scan right away (e.g. after onboarding or adding a source) and returns its work id so the UI can observe progress. [force] bypasses the unchanged-file fast path - see LibraryScanner.scanAll's own KDoc. */
    fun enqueueOneTimeScan(context: Context, force: Boolean = false): UUID {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()

        val request = OneTimeWorkRequestBuilder<LibraryScanWorker>()
            .setConstraints(constraints)
            .setInputData(workDataOf(LibraryScanWorker.KEY_FORCE to force))
            .build()

        val workManager = WorkManager.getInstance(context)
        workManager.enqueueUniqueWork(
            ONE_TIME_SCAN_WORK_NAME,
            ExistingWorkPolicy.REPLACE,
            request
        )
        return request.id
    }

    /** Id of a still-running (or not-yet-started) manual "rescan now" work, if any - lets Splash reattach the ScanProgress screen after a cold start instead of dropping straight into the tabs while a scan the user is still expecting to watch keeps running underneath. Null once it's finished/failed/never ran. */
    suspend fun runningOneTimeScanWorkId(context: Context): UUID? {
        val infos = WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow(ONE_TIME_SCAN_WORK_NAME).first()
        return infos.firstOrNull { !it.state.isFinished }?.id
    }

    /** Live version of [runningOneTimeScanWorkId] - lets a screen like Settings reflect "a scan is already running" (and disable/relabel its own "rescan now" button) instead of showing a plain idle button that silently no-ops (REPLACE just restarts the same work) while one is already in flight underneath, with no indication anywhere that it's happening. */
    fun isOneTimeScanRunning(context: Context): Flow<Boolean> =
        WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow(ONE_TIME_SCAN_WORK_NAME)
            .map { infos -> infos.any { !it.state.isFinished } }

    /** Stops a running manual "rescan now" - WorkManager cancels the underlying coroutine (CancellationException at its next suspend point), so whatever source was mid-scan simply never gets its upsertAll() call, same end state as the app being killed mid-scan. Nothing to clean up: already-scanned sources from earlier in this same run were already persisted (see LibraryScanner's own per-source upsertAll timing). */
    fun cancelOneTimeScan(context: Context) {
        WorkManager.getInstance(context).cancelUniqueWork(ONE_TIME_SCAN_WORK_NAME)
    }

    /**
     * Warms the poster/fanart disk cache for the whole library so grids stop showing loading
     * placeholders on every visit. Deliberately NOT gated on charging (unlike this app's other
     * heavy background tasks used to be) - per feedback, a charging-only constraint could leave a
     * user who rarely charges on their exact schedule never seeing a poster load in the
     * background at all, defeating the whole point of preloading them.
     */
    fun enqueuePosterPreload(context: Context) {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()

        val request = OneTimeWorkRequestBuilder<PosterPreloadWorker>()
            .setConstraints(constraints)
            .build()

        WorkManager.getInstance(context).enqueueUniqueWork(
            POSTER_PRELOAD_WORK_NAME,
            ExistingWorkPolicy.KEEP,
            request
        )
    }

    /** Downloads [stableId] for offline playback. Re-running this on an existing download restarts it from scratch (no resume). */
    fun enqueueDownload(context: Context, stableId: String) {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()

        val request = OneTimeWorkRequestBuilder<DownloadWorker>()
            .setConstraints(constraints)
            .setInputData(workDataOf(DownloadWorker.KEY_STABLE_ID to stableId))
            .build()

        WorkManager.getInstance(context).enqueueUniqueWork(
            downloadWorkName(stableId),
            ExistingWorkPolicy.REPLACE,
            request
        )
    }

    /**
     * Puts back in the queue every download in [stableIds] that has no live work behind it. A row
     * can be left DOWNLOADING with nothing running (process killed mid-write, a work record
     * pruned, an old build's worker that ended without touching the row) - the UI then spins on
     * it forever, and the download button it would need is exactly what the spinner replaces.
     * The worker resumes from the bytes already on disk.
     */
    suspend fun resumeInterruptedDownloads(context: Context, stableIds: List<String>) {
        val workManager = WorkManager.getInstance(context)
        stableIds.forEach { stableId ->
            val alive = workManager.getWorkInfosForUniqueWorkFlow(downloadWorkName(stableId)).first()
                .any { !it.state.isFinished }
            if (!alive) {
                android.util.Log.i("WorkScheduler", "resuming interrupted download $stableId")
                enqueueDownload(context, stableId)
            }
        }
    }

    fun cancelDownload(context: Context, stableId: String) {
        WorkManager.getInstance(context).cancelUniqueWork(downloadWorkName(stableId))
    }

    /**
     * Copies a picked local video to [destinationPath] on SMB source [sourceId] - the developer-only
     * "add media" scraper's one background step. Returns the work id so the UI can observe progress.
     *
     * The file name and total size also ride along as tags, so a screen opened after the app itself
     * was killed mid-upload can show what is being uploaded before the worker's first progress
     * report arrives - see [addMediaUploadWorkInfo] and AddMediaViewModel.onUploadWorkInfo.
     */
    fun enqueueUpload(context: Context, sourceId: Long, videoUri: String, destinationPath: String, totalBytes: Long): UUID {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()

        val request = OneTimeWorkRequestBuilder<UploadWorker>()
            .setConstraints(constraints)
            .addTag(UPLOAD_NAME_TAG_PREFIX + destinationPath.substringAfterLast('\\'))
            .addTag(UPLOAD_TOTAL_TAG_PREFIX + totalBytes)
            .setInputData(
                workDataOf(
                    UploadWorker.KEY_SOURCE_ID to sourceId,
                    UploadWorker.KEY_VIDEO_URI to videoUri,
                    UploadWorker.KEY_DESTINATION_PATH to destinationPath,
                    UploadWorker.KEY_TOTAL_BYTES to totalBytes
                )
            )
            .build()

        WorkManager.getInstance(context).enqueueUniqueWork(
            ADD_MEDIA_UPLOAD_WORK_NAME,
            ExistingWorkPolicy.REPLACE,
            request
        )
        return request.id
    }

    /**
     * The upload's current state, whether or not this process is the one that enqueued it: keyed on
     * the unique work name rather than a work id, so it survives the app being killed and restarted
     * mid-upload (WorkManager keeps running/restarts the worker itself, and UploadWorker resumes
     * from the bytes already on the NAS after verifying them).
     */
    fun addMediaUploadWorkInfo(context: Context): Flow<androidx.work.WorkInfo?> =
        WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow(ADD_MEDIA_UPLOAD_WORK_NAME)
            .map { infos -> infos.firstOrNull { !it.state.isFinished } ?: infos.lastOrNull() }

    fun cancelUpload(context: Context) {
        WorkManager.getInstance(context).cancelUniqueWork(ADD_MEDIA_UPLOAD_WORK_NAME)
    }

    /** Uploaded file name / total size, carried as work tags - see [enqueueUpload]. */
    const val UPLOAD_NAME_TAG_PREFIX = "upload_name:"
    const val UPLOAD_TOTAL_TAG_PREFIX = "upload_total:"

    private const val ADD_MEDIA_UPLOAD_WORK_NAME = "add_media_upload"
    private const val UPDATE_DOWNLOAD_WORK_NAME = "update_download"

    /** Downloads a GitHub release .apk that UpdateChecker already confirmed is newer than the running build. Progress/result observed via [updateDownloadWorkInfo]. */
    fun enqueueUpdateDownload(context: Context, apkUrl: String, versionCode: Int) {
        val request = OneTimeWorkRequestBuilder<UpdateDownloadWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setInputData(
                workDataOf(
                    UpdateDownloadWorker.KEY_URL to apkUrl,
                    UpdateDownloadWorker.KEY_VERSION_CODE to versionCode
                )
            )
            .build()

        WorkManager.getInstance(context).enqueueUniqueWork(
            UPDATE_DOWNLOAD_WORK_NAME,
            ExistingWorkPolicy.REPLACE,
            request
        )
    }

    fun updateDownloadWorkInfo(context: Context): Flow<androidx.work.WorkInfo?> =
        WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow(UPDATE_DOWNLOAD_WORK_NAME)
            .map { infos -> infos.firstOrNull() }

    /** Lets the user bail out of a stuck/too-slow update download instead of staring at a progress dialog with no way out - see the Cancel button in DownloadProgressDialog. */
    fun cancelUpdateDownload(context: Context) {
        WorkManager.getInstance(context).cancelUniqueWork(UPDATE_DOWNLOAD_WORK_NAME)
    }

    /**
     * Audio search over a whole series for its intros ([credits] = false) or its credits (true) -
     * see IntroDetectWorker. One unique work per series and kind: a second tap doesn't start a
     * second run, and the two kinds don't replace each other.
     */
    fun enqueueSeriesMarkerDetect(context: Context, seriesStableId: String, credits: Boolean) {
        val request = OneTimeWorkRequestBuilder<IntroDetectWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setInputData(
                workDataOf(
                    IntroDetectWorker.KEY_SERIES_ID to seriesStableId,
                    IntroDetectWorker.KEY_CREDITS to credits
                )
            )
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            seriesMarkerWorkName(seriesStableId, credits),
            ExistingWorkPolicy.KEEP,
            request
        )
    }

    /**
     * Starts the unattended intro search over AutoIntroQueue. Appended rather than kept: a run
     * that is just finishing may miss entries added a moment ago, and the appended one picks them
     * up (or finds the queue empty and ends at once).
     */
    fun enqueueAutoIntroDetect(context: Context) {
        val request = OneTimeWorkRequestBuilder<IntroDetectWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setInputData(workDataOf(IntroDetectWorker.KEY_AUTO_QUEUE to true))
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            "auto_intro_detect",
            ExistingWorkPolicy.APPEND_OR_REPLACE,
            request
        )
    }

    /**
     * The film half of the search that follows a scan: credits and post-credits scenes of the
     * films in AutoPostCreditsQueue. Appended to the SAME unique work as the intro search on
     * purpose - both use the hardware video decoder (the intro one for its picture fallback), so
     * they run one after the other instead of competing for it.
     */
    /** Starts the search over everything waiting in the two queues - seasons first, then films. */
    fun enqueuePendingMarkerSearch(context: Context) {
        enqueueAutoIntroDetect(context)
        enqueueAutoPostCreditsDetect(context)
    }

    /** The queued search's work, for showing that it's running - see PendingMarkerSearchCard. */
    fun pendingMarkerSearchWorkInfo(context: Context) =
        WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow("auto_intro_detect")

    fun enqueueAutoPostCreditsDetect(context: Context) {
        val request = OneTimeWorkRequestBuilder<PostCreditsDetectWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(androidx.work.BackoffPolicy.LINEAR, 10, java.util.concurrent.TimeUnit.SECONDS)
            .setInputData(workDataOf(PostCreditsDetectWorker.KEY_AUTO_QUEUE to true))
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            "auto_intro_detect",
            ExistingWorkPolicy.APPEND_OR_REPLACE,
            request
        )
    }

    fun seriesMarkerDetectWorkInfo(context: Context, seriesStableId: String, credits: Boolean): Flow<androidx.work.WorkInfo?> =
        WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow(seriesMarkerWorkName(seriesStableId, credits))
            .map { infos -> infos.firstOrNull { !it.state.isFinished } ?: infos.lastOrNull() }

    fun cancelSeriesMarkerDetect(context: Context, seriesStableId: String, credits: Boolean) {
        WorkManager.getInstance(context).cancelUniqueWork(seriesMarkerWorkName(seriesStableId, credits))
    }

    private fun seriesMarkerWorkName(seriesStableId: String, credits: Boolean) =
        (if (credits) "credits_detect_" else "intro_detect_") + seriesStableId

    /**
     * Picture-based credits/scene search for one film - see PostCreditsDetectWorker. It can't run
     * while something is playing, so the worker asks to be retried until playback is over (linear
     * backoff, 10 s steps). One unique work per title.
     */
    fun enqueuePostCreditsDetect(context: Context, stableId: String) {
        val request = OneTimeWorkRequestBuilder<PostCreditsDetectWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(androidx.work.BackoffPolicy.LINEAR, 10, java.util.concurrent.TimeUnit.SECONDS)
            .setInputData(workDataOf(PostCreditsDetectWorker.KEY_STABLE_ID to stableId))
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            "post_credits_detect_$stableId",
            ExistingWorkPolicy.KEEP,
            request
        )
    }

    fun postCreditsDetectWorkInfo(context: Context, stableId: String): Flow<androidx.work.WorkInfo?> =
        WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow("post_credits_detect_$stableId")
            .map { infos -> infos.firstOrNull { !it.state.isFinished } ?: infos.lastOrNull() }

    private const val UPDATE_CHECK_WORK_NAME = "update_check_periodic"

    /** Schedules [UpdateCheckWorker] once a day. KEEP leaves an existing schedule alone, so calling this on every app start is safe. */
    fun schedulePeriodicUpdateCheck(context: Context) {
        val request = PeriodicWorkRequestBuilder<UpdateCheckWorker>(24, TimeUnit.HOURS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            UPDATE_CHECK_WORK_NAME,
            ExistingPeriodicWorkPolicy.KEEP,
            request
        )
    }
}
