package io.github.lswlc33.zeehocoui.ui

import io.github.lswlc33.zeehocoui.data.AppFeatureIdentity
import io.github.lswlc33.zeehocoui.data.AppRepository
import io.github.lswlc33.zeehocoui.data.AppReply
import kotlinx.serialization.json.JsonObject

/**
 * Shared repository host (for example iOS) adapter for [TaskActionRunner].
 * Every write is a single-use prepare/confirm ticket; a changed account or vehicle cancels it
 * before confirm, so a late result can never land on another session.
 */
internal class RepositoryTaskActionHost(
    private val repository: AppRepository,
    private val identity: AppFeatureIdentity,
) : TaskActionHost {
    override fun current(): Boolean = runCatching { repository.featureIdentityCurrent(identity) }.getOrDefault(false)

    override suspend fun read(endpointId: String, params: Map<String, String>): AppReply =
        repository.callFeature(identity, endpointId, params)

    override suspend fun write(endpointId: String, params: Map<String, String>, body: JsonObject?): AppReply =
        repository.featureWriteOnce(identity, endpointId, params, body)
}
