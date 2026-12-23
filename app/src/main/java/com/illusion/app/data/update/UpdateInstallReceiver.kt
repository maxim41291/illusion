package com.illusion.app.data.update

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow

/** Outcome of a [UpdateInstaller.installWithSession] session, as far as the app can observe it. */
sealed interface InstallOutcome {
    /** The OS decided this install needs confirmation after all - [intent] opens its own dialog. */
    data class NeedsUserAction(val intent: Intent) : InstallOutcome

    /** Session failed; [status] is PackageInstaller's STATUS_*, [message] the OS's own reason. */
    data class Failed(val status: Int, val message: String?) : InstallOutcome {
        /** Stock Android's wording for "the user pressed Cancel on the confirmation". */
        val cancelledByUser: Boolean
            get() = status == PackageInstaller.STATUS_FAILURE_ABORTED && message?.contains("User rejected", ignoreCase = true) == true
    }
}

/**
 * Receives the result of the install session started by [UpdateInstaller.installWithSession].
 *
 * Success is deliberately not reported: a successful self-update replaces this very process, so
 * nothing would be left to observe it. Only the two cases the app can still act on are forwarded -
 * "the OS wants the user to confirm" and an outright failure. Every status is also written to
 * logcat right here: the reason for the very first refusal on HyperOS was never recorded
 * anywhere, and that left the question "why does it refuse" unanswerable later.
 */
class UpdateInstallReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
        android.util.Log.i(
            "UpdateInstaller",
            "session status=$status legacy=${intent.getIntExtra("android.content.pm.extra.LEGACY_STATUS", 0)} message=$message"
        )
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirmation = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT)
                if (confirmation != null) {
                    confirmation.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    // Started straight from here rather than handed to the UI: a receiver can
                    // legitimately run while no Activity of this app is on screen (the install is
                    // committed in the background), and the confirmation dialog is exactly what the
                    // user is waiting for at that moment.
                    runCatching { context.startActivity(confirmation) }
                        .onFailure { UpdateInstaller.report(InstallOutcome.NeedsUserAction(confirmation)) }
                }
            }
            PackageInstaller.STATUS_SUCCESS -> Unit
            else -> UpdateInstaller.report(InstallOutcome.Failed(status, message))
        }
    }
}

/** Tiny shim so the deprecated non-typed getParcelableExtra isn't called on API 33+. */
private object IntentCompat {
    fun getParcelableExtra(intent: Intent, name: String): Intent? =
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(name, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(name)
        }
}

/** Install outcomes, published by [UpdateInstallReceiver] and collected by the update UI. */
internal val installOutcomes = MutableSharedFlow<InstallOutcome>(extraBufferCapacity = 4)

val installOutcomeFlow: SharedFlow<InstallOutcome> get() = installOutcomes
