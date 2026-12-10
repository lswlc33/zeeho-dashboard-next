package io.github.lswlc33.zeehocoui.platform

import androidx.compose.runtime.staticCompositionLocalOf
import io.github.lswlc33.zeehocoui.data.AppRepository
import io.github.lswlc33.zeehocoui.profile.ProfileUpdateModel
import io.github.lswlc33.zeehocoui.profile.ProfileUpdateSource

/** Read-only app update adapter. No download, installation or account credentials cross this port. */
interface ProfileHostPort {
    val repository: AppRepository? get() = null
    val updatesAvailable: Boolean get() = false
    suspend fun updateStatus(): ProfileUpdateModel = ProfileUpdateModel()
    suspend fun checkUpdate(): ProfileUpdateModel = updateStatus()
    suspend fun selectUpdateSource(source: ProfileUpdateSource): ProfileUpdateModel = updateStatus()
}

object NoProfileHostPort : ProfileHostPort
val LocalProfileHostPort = staticCompositionLocalOf<ProfileHostPort> { NoProfileHostPort }
