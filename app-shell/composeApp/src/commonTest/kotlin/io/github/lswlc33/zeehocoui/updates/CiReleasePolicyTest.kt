package io.github.lswlc33.zeehocoui.updates

import kotlinx.serialization.json.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.assertFailsWith

class CiReleasePolicyTest {
    private val commit = "e021b8e7681c84902dba99400204fdb3d30c33e2"
    private val sha = "a5b1e1dcb0559fd6d1675274a3d69cf8552d420e0d79705ea0a6ff6fee809768"
    private fun release(
        platform: CiUpdatePlatform,
        run: Long = 48457337698,
        attempt: Int = 1,
        draft: Boolean = false,
        channel: CiUpdateChannel = CiUpdateChannel.PRERELEASE,
        prerelease: Boolean = channel == CiUpdateChannel.PRERELEASE,
        pageHost: String = "github.com",
        metadataPlatform: String = platform.asset,
        metadataChannel: String = channel.tag,
        digest: String = sha,
        bodyHash: String = digest,
    ): JsonObject {
        val code = 53L; val version = "0.15.5"
        val name = "ZeehoDashboard-${platform.asset}-v$version-build$code-e021b8e.${platform.extension}"
        val tag = "${platform.tag}-${channel.tag}-v$version-build$code-e021b8e-$run-$attempt"
        val page = "https://$pageHost/lswlc33/zeeho-dashboard-next/releases/tag/$tag"
        val notes = listOf(
            "# Zeeho Dashboard Release", "", "- Platform: $metadataPlatform", "- Channel: $metadataChannel",
            "- Version: $version", "- Build: $code", "- Commit: $commit", "- Artifact: $name",
            "- SHA-256: $bodyHash", "- Workflow: https://github.com/lswlc33/zeeho-dashboard-next/actions/runs/$run",
        ).joinToString("\n")
        return buildJsonObject {
            put("draft", draft); put("prerelease", prerelease); put("tag_name", tag); put("html_url", page); put("body", notes)
            put("assets", buildJsonArray { add(buildJsonObject {
                put("name", name); put("state", "uploaded")
                put("size", if (platform == CiUpdatePlatform.ANDROID) 6_074_198L else 6_500_000L)
                put("browser_download_url", "https://github.com/lswlc33/zeeho-dashboard-next/releases/download/$tag/$name")
                put("digest", "sha256:$digest")
            }) })
        }
    }

    @Test fun releaseSelectionIsPlatformScopedAndCarriesValidatedAsset() {
        val body = buildJsonArray { add(release(CiUpdatePlatform.IOS)); add(release(CiUpdatePlatform.ANDROID)) }.toString()
        val android = CiReleasePolicy.select(body, CiUpdatePlatform.ANDROID)
        val ios = CiReleasePolicy.select(body, CiUpdatePlatform.IOS)
        assertEquals("ZeehoDashboard-Android-v0.15.5-build53-e021b8e.apk", android?.assetName)
        assertEquals(6_074_198L, android?.sizeBytes); assertEquals(sha, android?.sha256)
        assertEquals("ZeehoDashboard-iOS-v0.15.5-build53-e021b8e.ipa", ios?.assetName)
        assertNull(CiReleasePolicy.select(buildJsonArray { add(release(CiUpdatePlatform.IOS)) }.toString(), CiUpdatePlatform.ANDROID))
    }

    @Test fun onlyPublishedRepositoryPrereleasesWithMatchingMetadataAreSelected() {
        assertNull(CiReleasePolicy.select(buildJsonArray { add(release(CiUpdatePlatform.ANDROID, draft = true)) }.toString(), CiUpdatePlatform.ANDROID))
        assertNull(CiReleasePolicy.select(buildJsonArray { add(release(CiUpdatePlatform.ANDROID, prerelease = false)) }.toString(), CiUpdatePlatform.ANDROID))
        assertNull(CiReleasePolicy.select(buildJsonArray { add(release(CiUpdatePlatform.ANDROID, pageHost = "evil.invalid")) }.toString(), CiUpdatePlatform.ANDROID))
        assertNull(CiReleasePolicy.select(buildJsonArray { add(release(CiUpdatePlatform.ANDROID, metadataPlatform = "iOS")) }.toString(), CiUpdatePlatform.ANDROID))
        assertNull(CiReleasePolicy.select(buildJsonArray { add(release(CiUpdatePlatform.ANDROID, digest = "bad")) }.toString(), CiUpdatePlatform.ANDROID))
    }

    @Test fun latestRunWinsAndSameVersionCodeCanBeNewer() {
        val body = buildJsonArray { add(release(CiUpdatePlatform.ANDROID)); add(release(CiUpdatePlatform.ANDROID, run = 48468228951L)) }.toString()
        val selected = requireNotNull(CiReleasePolicy.select(body, CiUpdatePlatform.ANDROID))
        assertEquals(48468228951L, selected.runId)
        assertTrue(CiReleasePolicy.isNewer(selected, 53, 48457337698L, 1))
        assertFalse(CiReleasePolicy.isNewer(selected, 53, 48468228951L, 1))
        assertFalse(CiReleasePolicy.isNewer(selected, 53, 48468228951L, 2))
        assertFalse(CiReleasePolicy.isNewer(selected, 54, 0, 0))
    }

    @Test fun malformedAndOversizedReleasePagesFailClosed() {
        assertFailsWith<IllegalArgumentException> { CiReleasePolicy.select("not-json", CiUpdatePlatform.ANDROID) }
        assertFailsWith<IllegalArgumentException> { CiReleasePolicy.select(" ".repeat(2 * 1024 * 1024 + 1), CiUpdatePlatform.ANDROID) }
        assertNull(CiReleasePolicy.select("[]", CiUpdatePlatform.ANDROID))
    }

    @Test fun stableChannelOnlyAcceptsStableReleases() {
        val stable = release(CiUpdatePlatform.IOS, channel = CiUpdateChannel.RELEASE)
        val body = buildJsonArray { add(stable) }.toString()
        assertEquals(CiUpdateChannel.RELEASE, CiReleasePolicy.select(body, CiUpdatePlatform.IOS, CiUpdateChannel.RELEASE)?.channel)
        // A stable install must never be offered a test build.
        assertNull(CiReleasePolicy.select(
            buildJsonArray { add(release(CiUpdatePlatform.IOS, channel = CiUpdateChannel.PRERELEASE)) }.toString(),
            CiUpdatePlatform.IOS, CiUpdateChannel.RELEASE,
        ))
    }

    @Test fun prereleaseInstallCanBePromotedToStableRelease() {
        val body = buildJsonArray {
            add(release(CiUpdatePlatform.IOS, run = 48457337698))
            add(release(CiUpdatePlatform.IOS, run = 48469000000, channel = CiUpdateChannel.RELEASE))
        }.toString()
        val promoted = requireNotNull(CiReleasePolicy.select(body, CiUpdatePlatform.IOS, CiUpdateChannel.PRERELEASE))
        assertEquals(CiUpdateChannel.RELEASE, promoted.channel)
        assertEquals(48469000000L, promoted.runId)
    }

    @Test fun channelMustMatchTheGithubPrereleaseFlagAndNotes() {
        val stableTagWithPrereleaseFlag = buildJsonArray { add(release(CiUpdatePlatform.IOS, channel = CiUpdateChannel.RELEASE, prerelease = true)) }.toString()
        assertNull(CiReleasePolicy.select(stableTagWithPrereleaseFlag, CiUpdatePlatform.IOS, CiUpdateChannel.RELEASE))
        val stableTagWithPrereleaseNotes = buildJsonArray {
            add(release(CiUpdatePlatform.IOS, channel = CiUpdateChannel.RELEASE, metadataChannel = "prerelease"))
        }.toString()
        assertNull(CiReleasePolicy.select(stableTagWithPrereleaseNotes, CiUpdatePlatform.IOS, CiUpdateChannel.RELEASE))
        val prereleaseTagWithStableFlag = buildJsonArray { add(release(CiUpdatePlatform.IOS, prerelease = false)) }.toString()
        assertNull(CiReleasePolicy.select(prereleaseTagWithStableFlag, CiUpdatePlatform.IOS, CiUpdateChannel.PRERELEASE))
    }
}
