package io.github.lswlc33.zeehocoui.profile

import kotlin.test.Test
import kotlin.test.assertEquals

class ProfileAvatarLifecycleTest {
    private val url = "https://example.invalid/avatar"

    @Test
    fun focusedCurrentProfileRequestsMissingAvatar() {
        assertEquals(ProfileAvatarPolicy(shouldDisplay = false, shouldRequest = true),
            profileAvatarPolicy(hasImage = false, focused = true, identityCurrent = true, url = url))
    }

    @Test
    fun focusLossRetainsCachedImageAndPausesRequests() {
        assertEquals(ProfileAvatarPolicy(shouldDisplay = true, shouldRequest = false),
            profileAvatarPolicy(hasImage = true, focused = false, identityCurrent = true, url = url))
    }

    @Test
    fun refocusDoesNotReloadCachedImage() {
        assertEquals(ProfileAvatarPolicy(shouldDisplay = true, shouldRequest = false),
            profileAvatarPolicy(hasImage = true, focused = true, identityCurrent = true, url = url))
    }

    @Test
    fun identityChangeHidesCachedImageAndRejectsRequests() {
        assertEquals(ProfileAvatarPolicy(shouldDisplay = false, shouldRequest = false),
            profileAvatarPolicy(hasImage = true, focused = true, identityCurrent = false, url = url))
    }

    @Test
    fun blankUrlDoesNotRequestImage() {
        assertEquals(ProfileAvatarPolicy(shouldDisplay = false, shouldRequest = false),
            profileAvatarPolicy(hasImage = false, focused = true, identityCurrent = true, url = ""))
    }
}
