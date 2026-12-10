package moe.antimony.hoshi.shiori

import kotlinx.coroutines.test.runTest
import moe.antimony.hoshi.features.update.GitHubHttpClient
import moe.antimony.hoshi.features.update.GitHubPreviewRepository
import moe.antimony.hoshi.features.update.PreviewLookup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The preview channel must find the APKs that shiori-preview.yml publishes. */
class ShioriPreviewAssetsTest {
    private val sha = "a".repeat(40)
    private val tag = "apk-preview-aaaaaaa-42-1"

    @Test fun namesShioriFirstAndKeepsUpstreamName() {
        assertEquals(
            listOf("Shiori-preview-aaaaaaa-42-1-arm64-v8a.apk", "Hoshi-Reader-preview-aaaaaaa-42-1-arm64-v8a.apk"),
            previewApkNames("aaaaaaa-42-1", "arm64-v8a"),
        )
    }

    @Test fun findsShioriPreviewApkForTheDeviceAbi() = runTest {
        val repository = repository(
            assets = listOf("Shiori-preview-aaaaaaa-42-1-arm64-v8a.apk", "LICENSE"),
            abis = listOf("arm64-v8a", "armeabi-v7a"),
        )
        val found = repository.latest() as PreviewLookup.Found
        assertEquals("Shiori-preview-aaaaaaa-42-1-arm64-v8a.apk", found.build.apk.assetName)
        assertEquals(sha, found.build.commitSha)
        assertTrue(found.build.apk.downloadUrl.endsWith("Shiori-preview-aaaaaaa-42-1-arm64-v8a.apk"))
    }

    @Test fun shioriPreviewForAnotherAbiIsNotOffered() = runTest {
        val repository = repository(assets = listOf("Shiori-preview-aaaaaaa-42-1-arm64-v8a.apk"), abis = listOf("x86_64"))
        assertEquals(PreviewLookup.NoCompatibleAsset, repository.latest())
    }

    @Test fun apkFromAnotherPreviewBuildIsIgnored() = runTest {
        val repository = repository(assets = listOf("Shiori-preview-aaaaaaa-41-1-arm64-v8a.apk"), abis = listOf("arm64-v8a"))
        assertEquals(PreviewLookup.NoCompatibleAsset, repository.latest())
    }

    private fun repository(assets: List<String>, abis: List<String>) = GitHubPreviewRepository(
        client = object : GitHubHttpClient {
            override fun get(url: String, headers: Map<String, String>): String = when {
                "/releases?" in url -> "[${release(assets)}]"
                "/git/ref/tags/" in url -> """{"object":{"type":"tag","sha":"${"c".repeat(40)}"}}"""
                "/git/tags/" in url ->
                    """{"tag":"$tag","message":"<!-- hoshi-apk-preview -->\nCommit: $sha\n","object":{"type":"commit","sha":"$sha"}}"""
                else -> error(url)
            }
        },
        apiMirrorPrefixes = emptyList(),
        supportedAbis = abis,
    )

    private fun release(assets: List<String>): String {
        val assetJson = assets.joinToString(",") { name ->
            """{"name":"$name","browser_download_url":"https://github.com/example/releases/download/$tag/$name","digest":"sha256:${"b".repeat(64)}"}"""
        }
        return """{"tag_name":"$tag","html_url":"https://github.com/example/releases/$tag","prerelease":true,"draft":false,""" +
            """"body":"<!-- hoshi-apk-preview -->\n> Development preview","published_at":"2026-12-10T10:00:00Z","assets":[$assetJson]}"""
    }
}
