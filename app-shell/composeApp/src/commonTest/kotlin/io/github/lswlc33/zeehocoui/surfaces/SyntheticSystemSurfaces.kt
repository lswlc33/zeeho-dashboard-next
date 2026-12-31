package io.github.lswlc33.zeehocoui.surfaces

import io.github.lswlc33.zeehocoui.data.*
import kotlinx.serialization.json.*

/** Synthetic-only host double; never touches files, Keychain or network. */
internal class SyntheticSystemSurfaces : PlatformSystemSurfaces {
    override val supported=true
    var configuration=defaults()
    var owner: JsonObject?=null
    val payloads=mutableListOf<JsonObject>()
    var failClear=false
    var failRevoke=false
    var action: String?=null
    override suspend fun synchronize(payload: String): String {
        val json=Json.parseToJsonElement(payload).jsonObject
        payloads+=json
        if (json["revokeCredential"]!=null) {
            if (failRevoke) return """{"ok":false,"code":"credential_revocation_failed"}"""
            configuration=JsonObject(configuration.toMutableMap().apply { put("independentRefreshEnabled",JsonPrimitive(false)) })
        } else if (json["clear"]!=null) {
            if (failClear) return """{"ok":false,"code":"clear_failed"}"""
            configuration=defaults();owner=null
        } else if (json["configuration"]!=null) {
            configuration=json.getValue("configuration").jsonObject
            owner=json["snapshot"]?.jsonObject?.get("owner")?.jsonObject
        }
        return buildJsonObject {
            put("ok",true);put("code","synthetic_ok");put("configuration",configuration)
            owner?.let { put("owner",it) }
        }.toString()
    }
    override fun pollAction(): String?=action.also { action=null }
    private fun defaults()=Json.parseToJsonElement("""{"enabled":false,"independentRefreshEnabled":false,"liveVehicle":true,"liveCharging":true,"settings":{"showName":true,"showTime":true,"darkMode":-1,"stats":[],"statsHidden":false}}""").jsonObject
}

internal class SyntheticSurfaceRepo {
    val clock=SyntheticPlatform()
    val appPlatform=object : AppPlatform by clock {
        // A deterministic 32-byte test double, not a cryptographic implementation.
        override fun digest(algorithm: String, bytes: ByteArray)=ByteArray(32) { index ->
            var value=index+1
            for (byte in bytes) value=value*31+byte
            (value ushr (index%24)).toByte()
        }
    }
    val transport=SyntheticTransport(clock)
    val repository=AppRepository(SyntheticStore(AppSnapshotCodec.encode(syntheticState())),clock,transport)
    val host=SyntheticSystemSurfaces()
    fun controller()=SystemSurfacesController(repository,host,appPlatform,AppProtocolCredentials("synthetic_app","synthetic_secret","synthetic_h5","synthetic_h5_secret"))
    suspend fun ready(): SystemSurfacesController {
        repository.load();repository.refresh()
        return controller().also { it.synchronize();it.setEnabled(true) }
    }
    fun command(action: String, id: String="synthetic_command", requiresConfirmation: Boolean = true): String=buildJsonObject {
        val value=host.owner!!
        put("id",id);put("action",action)
        put("ownerID",value.getValue("accountVINHash").jsonPrimitive.content+"."+value.getValue("scopeID").jsonPrimitive.content)
        put("createdAt",clock.now);put("expiresAt",clock.now+120_000);put("requiresConfirmation",requiresConfirmation)
    }.toString()
}
