@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.illusion.app.ui.player

import android.content.Context
import android.net.ConnectivityManager
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.LoadControl
import com.illusion.app.domain.model.PlayerBufferSize

/**
 * Picks buffer sizes based on [bufferSize]:
 * - AUTO scales with the current network's estimated downstream bandwidth: longer buffers on a
 *   weak Wi-Fi link (fewer stalls, slower start), shorter ones on a fast link (quicker start,
 *   less memory held). Estimated once when the player is created for a session - it does not
 *   react to the connection changing mid-playback.
 * - INCREASED/MAXIMUM ignore the bandwidth estimate and use a fixed, larger target buffer (min/max)
 *   - added after AUTO's own high-bandwidth-link branch still rebuffered often on a real
 *   high-bitrate 4K remux (a link can report a high bandwidth capability while the SMB transfer
 *   itself doesn't sustain it, e.g. NAS-side disk/CPU contention). `bufferForPlaybackAfterRebufferMs`
 *   deliberately stays modest even in these profiles - it's how much buffer must accumulate before
 *   resuming after a stall, and when real download throughput is only marginally above the file's
 *   bitrate, the WALL-CLOCK time to accumulate N seconds of buffer is roughly
 *   N / (downloadRate/bitrate - 1) - a thin margin turns a "bigger" threshold into a much longer
 *   real wait, not just a few extra seconds (confirmed on-device: raising this to 10s made a
 *   marginal-bandwidth 4K file's post-stall recovery feel stuck for a long time, worse than
 *   before). The min/max target is what actually reduces stall frequency; this threshold only
 *   needs to be just large enough to avoid immediately re-stalling.
 *
 * [capBufferBytes] (TV mode / economical profile / low-end device - see
 * PlayerViewModel.constrainedDevice) adds a size limit on top of the durations above. Without it
 * Media3 sizes the buffer from the selected tracks, ~144 MB for video+audio, all of it byte arrays
 * on the Java heap - on a 2 GB TV box a high-bitrate remux with a 3-5 minute target can get there.
 * With the cap, loading pauses at [CAPPED_BUFFER_BYTES] and resumes as playback drains it; a
 * high-bitrate file simply holds fewer seconds than the profile asks for. Size wins over time
 * here (prioritizeTimeOverSizeThresholds = false, Media3's own default, set explicitly because
 * the cap is meaningless without it). The phone is untouched: same builder calls as before.
 */
fun buildAdaptiveLoadControl(
    context: Context,
    bufferSize: PlayerBufferSize,
    capBufferBytes: Boolean = false
): LoadControl {
    val profile = when (bufferSize) {
        PlayerBufferSize.AUTO -> autoProfile(estimateDownstreamKbps(context))
        PlayerBufferSize.INCREASED -> BufferProfile(
            minBufferMs = 60_000,
            maxBufferMs = 180_000,
            bufferForPlaybackMs = 3_000,
            bufferForPlaybackAfterRebufferMs = 5_000
        )
        PlayerBufferSize.MAXIMUM -> BufferProfile(
            minBufferMs = 90_000,
            maxBufferMs = 300_000,
            bufferForPlaybackMs = 5_000,
            bufferForPlaybackAfterRebufferMs = 8_000
        )
    }

    return DefaultLoadControl.Builder()
        .setBufferDurationsMs(
            profile.minBufferMs,
            profile.maxBufferMs,
            profile.bufferForPlaybackMs,
            profile.bufferForPlaybackAfterRebufferMs
        )
        .apply {
            if (capBufferBytes) {
                setTargetBufferBytes(CAPPED_BUFFER_BYTES)
                setPrioritizeTimeOverSizeThresholds(false)
                // Media3 1.11 keeps a separate flag for local files (a completed download).
                setPrioritizeTimeOverSizeThresholdsForLocalPlayback(false)
            }
        }
        .build()
}

/** Buffer size limit for constrained devices - see [buildAdaptiveLoadControl]. */
private const val CAPPED_BUFFER_BYTES = 64 * 1024 * 1024

private fun autoProfile(bandwidthKbps: Int): BufferProfile = when {
    bandwidthKbps in 0..4_000 -> BufferProfile(
        minBufferMs = 30_000,
        maxBufferMs = 90_000,
        bufferForPlaybackMs = 5_000,
        bufferForPlaybackAfterRebufferMs = 8_000
    )
    bandwidthKbps > 15_000 -> BufferProfile(
        minBufferMs = 15_000,
        maxBufferMs = 30_000,
        bufferForPlaybackMs = 1_000,
        bufferForPlaybackAfterRebufferMs = 2_000
    )
    else -> BufferProfile(
        minBufferMs = DefaultLoadControl.DEFAULT_MIN_BUFFER_MS,
        maxBufferMs = DefaultLoadControl.DEFAULT_MAX_BUFFER_MS,
        bufferForPlaybackMs = DefaultLoadControl.DEFAULT_BUFFER_FOR_PLAYBACK_MS,
        bufferForPlaybackAfterRebufferMs = DefaultLoadControl.DEFAULT_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS
    )
}

/** Returns the active network's estimated downstream bandwidth in kbps, or -1 if unknown. */
private fun estimateDownstreamKbps(context: Context): Int {
    val connectivityManager =
        context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return -1
    val network = connectivityManager.activeNetwork ?: return -1
    val capabilities = connectivityManager.getNetworkCapabilities(network) ?: return -1
    return capabilities.linkDownstreamBandwidthKbps
}

private data class BufferProfile(
    val minBufferMs: Int,
    val maxBufferMs: Int,
    val bufferForPlaybackMs: Int,
    val bufferForPlaybackAfterRebufferMs: Int
)
