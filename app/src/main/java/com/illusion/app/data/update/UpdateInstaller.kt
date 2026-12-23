package com.illusion.app.data.update

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import java.io.File

/**
 * Installs a downloaded update .apk.
 *
 * Three steps, each tried only when the previous one was refused:
 *
 * 1. [installWithSession] with `silent = true` - a [PackageInstaller] session asking for no
 *    confirmation at all (Android 12+, `UPDATE_PACKAGES_WITHOUT_USER_ACTION`). Stock Android
 *    allows an app to update ITSELF this way without being its own installer of record (AOSP has
 *    a separate self-update branch) - the earlier belief here that "the previous version must
 *    have been installed by this app" was wrong. HyperOS refuses it all the same: on a Xiaomi 17
 *    (OS4.0, Android 17, 2026-12-23) the session passed Play Protect and then came back as
 *    `STATUS_FAILURE_ABORTED`, legacy -115, "INSTALL_FAILED_ABORTED: Permission denied". That
 *    refusal is remembered per firmware build (SettingsRepository.silentInstallRejected).
 * 2. The same session WITHOUT that request: the OS answers `STATUS_PENDING_USER_ACTION` and shows
 *    its short "update this app?" confirmation. This is how self-updating apps that are not
 *    stores do it, and it leaves this app recorded as its own installer.
 * 3. [installIntent] - the ACTION_VIEW hand-off to whatever app handles .apk files, i.e. the full
 *    installer screen with the firmware's scan. Last resort only.
 *
 * Neither path can skip the one-time "install unknown apps" gate ([canInstallPackages]), and
 * Play Protect / the firmware's own checks are outside app control.
 */
object UpdateInstaller {
    /** False the very first time this app tries to install an update - see [installPermissionSettingsIntent]. */
    fun canInstallPackages(context: Context): Boolean =
        context.packageManager.canRequestPackageInstalls()

    /** Deep-links straight to this app's "install unknown apps" toggle rather than the generic Settings root. */
    fun installPermissionSettingsIntent(context: Context): Intent =
        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, ("package:${context.packageName}").toUri())

    /**
     * Commits [apkFile] as a self-update session; [silent] asks the OS to skip its confirmation.
     * Returns false if the session couldn't even be created or written (no space, an OS that
     * refuses) - the caller then moves on to the next step. A true return only means the session
     * was handed to the OS: what happens next arrives on [installOutcomeFlow], or, on success, as
     * this process being replaced. Copies the whole .apk, so never call it on the main thread.
     */
    fun installWithSession(context: Context, apkFile: File, silent: Boolean): Boolean {
        val installer = context.packageManager.packageInstaller
        var sessionId = -1
        return try {
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                setAppPackageName(context.packageName)
                setSize(apkFile.length())
                setInstallReason(PackageManager.INSTALL_REASON_USER)
                if (Build.VERSION.SDK_INT >= 33) setPackageSource(PackageInstaller.PACKAGE_SOURCE_DOWNLOADED_FILE)
                if (silent && Build.VERSION.SDK_INT >= 31) {
                    setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
                }
            }
            sessionId = installer.createSession(params)
            installer.openSession(sessionId).use { session ->
                session.openWrite(WRITE_NAME, 0, apkFile.length()).use { output ->
                    apkFile.inputStream().use { input -> input.copyTo(output) }
                    session.fsync(output)
                }
                session.commit(statusReceiver(context, sessionId).intentSender)
            }
            android.util.Log.i("UpdateInstaller", "session $sessionId committed, silent=$silent")
            true
        } catch (e: Exception) {
            // A failed session leaves a staged copy of the apk behind - drop it rather than leak
            // the space until the OS gets around to it.
            if (sessionId >= 0) runCatching { installer.abandonSession(sessionId) }
            android.util.Log.w("UpdateInstaller", "install session failed, silent=$silent", e)
            false
        }
    }

    /** System-installer hand-off - the fallback path, see this object's own KDoc. */
    fun installIntent(context: Context, apkFile: File): Intent {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apkFile)
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    internal fun report(outcome: InstallOutcome) {
        installOutcomes.tryEmit(outcome)
    }

    private fun statusReceiver(context: Context, sessionId: Int): PendingIntent = PendingIntent.getBroadcast(
        context,
        sessionId,
        Intent(context, UpdateInstallReceiver::class.java).setPackage(context.packageName),
        // Mutable on purpose: the OS fills in EXTRA_STATUS/EXTRA_INTENT on this very Intent.
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
    )

    private const val WRITE_NAME = "illusion_update"
}
