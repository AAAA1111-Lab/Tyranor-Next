package com.tyranor.next.core.engine.krkrwgpu3

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class KrkrWgpu3KernelManagerTest {
    private fun release(
        tag: String,
        asset: String = "libkrkrwgpu3.so",
        digest: String? = "sha256:" + "A".repeat(64),
        url: String = "https://example.test/$tag/lib.so",
        draft: Boolean = false,
        prerelease: Boolean = false,
    ): String {
        val digestField = if (digest == null) "null" else "\"$digest\""
        return """
            {
              "tag_name": "$tag",
              "draft": $draft,
              "prerelease": $prerelease,
              "assets": [
                {
                  "name": "$asset",
                  "digest": $digestField,
                  "browser_download_url": "$url",
                  "size": 123
                }
              ]
            }
        """.trimIndent()
    }

    @Test
    fun keepsLatestThreeCompatibleReleasesInOrder() {
        val raw = listOf(
            release("native-arm64-aaaaaaa-12"),
            release("native-arm64-bbbbbbb-11"),
            release("native-arm64-ccccccc-10", asset = "libkrkrsdl3.so"),
            release("native-arm64-ddddddd-9"),
            release("native-arm64-eeeeeee-8"),
        ).joinToString(",", "[", "]")

        val releases = KrkrWgpu3KernelManager.parseKernelReleases(raw)

        assertEquals(
            listOf(
                "native-arm64-aaaaaaa-12",
                "native-arm64-bbbbbbb-11",
                "native-arm64-ddddddd-9",
            ),
            releases.map { it.tag },
        )
        assertEquals("a".repeat(64), releases.first().sha256)
        assertEquals(123L, releases.first().sizeBytes)
    }

    @Test
    fun skipsDraftsPrereleasesAndReleasesWithoutUsableDigestOrHttpsAsset() {
        val raw = listOf(
            release("native-arm64-aaaaaaa-12", draft = true),
            release("native-arm64-bbbbbbb-11", prerelease = true),
            release("native-arm64-ccccccc-10", digest = null),
            release("native-arm64-ddddddd-9", url = "http://example.test/lib.so"),
            release("not-a-kernel-tag"),
            release("native-arm64-eeeeeee-8"),
        ).joinToString(",", "[", "]")

        val releases = KrkrWgpu3KernelManager.parseKernelReleases(raw)

        assertEquals(listOf("native-arm64-eeeeeee-8"), releases.map { it.tag })
    }

    @Test
    fun returnsEmptyWhenNothingMatches() {
        val raw = "[" + release("native-arm64-ccccccc-10", asset = "libkrkrsdl3.so") + "]"

        assertTrue(KrkrWgpu3KernelManager.parseKernelReleases(raw).isEmpty())
    }
}
