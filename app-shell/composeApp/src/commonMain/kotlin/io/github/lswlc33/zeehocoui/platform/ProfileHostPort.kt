package io.github.lswlc33.zeehocoui.platform

import androidx.compose.runtime.staticCompositionLocalOf
import io.github.lswlc33.zeehocoui.data.AppRepository
import io.github.lswlc33.zeehocoui.profile.ProfileUpdateModel
import io.github.lswlc33.zeehocoui.profile.ProfileUpdateSource

/** Update facts plus an explicit open-release action; no account credentials or automatic install. */
interface ProfileHostPort {
    val repository: AppRepository? get() = null
    val updatesAvailable: Boolean get() = false
    suspend fun updateStatus(): ProfileUpdateModel = ProfileUpdateModel()
    suspend fun checkUpdate(): ProfileUpdateModel = updateStatus()
    suspend fun selectUpdateSource(source: ProfileUpdateSource): ProfileUpdateModel = updateStatus()
    suspend fun openUpdateRelease(): Boolean = false
}

object NoProfileHostPort : ProfileHostPort
val LocalProfileHostPort = staticCompositionLocalOf<ProfileHostPort> { NoProfileHostPort }
