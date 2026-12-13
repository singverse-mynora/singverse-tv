package com.mynora.singverse.tv

import okhttp3.HttpUrl
import org.json.JSONObject
import java.io.IOException

internal const val MAX_APK_SIZE = 256L * 1024 * 1024

internal data class ShipHubAsset(
    val fileName: String,
    val sizeBytes: Long,
    val sha256: String,
    val downloadUrl: String,
) {
    init {
        require(sizeBytes in 1..MAX_APK_SIZE) { "安装包大小无效" }
        require(sha256.matches(Regex("[0-9a-fA-F]{64}"))) { "安装包缺少有效的 SHA-256" }
    }
}

internal data class ShipHubUpdate(
    val latestVersion: String,
    val forceUpdate: Boolean,
    val minSupportedVersion: String?,
    val changelog: String,
    val asset: ShipHubAsset,
) {
    val canDefer: Boolean get() = !forceUpdate
}

internal fun shipHubArch(supportedAbis: List<String>): String =
    supportedAbis.firstNotNullOfOrNull {
        when (it) {
            "arm64-v8a" -> "arm64"
            "armeabi-v7a" -> "x86"
            "x86_64" -> "x64"
            else -> null
        }
    } ?: "universal"

internal fun shipHubCheckUrl(baseUrl: HttpUrl, supportedAbis: List<String>, version: String): HttpUrl =
    baseUrl.newBuilder()
        .addPathSegments("api/v1/apps/singverse-tv/updates/latest")
        .addQueryParameter("platform", "android")
        .addQueryParameter("arch", shipHubArch(supportedAbis))
        .addQueryParameter("channel", "stable")
        .addQueryParameter("current_version", version)
        .build()

internal fun parseShipHubUpdate(body: String): ShipHubUpdate? {
    val envelope = JSONObject(body)
    if (envelope.getInt("code") != 0) {
        throw IOException("ShipHub 返回错误：${envelope.optString("message").take(120)}")
    }
    val data = envelope.getJSONObject("data")
    if (!data.getBoolean("has_update")) return null
    val asset = data.getJSONObject("asset")
    return ShipHubUpdate(
        latestVersion = data.requiredText("latest_version"),
        forceUpdate = data.getBoolean("force_update"),
        minSupportedVersion = data.optText("min_supported_version"),
        changelog = data.optText("changelog").orEmpty(),
        asset = ShipHubAsset(
            fileName = asset.requiredText("file_name"),
            sizeBytes = asset.getLong("size_bytes"),
            sha256 = asset.requiredText("sha256"),
            downloadUrl = asset.requiredText("download_url"),
        ),
    )
}

private fun JSONObject.optText(key: String): String? =
    (opt(key) as? String)?.trim()?.takeIf { it.isNotEmpty() }

private fun JSONObject.requiredText(key: String): String =
    optText(key) ?: throw IOException("ShipHub 响应缺少 $key")

internal fun deferUpdatePrompt(playerState: String): Boolean =
    playerState in setOf("PREPARING", "BUFFERING", "PLAYING", "PAUSED")
