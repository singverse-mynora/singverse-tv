package com.mynora.singverse.tv

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File

internal enum class TvUpdateStage {
    IDLE, CHECKING, CURRENT, AVAILABLE, DOWNLOADING, VERIFYING, READY, WAITING_PERMISSION, FAILED,
}

internal class TvUpdateSession(context: Context, private val scope: CoroutineScope) {
    private val updater = TvUpdater(context)
    private var job: Job? = null
    private var resumed = false
    private var installerOpened = false
    private var cachedApk by mutableStateOf<File?>(null)

    var release by mutableStateOf<ShipHubUpdate?>(null)
        private set
    var stage by mutableStateOf(TvUpdateStage.IDLE)
        private set
    var status by mutableStateOf("应用启动时自动检查更新")
        private set
    var promptOpen by mutableStateOf(false)
        private set
    var downloadProgress by mutableStateOf<StateFlow<Long>>(MutableStateFlow(0L))
        private set

    val hasVerifiedPackage: Boolean get() = cachedApk != null
    val busy: Boolean
        get() = stage == TvUpdateStage.CHECKING || stage == TvUpdateStage.DOWNLOADING || stage == TvUpdateStage.VERIFYING
    val canDismiss: Boolean get() = release?.canDefer == true && stage != TvUpdateStage.VERIFYING

    fun check() {
        if (busy || stage == TvUpdateStage.WAITING_PERMISSION) return
        stage = TvUpdateStage.CHECKING
        status = "正在检查更新…"
        job = scope.launch {
            try {
                val found = updater.check()
                if (found != release) {
                    if (!installerOpened) cachedApk?.delete()
                    cachedApk = null
                    installerOpened = false
                }
                release = found
                promptOpen = found != null
                stage = when {
                    found == null -> TvUpdateStage.CURRENT
                    hasVerifiedPackage -> TvUpdateStage.READY
                    else -> TvUpdateStage.AVAILABLE
                }
                status = if (found == null) "当前已是最新版本" else "发现新版本 ${found.latestVersion}"
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                stage = TvUpdateStage.FAILED
                status = "检查更新失败，请稍后重试"
            }
        }
    }

    fun showOffer() {
        if (release != null) promptOpen = true
    }

    fun dismiss() {
        if (!canDismiss) return
        if (stage == TvUpdateStage.DOWNLOADING) {
            job?.cancel()
            stage = TvUpdateStage.AVAILABLE
            status = "已取消下载，可重新更新"
        }
        promptOpen = false
    }

    fun updateNow() {
        val update = release ?: return
        if (busy || stage == TvUpdateStage.WAITING_PERMISSION) return
        val progress = MutableStateFlow(0L)
        val existing = cachedApk
        if (existing == null) {
            downloadProgress = progress.asStateFlow()
            stage = TvUpdateStage.DOWNLOADING
            status = "正在下载安装包…"
        } else {
            stage = TvUpdateStage.VERIFYING
            status = "正在校验安装包…"
        }
        job = scope.launch {
            try {
                val file = existing ?: updater.download(update, progress).also { cachedApk = it }
                stage = TvUpdateStage.VERIFYING
                status = "正在校验安装包…"
                updater.verifyForInstall(file, update)
                stage = TvUpdateStage.READY
                status = "安装包已验证，选择「确认安装」继续"
                if (!resumed) return@launch
                if (updater.canInstall()) {
                    updater.openInstaller(file)
                    installerOpened = true
                    status = "请在 Android 系统页面确认安装"
                } else {
                    stage = TvUpdateStage.WAITING_PERMISSION
                    status = "请在系统页面允许安装，返回后将继续安装"
                    updater.openInstallPermission()
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (cachedApk?.isFile != true) cachedApk = null
                stage = TvUpdateStage.FAILED
                status = when (error) {
                    is android.content.ActivityNotFoundException -> "电视系统无法打开安装页面"
                    else -> error.message?.take(180) ?: "更新失败，请重试"
                }
            }
        }
    }

    fun resume() {
        resumed = true
        if (stage != TvUpdateStage.WAITING_PERMISSION) return
        stage = TvUpdateStage.READY
        if (updater.canInstall()) updateNow()
        else status = "尚未允许安装。选择「确认安装」可重新授权"
    }

    fun pause() {
        resumed = false
    }

    fun close() {
        job?.cancel()
        // The Android installer can still be reading its granted URI when the activity is destroyed.
        if (!installerOpened) cachedApk?.delete()
    }
}
