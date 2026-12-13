package com.mynora.singverse.tv

import kotlinx.coroutines.CancellationException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

/** Write into private cache and remove the partial APK on integrity failure or cancellation. */
internal fun saveVerifiedUpdate(
    input: InputStream,
    file: File,
    asset: ShipHubAsset,
    isActive: () -> Boolean,
    progress: (Long) -> Unit,
) {
    try {
        file.outputStream().use { output ->
            verifyBytes(input, asset, isActive) { bytes, count, total ->
                output.write(bytes, 0, count)
                progress(total)
            }
        }
    } catch (error: Exception) {
        file.delete()
        throw error
    }
}

/** Recheck the cached bytes before each handoff to Android, including after granting permission. */
internal fun verifyUpdateFile(file: File, asset: ShipHubAsset, isActive: () -> Boolean) {
    if (!file.isFile || file.length() != asset.sizeBytes) throw IOException("安装包大小已改变，请重新下载")
    file.inputStream().use { verifyBytes(it, asset, isActive) { _, _, _ -> } }
}

private inline fun verifyBytes(
    input: InputStream,
    asset: ShipHubAsset,
    isActive: () -> Boolean,
    onChunk: (ByteArray, Int, Long) -> Unit,
) {
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(64 * 1024)
    var bytesRead = 0L
    while (isActive()) {
        val count = input.read(buffer)
        if (count < 0) break
        bytesRead += count
        if (bytesRead > asset.sizeBytes) throw IOException("安装包大小与发布信息不一致")
        digest.update(buffer, 0, count)
        onChunk(buffer, count, bytesRead)
    }
    if (!isActive()) throw CancellationException()
    if (bytesRead != asset.sizeBytes) throw IOException("安装包大小与发布信息不一致")
    val sha256 = digest.digest().joinToString("") { "%02x".format(it) }
    if (!sha256.equals(asset.sha256, ignoreCase = true)) throw IOException("安装包 SHA-256 校验失败")
}
