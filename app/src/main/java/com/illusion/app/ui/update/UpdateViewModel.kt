package com.illusion.app.ui.update

import android.content.Context
import android.content.Intent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.work.WorkInfo
import com.illusion.app.BuildConfig
import com.illusion.app.data.settings.SettingsRepository
import com.illusion.app.data.update.LocalUpdateChecker
import com.illusion.app.data.update.UpdateCheckResult
import com.illusion.app.data.update.UpdateChecker
import com.illusion.app.data.update.UpdateInfo
import com.illusion.app.data.update.UpdateInstaller
import com.illusion.app.domain.model.UpdateSource
import com.illusion.app.work.UpdateDownloadWorker
import com.illusion.app.work.WorkScheduler
import java.io.File
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

data class UpdateUiState(
    /** Non-null shows the "what's new" dialog. */
    val update: UpdateInfo? = null,
    val isDownloading: Boolean = false,
    /** 0f..1f, or null while the server hasn't reported a Content-Length yet (rare, but possible). */
    val downloadProgress: Float? = null,
    val downloadedFile: File? = null,
    /**
     * An install session is with the OS. Between "Установить" and the first thing the OS shows
     * there are several silent seconds (Play Protect checks the .apk) - without this the button
     * looked dead, got pressed again and started a second session.
     */
    val isInstalling: Boolean = false,
    val error: String? = null
)

class UpdateViewModel(
    private val appContext: Context,
    private val updateChecker: UpdateChecker,
    private val localUpdateChecker: LocalUpdateChecker,
    private val settingsRepository: SettingsRepository
) : ViewModel() {
    private val _state = MutableStateFlow(UpdateUiState())
    val state: StateFlow<UpdateUiState> = _state.asStateFlow()

    val updateCheckIntervalHours: Flow<Int> = settingsRepository.updateCheckIntervalHours
    val updateSource: Flow<UpdateSource> = settingsRepository.updateSource
    val localUpdateSourceId: Flow<Long?> = settingsRepository.localUpdateSourceId

    fun setUpdateSource(source: UpdateSource) {
        viewModelScope.launch { settingsRepository.setUpdateSource(source) }
    }

    fun setLocalUpdateSourceId(sourceId: Long) {
        viewModelScope.launch { settingsRepository.setLocalUpdateSourceId(sourceId) }
    }

    /** Set when a manual check (Settings' "Проверить обновления" button) finds nothing newer - a one-shot toast-style message, not part of [state] since it has nothing to do with the update dialog itself. */
    private val _upToDateMessage = MutableStateFlow<String?>(null)
    val upToDateMessage: StateFlow<String?> = _upToDateMessage.asStateFlow()

    /** A check the user started by hand is running - the Settings button shows it. */
    private val _isChecking = MutableStateFlow(false)
    val isChecking: StateFlow<Boolean> = _isChecking.asStateFlow()

    private val _installIntent = Channel<Intent>(Channel.BUFFERED)
    val installIntent: Flow<Intent> = _installIntent.receiveAsFlow()

    private val _permissionSettingsIntent = Channel<Intent>(Channel.BUFFERED)
    val permissionSettingsIntent: Flow<Intent> = _permissionSettingsIntent.receiveAsFlow()

    init {
        // Уведомление об обновлении живёт в шторке само по себе: оно не исчезает от того, что
        // пользователь обновился (пришла жалоба - «пришло уведомление, хотя я уже установил»).
        // Снимаем его на старте, если версия, о которой звали, уже стоит.
        viewModelScope.launch {
            val notifiedVersion = settingsRepository.lastNotifiedUpdateVersionCode.first()
            if (notifiedVersion in 1..BuildConfig.VERSION_CODE) {
                com.illusion.app.work.UpdateNotifications.cancel(appContext)
                settingsRepository.setLastNotifiedUpdateVersionCode(0)
            }
        }
        viewModelScope.launch {
            WorkScheduler.updateDownloadWorkInfo(appContext).collect { info ->
                when (info?.state) {
                    WorkInfo.State.RUNNING, WorkInfo.State.ENQUEUED -> {
                        val downloaded = info.progress.getLong(UpdateDownloadWorker.KEY_DOWNLOADED, 0L)
                        val total = info.progress.getLong(UpdateDownloadWorker.KEY_TOTAL, -1L)
                        _state.update {
                            it.copy(
                                isDownloading = true,
                                downloadProgress = if (total > 0) downloaded.toFloat() / total else null
                            )
                        }
                    }
                    WorkInfo.State.SUCCEEDED -> {
                        // WorkManager keeps a unique work's WorkInfo around indefinitely once it
                        // succeeds - REPLACE only affects a NEW enqueue, it doesn't clear the old
                        // record on its own. Without this check, every future launch (including
                        // ones running the very update that download was for) re-subscribed to
                        // that same stale SUCCEEDED result and re-showed "Обновление готово" for
                        // an install that already happened. The target versionCode is encoded
                        // right in the file name (UpdateDownloadWorker.apkDir's own naming) - only
                        // surface it if this process is still older than that.
                        val path = info.outputData.getString(UpdateDownloadWorker.KEY_FILE_PATH)
                        val file = path?.let(::File)
                        val downloadedVersionCode = file?.nameWithoutExtension?.substringAfterLast('-')?.toIntOrNull()
                        if (file != null && file.exists() && file.length() > 0L &&
                            downloadedVersionCode != null && downloadedVersionCode > BuildConfig.VERSION_CODE
                        ) {
                            _state.update { it.copy(isDownloading = false, downloadProgress = 1f, downloadedFile = file) }
                        } else {
                            file?.delete()
                            _state.update { it.copy(isDownloading = false, downloadProgress = null, downloadedFile = null) }
                        }
                    }
                    // CANCELLED deliberately shows no error - it's always the user's own
                    // cancelDownload() action (see its own KDoc), which already reset this same
                    // state directly; setting an error message here too would just race that
                    // reset and flash a confusing "не удалось скачать" right after the user
                    // chose to cancel themselves.
                    WorkInfo.State.CANCELLED -> {
                        _state.update { it.copy(isDownloading = false) }
                    }
                    WorkInfo.State.FAILED -> {
                        val reason = info.outputData.getString(UpdateDownloadWorker.KEY_ERROR)
                        val message = if (reason != null) {
                            "Не удалось скачать обновление: $reason"
                        } else {
                            "Не удалось скачать обновление"
                        }
                        _state.update { it.copy(isDownloading = false, error = message) }
                        // Same staleness problem as SUCCEEDED above, but FAILED has no versionCode
                        // to compare against to tell "still relevant" from "stale" - without this,
                        // the failed WorkInfo row just sits there forever and every future app
                        // launch re-collects this exact same FAILED state and re-shows the error
                        // dialog again, even long after the user already saw and dismissed it once
                        // (this is exactly the "error dialog every time I open the app" bug).
                        // pruneWork() removes all finished (non-running) work from WorkManager's own
                        // database, so the next launch's fresh collect has nothing stale to replay.
                        androidx.work.WorkManager.getInstance(appContext).pruneWork()
                    }
                    else -> Unit
                }
            }
        }
    }

    /**
     * [force] bypasses the configured interval/off setting and a previously-skipped versionCode -
     * used by Settings' manual check button; the automatic on-launch check (MainActivity) always
     * passes false.
     *
     * "Автопроверка обновлений: Отключена" ([SettingsRepository.updateCheckIntervalHours] == 0)
     * used to mean this whole function returned immediately on every automatic call - which also
     * silently defeated `[MANDATORY]` releases (see UpdateInfo.mandatory's own KDoc) for anyone
     * with it off, since a mandatory release can only reach the user if a check actually runs.
     * The network call itself still always happens now (throttled to at most once per
     * [MANDATORY_FALLBACK_CHECK_INTERVAL_HOURS] even when disabled, so "disabled" doesn't turn
     * into "checks on every single launch") - "disabled" now only means the RESULT is discarded
     * unless the release it finds is actually mandatory.
     */
    fun checkForUpdate(force: Boolean = false) {
        if (force && _isChecking.value) return
        viewModelScope.launch {
            if (!force) { runUpdateCheck(force); return@launch }
            _isChecking.value = true
            val startedAt = System.currentTimeMillis()
            try {
                // The answer is held back until the "searching" state has been on screen long
                // enough to be seen - a fast reply made the button just blink.
                runUpdateCheck(force) { kotlinx.coroutines.delay((MIN_CHECK_VISIBLE_MS - (System.currentTimeMillis() - startedAt)).coerceAtLeast(0)) }
            } finally {
                _isChecking.value = false
            }
        }
    }

    private suspend fun runUpdateCheck(force: Boolean, beforeResult: suspend () -> Unit = {}) {
        kotlinx.coroutines.coroutineScope {
            val intervalHours = settingsRepository.updateCheckIntervalHours.first()
            val autoCheckDisabled = intervalHours <= 0
            if (!force) {
                // Сеть опрашивается не реже раза в сутки при любой периодичности - иначе
                // обязательный релиз ждал бы выбранного интервала (при «раз в месяц» - месяц).
                // Сама периодичность решает, когда показывать ОБЫЧНОЕ обновление, см. ниже.
                val pollIntervalHours = if (autoCheckDisabled) {
                    MANDATORY_FALLBACK_CHECK_INTERVAL_HOURS
                } else {
                    minOf(intervalHours, MANDATORY_FALLBACK_CHECK_INTERVAL_HOURS)
                }
                val lastCheckedAt = settingsRepository.lastUpdateCheckAtMs.first()
                if (System.currentTimeMillis() - lastCheckedAt < pollIntervalHours * 60 * 60 * 1000L) return@coroutineScope
            }
            settingsRepository.setLastUpdateCheckAtMs(System.currentTimeMillis())
            val source = settingsRepository.updateSource.first()
            val result = if (source == UpdateSource.LOCAL) {
                val sourceId = settingsRepository.localUpdateSourceId.first()
                if (sourceId == null) {
                    if (force) _upToDateMessage.value = "Не выбран источник для локальных обновлений"
                    return@coroutineScope
                }
                localUpdateChecker.checkForUpdate(sourceId, BuildConfig.VERSION_CODE)
            } else {
                updateChecker.checkForUpdate(BuildConfig.VERSION_CODE)
            }
            beforeResult()
            when (result) {
                is UpdateCheckResult.Failed -> {
                    if (force) {
                        _upToDateMessage.value = if (source == UpdateSource.LOCAL) {
                            "Не удалось проверить обновления: ${result.message}"
                        } else {
                            "Не удалось проверить обновления — нет подключения к интернету"
                        }
                    }
                }
                is UpdateCheckResult.UpToDate -> {
                    // Обновились - снимаем уведомление, если оно ещё висит в шторке.
                    com.illusion.app.work.UpdateNotifications.cancel(appContext)
                    if (force) {
                        _upToDateMessage.value = if (result.checkedVersionInfo != null) {
                            "У вас последняя версия! (${result.checkedVersionInfo})"
                        } else {
                            "У вас последняя версия!"
                        }
                    }
                }
                is UpdateCheckResult.Available -> {
                    // "Автопроверка обновлений: Отключена" only suppresses ordinary releases -
                    // same reasoning as "skip this version" below, a mandatory release must always
                    // reach the user regardless of what they'd rather not be bothered with for a
                    // routine one.
                    if (autoCheckDisabled && !force && !result.info.mandatory) return@coroutineScope
                    // Обычное обновление показываем не чаще выбранной периодичности: проверка
                    // теперь ходит в сеть чаще неё (ради обязательных релизов), и без этой
                    // проверки диалог всплывал бы каждые сутки при «раз в месяц».
                    val tooSoonForRegular = !force && !result.info.mandatory &&
                        System.currentTimeMillis() - settingsRepository.lastRegularUpdateShownAtMs.first() <
                        intervalHours * 60 * 60 * 1000L
                    if (tooSoonForRegular) return@coroutineScope
                    // A "skip this version" from before a release was (re-)marked mandatory
                    // should never be able to suppress it once it is - see UpdateInfo.mandatory's
                    // own KDoc for why a mandatory release must always reach the user.
                    val previouslySkipped = !force && !result.info.mandatory &&
                        settingsRepository.skippedUpdateVersionCode.first() == result.info.versionCode
                    if (previouslySkipped) return@coroutineScope
                    if (!result.info.mandatory) {
                        settingsRepository.setLastRegularUpdateShownAtMs(System.currentTimeMillis())
                    }
                    _state.update { it.copy(update = result.info) }
                }
            }
        }
    }

    fun setUpdateCheckIntervalHours(hours: Int) {
        viewModelScope.launch { settingsRepository.setUpdateCheckIntervalHours(hours) }
    }

    fun dismissUpToDateMessage() {
        _upToDateMessage.value = null
    }

    /** Closes the dialog for this session only - the same version will be offered again next check (app relaunch, or the next automatic interval). */
    fun dismissForNow() {
        _state.update { it.copy(update = null) }
    }

    fun skipThisVersion() {
        val versionCode = _state.value.update?.versionCode ?: return
        viewModelScope.launch { settingsRepository.setSkippedUpdateVersionCode(versionCode) }
        _state.update { it.copy(update = null) }
    }

    fun startDownload() {
        val update = _state.value.update ?: return
        // A previous attempt may have already downloaded this exact version - e.g. install()
        // failed silently (no package installer / no "install unknown apps" screen at all on some
        // Android TV boxes) and the user, seeing nothing happen, backed out and re-triggered the
        // whole flow from Settings. Re-downloading over what can be a slow home-network link for
        // no reason (WorkScheduler.enqueueUpdateDownload's REPLACE policy would otherwise always
        // restart from scratch) is exactly the "скачивалось заново" symptom reported on-device -
        // skip straight to the install-ready state if the file is already sitting there intact.
        // The worker only ever renames a fully-copied .part file into this name, so its mere
        // existence is now a real "ready to install" (it used to be written in place, where a
        // truncated file looked finished).
        val existing = UpdateDownloadWorker.apkFile(appContext, update.versionCode)
        if (existing.exists() && existing.length() > 0L) {
            _state.update { it.copy(isDownloading = false, downloadProgress = 1f, downloadedFile = existing, error = null) }
            return
        }
        WorkScheduler.enqueueUpdateDownload(appContext, update.apkDownloadUrl, update.versionCode)
        _state.update { it.copy(isDownloading = true, downloadProgress = 0f, error = null) }
    }

    /** Bails out of a stuck/too-slow download - see DownloadProgressDialog's own Cancel button. Resets state directly rather than waiting for the WorkInfo observer's own CANCELLED branch to catch up, so the user lands straight back on the "what's new" offer instead of a transient "не удалось скачать" error. */
    fun cancelDownload() {
        WorkScheduler.cancelUpdateDownload(appContext)
        _state.update { it.copy(isDownloading = false, downloadProgress = null, error = null) }
    }

    /** Was set but never actually shown anywhere - a failed download (e.g. the readTimeout that used to trip on a stalled-but-alive connection) silently fell through straight back to the "what's new" offer with zero explanation, which on-device read as "1%, hangs, then the update dialog just pops up again" on repeat with no visible error at all. */
    fun dismissError() {
        _state.update { it.copy(error = null) }
    }

    /** Which step of UpdateInstaller's ladder the session now in flight belongs to. */
    private var silentAttemptInFlight = false
    private var installWatchdog: kotlinx.coroutines.Job? = null

    /**
     * Installs the downloaded update by UpdateInstaller's ladder: a session with no confirmation,
     * then a session with the OS's own short confirmation, then the system installer. The first
     * time an update is installed at all, this instead redirects to the one-time "install unknown
     * apps" toggle, which no path can skip.
     */
    fun install() {
        val file = _state.value.downloadedFile ?: return
        if (_state.value.isInstalling) return
        viewModelScope.launch {
            if (!UpdateInstaller.canInstallPackages(appContext)) {
                _permissionSettingsIntent.send(UpdateInstaller.installPermissionSettingsIntent(appContext))
                return@launch
            }
            // Прошивка уже отказывала в установке без подтверждения - сразу просим с подтверждением.
            val silent = !settingsRepository.silentInstallRejected.first()
            startSession(file, silent)
        }
    }

    private suspend fun startSession(file: java.io.File, silent: Boolean) {
        silentAttemptInFlight = silent
        _state.update { it.copy(isInstalling = true) }
        val committed = withContext(Dispatchers.IO) { UpdateInstaller.installWithSession(appContext, file, silent) }
        if (!committed) {
            _state.update { it.copy(isInstalling = false) }
            _installIntent.send(UpdateInstaller.installIntent(appContext, file))
            return
        }
        // Success replaces this process, a refusal arrives in onInstallFailed. What arrives as
        // neither is a confirmation the user walked away from - give the button back after a while.
        installWatchdog?.cancel()
        installWatchdog = viewModelScope.launch {
            delay(INSTALL_PENDING_TIMEOUT_MS)
            _state.update { it.copy(isInstalling = false) }
        }
    }

    /**
     * Сессия не прошла. Отказ в установке БЕЗ подтверждения - штатный ответ прошивки (HyperOS):
     * запоминаем его и повторяем той же сессией, но с подтверждением. Отказ и там - открываем
     * системный установщик. Нажатая пользователем «Отмена» - не отказ, ничего не открываем.
     */
    fun onInstallFailed(outcome: com.illusion.app.data.update.InstallOutcome.Failed) {
        val file = _state.value.downloadedFile ?: return
        installWatchdog?.cancel()
        _state.update { it.copy(isInstalling = false) }
        viewModelScope.launch {
            when {
                silentAttemptInFlight -> {
                    settingsRepository.setSilentInstallRejected()
                    startSession(file, silent = false)
                }
                outcome.cancelledByUser -> Unit
                else -> _installIntent.send(UpdateInstaller.installIntent(appContext, file))
            }
        }
    }

    companion object {
        private const val MIN_CHECK_VISIBLE_MS = 900L
        private const val INSTALL_PENDING_TIMEOUT_MS = 60_000L
        /** How often the automatic check still runs even with "Автопроверка обновлений: Отключена" - just frequently enough that a `[MANDATORY]` release doesn't sit unreachable for weeks, not so often that "disabled" stops meaning anything. */
        private const val MANDATORY_FALLBACK_CHECK_INTERVAL_HOURS = 24

        fun factory(
            context: Context,
            updateChecker: UpdateChecker,
            localUpdateChecker: LocalUpdateChecker,
            settingsRepository: SettingsRepository
        ) = viewModelFactory {
            initializer { UpdateViewModel(context.applicationContext, updateChecker, localUpdateChecker, settingsRepository) }
        }
    }
}
