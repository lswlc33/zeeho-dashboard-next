package io.github.lswlc33.zeehocoui.updates

import kotlinx.serialization.json.*

public enum class CiUpdatePlatform(public val tag: String, public val asset: String, public val extension: String) {
    ANDROID("android", "Android", "apk"), IOS("ios", "iOS", "ipa"),
}

/** Release channel of a published build; it is part of the tag and of the release notes. */
public enum class CiUpdateChannel(public val tag: String) {
    RELEASE("release"),
    PRERELEASE("prerelease"),
    ;

    public companion object {
        public fun fromTag(tag: String): CiUpdateChannel? = entries.firstOrNull { it.tag == tag }

        /**
         * An installed stable build only accepts stable releases, so a finished version never
         * downgrades to a test channel. A prerelease install may still be promoted to a stable
         * release, which is how existing testers reach the next 正式版.
         */
        public fun acceptedBy(installed: CiUpdateChannel): Set<CiUpdateChannel> =
            if (installed == PRERELEASE) setOf(PRERELEASE, RELEASE) else setOf(RELEASE)
    }
}

public data class CiReleaseCandidate(
    val versionCode: Long, val versionName: String, val channel: CiUpdateChannel,
    val runId: Long, val runAttempt: Int,
    val commit: String, val assetName: String, val assetUrl: String, val releaseUrl: String,
    val sha256: String, val sizeBytes: Long, val notes: String,
) {
    override fun toString(): String = "CiReleaseCandidate(versionCode=$versionCode,runId=$runId,runAttempt=$runAttempt,channel=$channel)"
}

/** Pure selection policy shared by both platforms. Never changes the installed update channel on its own. */
public object CiReleasePolicy {
    public const val API_URL: String = "https://api.github.com/repos/lswlc33/zeeho-dashboard-next/releases"
    private const val ROOT = "https://github.com/lswlc33/zeeho-dashboard-next"
    private const val MAX_JSON_CHARS = 2 * 1024 * 1024
    private val tagPattern = Regex("^(android|ios)-(prerelease|release)-v([0-9][A-Za-z0-9._+-]{0,79})-build([1-9][0-9]{0,9})-([a-f0-9]{7,40})-([1-9][0-9]{0,18})-([1-9][0-9]{0,8})$")
    private val digestPattern = Regex("^[a-fA-F0-9]{64}$")
    private val commitPattern = Regex("^[a-f0-9]{40}$")
    private val order = compareBy<CiReleaseCandidate> { it.versionCode }.thenBy { it.runId }.thenBy { it.runAttempt }

    /**
     * Two-argument overload kept for the Android Java updater (`UpdateChecker`): Kotlin default
     * arguments are not visible from Java, so the 3-argument form alone breaks that call site.
     */
    public fun select(body: String, platform: CiUpdatePlatform): CiReleaseCandidate? =
        select(body, platform, CiUpdateChannel.PRERELEASE)

    /** Invalid envelopes are errors, never a false 'up to date'; unrelated releases are skipped. */
    public fun select(
        body: String,
        platform: CiUpdatePlatform,
        installed: CiUpdateChannel = CiUpdateChannel.PRERELEASE,
    ): CiReleaseCandidate? {
        require(body.length <= MAX_JSON_CHARS) { "CI_RELEASE_RESPONSE_LIMIT" }
        val array = try { Json.parseToJsonElement(body) as? JsonArray } catch (_: Exception) { null }
            ?: throw IllegalArgumentException("CI_RELEASE_RESPONSE_INVALID")
        require(array.size <= 100) { "CI_RELEASE_PAGE_LIMIT" }
        val accepted = CiUpdateChannel.acceptedBy(installed)
        return array.mapNotNull { parse(it as? JsonObject ?: return@mapNotNull null, platform, accepted) }.maxWithOrNull(order)
    }

    /** A newer CI run can update the same stable version; a lower version is never offered. */
    public fun isNewer(candidate: CiReleaseCandidate, currentVersionCode: Long, currentRunId: Long, currentRunAttempt: Int): Boolean {
        if (currentVersionCode <= 0 || currentRunId < 0 || currentRunAttempt < 0) return false
        return candidate.versionCode > currentVersionCode || candidate.versionCode == currentVersionCode &&
            (candidate.runId > currentRunId || candidate.runId == currentRunId && candidate.runAttempt > currentRunAttempt)
    }

    private fun parse(release: JsonObject, platform: CiUpdatePlatform, accepted: Set<CiUpdateChannel>): CiReleaseCandidate? {
        if (release["draft"] != JsonPrimitive(false)) return null
        val tag = release.string("tag_name") ?: return null
        val match = tagPattern.matchEntire(tag) ?: return null
        if (match.groupValues[1] != platform.tag) return null
        val channel = CiUpdateChannel.fromTag(match.groupValues[2]) ?: return null
        if (channel !in accepted) return null
        // The GitHub prerelease flag must agree with the channel named in the tag.
        if (release["prerelease"] != JsonPrimitive(channel == CiUpdateChannel.PRERELEASE)) return null
        val version = match.groupValues[3]
        val code = match.groupValues[4].toLongOrNull()?.takeIf { it in 1..2_100_000_000L } ?: return null
        val shortCommit = match.groupValues[5]
        val run = match.groupValues[6].toLongOrNull()?.takeIf { it > 0 } ?: return null
        val attempt = match.groupValues[7].toIntOrNull()?.takeIf { it > 0 } ?: return null
        val page = "$ROOT/releases/tag/$tag"
        if (release.string("html_url") != page) return null
        val notes = release.string("body")?.takeIf { it.length <= 64 * 1024 } ?: return null
        fun metadata(name: String): String? {
            val prefix = "- $name: "
            return notes.lineSequence().map(String::trim).filter { it.startsWith(prefix) }
                .map { it.removePrefix(prefix).trim() }.toList().singleOrNull()
        }
        if (metadata("Platform") != platform.asset || metadata("Channel") != channel.tag ||
            metadata("Version") != version || metadata("Build") != code.toString() ||
            metadata("Workflow") != "$ROOT/actions/runs/$run") return null
        val commit = metadata("Commit")?.takeIf { commitPattern.matches(it) && it.startsWith(shortCommit) } ?: return null
        val name = "ZeehoDashboard-${platform.asset}-v$version-build$code-$shortCommit.${platform.extension}"
        if (metadata("Artifact") != name) return null
        val assets = release["assets"] as? JsonArray ?: return null
        val asset = assets.filterIsInstance<JsonObject>().filter { it.string("name") == name }.singleOrNull() ?: return null
        if (asset.string("state") != "uploaded") return null
        val bytes = asset["size"]?.let { (it as? JsonPrimitive)?.longOrNull }
            ?.takeIf { it in 1..(if (platform == CiUpdatePlatform.ANDROID) 30L else 512L) * 1024 * 1024 } ?: return null
        val url = "$ROOT/releases/download/$tag/$name"
        if (asset.string("browser_download_url") != url) return null
        val bodyHash = metadata("SHA-256")?.takeIf { digestPattern.matches(it) }?.lowercase()
        val apiDigest = asset.string("digest")
        val apiHash = apiDigest?.removePrefix("sha256:")?.takeIf { apiDigest.startsWith("sha256:") && digestPattern.matches(it) }?.lowercase()
        if (apiDigest != null && apiHash == null || bodyHash != null && apiHash != null && bodyHash != apiHash) return null
        val hash = apiHash ?: bodyHash ?: return null
        return CiReleaseCandidate(code, version, channel, run, attempt, commit, name, url, page, hash, bytes, notes.take(16 * 1024))
    }

    private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
}
