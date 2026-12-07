package com.illusion.app.data.intro

import android.util.Log
import com.illusion.app.data.local.entity.MediaItemEntity
import com.illusion.app.data.repository.SmbSourceRepository
import com.illusion.app.data.scan.SmbMediaDataSource
import com.illusion.app.data.smb.SmbClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Fingerprints episodes' opening and closing minutes so the worker can find title sequences and
 * credits by comparing what neighbouring episodes sound like - the automatic counterpart to the
 * player's manual "отметить конец заставки".
 *
 * Only the opening [ANALYSIS_WINDOW_MS] of each episode is looked at: that's where intros live, and
 * it bounds the SMB traffic (MediaExtractor pulls the container's video bytes past the audio it
 * actually wants, so the whole window is read off the share either way - minutes of transfer per
 * episode, which is why this is a background job with a progress UI and not something that runs
 * behind the user's back).
 */
class IntroDetector(
    private val sourceRepository: SmbSourceRepository,
    private val smbClient: SmbClient
) {

    /**
     * Fingerprint of the first [ANALYSIS_WINDOW_MS] of [item] - the intro search's raw material.
     * The caller fingerprints every episode of a season and matches neighbours pairwise, each
     * episode getting the intro's position in ITS OWN timeline: a show with a cold open (Rick and
     * Morty is the one that exposed this) starts its theme at a different second every episode, so
     * one range found in the first episode and copied to the season was wrong for all the others.
     * Null when the audio can't be read or decoded.
     */
    suspend fun headFingerprintOf(item: MediaItemEntity, isCancelled: () -> Boolean = { false }): Fingerprint? =
        withContext(Dispatchers.IO) {
            if (item.sizeBytes <= 0) return@withContext null
            val info = sourceRepository.connectionInfoById(item.sourceId) ?: return@withContext null
            // A server that doesn't answer or a file that's gone since the scan is "no fingerprint",
            // not an exception out of the worker: thrown from the unattended run, it failed the work,
            // which cancelled the film search appended behind it and left the season at the head of
            // the queue to do the same next time.
            runCatching {
                smbClient.connect(info).use { connection ->
                    val randomAccessFile = connection.openRandomAccessFile(item.filePath)
                    val samples = decodeMonoPcm(SmbMediaDataSource(randomAccessFile, item.sizeBytes), ANALYSIS_WINDOW_MS, isCancelled)
                        ?: return@use null
                    fingerprint(samples).takeIf { it.size > 0 }
                }
            }.onFailure { Log.w(TAG, "fingerprint failed for ${item.filePath}", it) }.getOrNull()
        }

    /**
     * Fingerprint of the last [ANALYSIS_WINDOW_MS] of [item] - the credits search's raw material.
     * Unlike intros, credits don't sit at the same position in every episode (episodes differ in
     * length), so the caller fingerprints every episode's tail and matches neighbours pairwise;
     * see `IntroDetectWorker.detectSeasonCredits`.
     */
    suspend fun tailFingerprintOf(item: MediaItemEntity, isCancelled: () -> Boolean = { false }): TailFingerprint? =
        withContext(Dispatchers.IO) {
            if (item.sizeBytes <= 0) return@withContext null
            val info = sourceRepository.connectionInfoById(item.sourceId) ?: return@withContext null
            runCatching {
                smbClient.connect(info).use { connection ->
                    val randomAccessFile = connection.openRandomAccessFile(item.filePath)
                    val decoded = decodeMonoPcmTail(SmbMediaDataSource(randomAccessFile, item.sizeBytes), ANALYSIS_WINDOW_MS, isCancelled)
                        ?: return@use null
                    val print = fingerprint(decoded.samples)
                    if (print.size > 0) TailFingerprint(print, decoded.startMs) else null
                }
            }.onFailure { Log.w(TAG, "tail fingerprint failed for ${item.filePath}", it) }.getOrNull()
        }

    companion object {
        private const val TAG = "IntroDetector"
        /** Five minutes covers a cold open plus the theme on effectively every show. */
        const val ANALYSIS_WINDOW_MS = 5 * 60 * 1000L
    }
}

/** An episode's closing minutes as a fingerprint, plus where in the file that stretch starts. */
class TailFingerprint(val fingerprint: Fingerprint, val startMs: Long)
