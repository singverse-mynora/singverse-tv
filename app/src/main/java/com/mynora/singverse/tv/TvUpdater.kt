package com.mynora.singverse.tv

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile
import kotlin.coroutines.resumeWithException

internal class TvUpdater(private val context: Context) {
    private val baseUrl = (BuildConfig.SHIPHUB_BASE_URL.trimEnd('/') + "/").toHttpUrl()
    private val checkUrl = shipHubCheckUrl(baseUrl, Build.SUPPORTED_ABIS.toList(), BuildConfig.VERSION_NAME)

    suspend fun check(): ShipHubUpdate? =
        checkClient.newCall(Request.Builder().url(checkUrl).build()).readResponse { response, _ ->
            if (!response.isSuccessful) throw IOException("ShipHub HTTP ${response.code}")
            val source = response.body?.source() ?: throw IOException("ShipHub 返回空响应")
            if (source.request(1_000_001L)) throw IOException("ShipHub 响应过大")
            parseShipHubUpdate(source.readUtf8())
        }

    suspend fun download(update: ShipHubUpdate, downloadedBytes: MutableStateFlow<Long>): File {
        val asset = update.asset
        val url = baseUrl.resolve(asset.downloadUrl) ?: throw IOException("安装包下载地址无效")
        if ((!url.isHttps && baseUrl.isHttps) || url.username.isNotEmpty() || url.password.isNotEmpty()) {
            throw IOException("安装包下载地址不安全")
        }
        val request = Request.Builder().url(url).build()
        return downloadClient.newCall(request).readResponse(onUndelivered = { it.delete() }) { response, active ->
            if (response.code != 200) throw IOException("无法下载安装包（HTTP ${response.code}）")
            val body = response.body ?: throw IOException("安装包响应为空")
            val size = body.contentLength()
            if (size >= 0 && size != asset.sizeBytes) throw IOException("安装包大小与发布信息不一致")
            if (!active()) throw CancellationException()
            val directory = File(context.cacheDir, "updates")
            if (!directory.isDirectory && !directory.mkdirs()) throw IOException("无法创建更新缓存目录")
            // The server-supplied file name never controls a local path.
            val file = File.createTempFile("shiphub-", ".apk", directory)
            saveVerifiedUpdate(body.byteStream(), file, asset, active) { downloadedBytes.value = it }
            file
        }
    }

    suspend fun verifyForInstall(file: File, update: ShipHubUpdate) = withContext(Dispatchers.IO) {
        try {
            verifyUpdateFile(file, update.asset) { isActive }
            validateApk(file, update)
            ensureActive()
        } catch (error: Exception) {
            file.delete()
            throw error
        }
    }

    fun canInstall(): Boolean = Build.VERSION.SDK_INT < 26 || context.packageManager.canRequestPackageInstalls()

    fun openInstallPermission() {
        val uri = Uri.fromParts("package", context.packageName, null)
        context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    fun openInstaller(file: File) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.updates", file)
        context.startActivity(
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    @Suppress("DEPRECATION")
    private fun validateApk(file: File, update: ShipHubUpdate) {
        val packageManager = context.packageManager
        val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        val archive = packageManager.getPackageArchiveInfo(file.absolutePath, flags) ?: error("安装包格式无效")
        val installed = packageManager.getPackageInfo(context.packageName, flags)
        require(archive.packageName == context.packageName) { "安装包不是 SingVerse TV" }
        require(versionCode(archive) > versionCode(installed) && archive.versionName == update.latestVersion.removePrefix("v")) {
            "安装包版本与发布信息不一致或不是新版"
        }
        val signatures = signers(archive)
        require(signatures.isNotEmpty() && signatures == signers(installed)) { "安装包签名与当前应用不一致" }
        if (Build.VERSION.SDK_INT >= 24) {
            require((archive.applicationInfo?.minSdkVersion ?: Int.MAX_VALUE) <= Build.VERSION.SDK_INT) {
                "安装包不支持当前电视系统"
            }
        }
        val abis = ZipFile(file).use { zip ->
            zip.entries().asSequence().map { it.name }
                .filter { it.startsWith("lib/") && it.endsWith(".so") }
                .map { it.substringAfter('/').substringBefore('/') }.toSet()
        }
        require(abis.isEmpty() || Build.SUPPORTED_ABIS.any { it in abis }) { "安装包不支持当前电视处理器架构" }
    }

    @Suppress("DEPRECATION")
    private fun versionCode(info: PackageInfo): Long =
        if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()

    @Suppress("DEPRECATION")
    private fun signers(info: PackageInfo): Set<Signature> =
        (if (Build.VERSION.SDK_INT >= 28) info.signingInfo?.apkContentsSigners else info.signatures).orEmpty().toSet()

    private companion object {
        // Keep ShipHub requests independent of each NAS and its device credentials.
        val checkClient = OkHttpClient.Builder().followRedirects(false)
            .connectTimeout(5, TimeUnit.SECONDS).callTimeout(12, TimeUnit.SECONDS).build()
        val downloadClient = checkClient.newBuilder().followRedirects(true).followSslRedirects(false)
            .readTimeout(20, TimeUnit.SECONDS).callTimeout(5, TimeUnit.MINUTES).build()
    }
}

/** Read and close the response on OkHttp's worker and cancel the socket with the caller. */
@OptIn(ExperimentalCoroutinesApi::class)
private suspend fun <T> Call.readResponse(
    onUndelivered: (T) -> Unit = {},
    read: (Response, () -> Boolean) -> T,
): T = suspendCancellableCoroutine { continuation ->
    continuation.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) = continuation.resumeWithException(e)

        override fun onResponse(call: Call, response: Response) {
            val value = try {
                response.use {
                    if (!continuation.isActive) return
                    read(it) { continuation.isActive }
                }
            } catch (error: Exception) {
                continuation.resumeWithException(error)
                return
            }
            continuation.resume(value) { onUndelivered(value) }
        }
    })
}
