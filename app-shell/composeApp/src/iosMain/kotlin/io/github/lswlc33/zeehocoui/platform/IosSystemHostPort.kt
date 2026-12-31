package io.github.lswlc33.zeehocoui.platform

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.lswlc33.zeehocoui.data.AppFailure
import io.github.lswlc33.zeehocoui.data.AppRepository
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import platform.Foundation.NSBundle
import platform.Foundation.NSUserDefaults

/**
 * iOS SystemHostPort backed by AppRepository and NSUserDefaults.
 * Provides account-scoped message inbox access, persistent local read state,
 * and persistent multi-account vehicle aggregation toggle.
 */
public class IosSystemHostPort(
    repository: AppRepository,
    private val files: IosPlatformFileExchange,
    appGroupIdentifier: String?,
) : RepositorySystemHostPort(repository) {
    private val group = appGroupIdentifier?.takeIf { it.startsWith("group.") }?.let { NSUserDefaults(suiteName = it) }
    override val appVersionLabel = (NSBundle.mainBundle.objectForInfoDictionaryKey("CFBundleShortVersionString") as? String)
        ?.let { "iOS $it" }
    // Advertise only what this host really implements: logs use the local ledger and export
    // picker, tasks/services use the shared repository flow, and capture uses manual paste.
    override val capabilities = setOf("tasks", "services", "logs", "capture_manual")

    private fun requireCurrent(identity: SystemHostIdentity) {
        if (repository?.state?.value?.let(identity::matches) != true) throw AppFailure("STALE_RESULT")
    }

    override suspend fun read(section: String, identity: SystemHostIdentity, args: JsonObject): JsonObject {
        requireCurrent(identity)
        if (section != "logs") return super.read(section, identity, args)
        return IosAppLog.page(group, (args["search"] as? JsonPrimitive)?.content.orEmpty())
    }

    override suspend fun perform(action: String, identity: SystemHostIdentity, args: JsonObject): JsonObject {
        requireCurrent(identity)
        when (action) {
            "logs.clear" -> IosAppLog.clear()
            "logs.export" -> {
                val bundle = NSBundle.mainBundle
                val version = (bundle.objectForInfoDictionaryKey("CFBundleShortVersionString") as? String)
                    ?.takeIf { it.matches(Regex("[0-9.]{1,32}")) } ?: "unknown"
                val build = bundle.objectForInfoDictionaryKey("CFBundleVersion") as? String ?: ""
                if (!files.exportLog(version, IosAppPlatform().nowMillis(),
                        "App v$version ($build)\n" + IosAppLog.export(group))) {
                    throw AppFailure("SYSTEM_EXPORT_FAILED")
                }
            }
            else -> return super.perform(action, identity, args)
        }
        return JsonObject(emptyMap())
    }

    private val defaults = NSUserDefaults.standardUserDefaults
    private var persistedAggregate by mutableStateOf(defaults.boolForKey(KEY_AGGREGATE_VEHICLES))
    private val persistedReads = mutableStateMapOf<String, Set<String>>()

    @Composable
    override fun aggregateVehicles(): Boolean = persistedAggregate

    override suspend fun saveAggregateVehicles(identity: SystemHostIdentity, aggregate: Boolean): Boolean {
        if (repository?.state?.value?.let(identity::matches) != true) return false
        persistedAggregate = aggregate
        defaults.setBool(aggregate, forKey = KEY_AGGREGATE_VEHICLES)
        defaults.synchronize()
        return true
    }

    @Composable
    override fun messageReadIds(identity: SystemHostIdentity): Set<String> {
        val accountId = identity.accountId
        if (accountId.isBlank()) return emptySet()
        return persistedReads.getOrPut(accountId) { loadReadIds(accountId) }
    }

    override fun markMessagesRead(identity: SystemHostIdentity, ids: Set<String>) {
        if (repository?.state?.value?.let(identity::matches) != true || identity.accountId.isBlank()) return
        val accountId = identity.accountId
        val existing = persistedReads[accountId] ?: loadReadIds(accountId)
        val merged = (existing + ids.filter { it.isNotBlank() && it.length <= 256 })
            .toList()
            .takeLast(1024)
            .toSet()
        persistedReads[accountId] = merged
        saveReadIds(accountId, merged)
    }

    private fun readKey(accountId: String): String = "$KEY_MSG_READ_PREFIX$accountId"

    private fun loadReadIds(accountId: String): Set<String> {
        val raw = defaults.stringForKey(readKey(accountId)).orEmpty()
        if (raw.isBlank()) return emptySet()
        return raw.split('\n').filter { it.isNotBlank() && it.length <= 256 }.toSet()
    }

    private fun saveReadIds(accountId: String, ids: Set<String>) {
        defaults.setObject(ids.joinToString("\n"), forKey = readKey(accountId))
        defaults.synchronize()
    }

    private companion object {
        private const val KEY_AGGREGATE_VEHICLES = "zeehocoui.system.aggregate_vehicles.v1"
        private const val KEY_MSG_READ_PREFIX = "zeehocoui.system.msg_read.v1."
    }
}
