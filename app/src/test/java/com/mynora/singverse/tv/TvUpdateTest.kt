package com.mynora.singverse.tv

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException

class TvUpdateTest {
    @get:Rule
    val cache = TemporaryFolder()

    @Test
    fun checkUrlIncludesDeviceArchStableChannelAndCurrentVersion() {
        val url = shipHubCheckUrl(
            "https://shiphub.zabox.top".toHttpUrl(),
            listOf("arm64-v8a", "armeabi-v7a"),
            "2.3.4",
        )
        assertEquals("/api/v1/apps/singverse-tv/updates/latest", url.encodedPath)
        assertEquals(
            mapOf("platform" to "android", "arch" to "arm64", "channel" to "stable", "current_version" to "2.3.4"),
            url.queryParameterNames.associateWith { url.queryParameter(it) },
        )
    }

    @Test
    fun deviceAbisMapToShipHubSlotsInPreferenceOrder() {
        assertEquals("x86", shipHubArch(listOf("armeabi-v7a")))
        assertEquals("x64", shipHubArch(listOf("x86_64", "arm64-v8a")))
        assertEquals("universal", shipHubArch(listOf("x86")))
        assertEquals("universal", shipHubArch(emptyList()))
    }

    @Test
    fun parsesUpdateAndItsDownloadAsset() {
        val update = requireNotNull(parseShipHubUpdate(updateJson(force = false)))

        assertEquals("2.4.0", update.latestVersion)
        assertEquals("2.3.0", update.minSupportedVersion)
        assertEquals("修复播放问题\n改进首页", update.changelog)
        assertEquals(ShipHubAsset("singverse-tv.apk", 3, sha256, "/assets/newest"), update.asset)
    }

    @Test
    fun onlyUpdatesMarkedForcedCannotBeDeferred() {
        val optional = requireNotNull(parseShipHubUpdate(updateJson(force = false)))
        val required = requireNotNull(parseShipHubUpdate(updateJson(force = true)))

        assertTrue(optional.canDefer)
        assertTrue(required.forceUpdate)
        assertFalse(required.canDefer)
    }

    @Test
    fun noUpdateDoesNotRequireAnAsset() {
        val body = """{"code":0,"message":"ok","data":{"has_update":false,"force_update":false,"asset":null}}"""
        assertNull(parseShipHubUpdate(body))
    }

    @Test
    fun rejectsServerErrorAndAnUpdateWithoutValidSha256() {
        assertThrows(IOException::class.java) { parseShipHubUpdate("""{"code":1,"message":"unavailable"}""") }
        assertThrows(IllegalArgumentException::class.java) {
            parseShipHubUpdate(updateJson(force = false).replace(sha256, "invalid"))
        }
    }

    @Test
    fun savesAndRechecksMatchingSha256RegardlessOfCase() {
        val file = cache.newFile("update.apk")
        val asset = ShipHubAsset("update.apk", 3, sha256.uppercase(), "/update")
        val progress = mutableListOf<Long>()

        saveVerifiedUpdate("abc".byteInputStream(), file, asset, { true }, { progress.add(it) })

        assertEquals("abc", file.readText())
        assertEquals(listOf(3L), progress)
        verifyUpdateFile(file, asset) { true }
    }

    @Test
    fun rejectsSameLengthTamperedDownloadAndDeletesTemporaryApk() {
        val file = cache.newFile("update.apk")
        val asset = ShipHubAsset("update.apk", 3, sha256, "/update")

        val error = assertThrows(IOException::class.java) {
            saveVerifiedUpdate("abd".byteInputStream(), file, asset, { true }) { }
        }

        assertTrue(error.message.orEmpty().contains("SHA-256"))
        assertFalse(file.exists())
    }

    @Test
    fun refusesToReopenAnApkChangedAfterTheDownloadWasVerified() {
        val file = cache.newFile("update.apk")
        val asset = ShipHubAsset("update.apk", 3, sha256, "/update")
        saveVerifiedUpdate("abc".byteInputStream(), file, asset, { true }) { }
        file.writeText("abd")

        assertThrows(IOException::class.java) { verifyUpdateFile(file, asset) { true } }
    }

    private val sha256 = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"

    private fun updateJson(force: Boolean): String = """
        {
          "code": 0, "message": "ok",
          "data": {
            "has_update": true, "force_update": $force, "min_supported_version": "2.3.0",
            "latest_version": "2.4.0", "changelog": "修复播放问题\n改进首页",
            "asset": {
              "file_name": "singverse-tv.apk", "size_bytes": 3, "sha256": "$sha256", "download_url": "/assets/newest"
            }
          }
        }
    """.trimIndent()
}
