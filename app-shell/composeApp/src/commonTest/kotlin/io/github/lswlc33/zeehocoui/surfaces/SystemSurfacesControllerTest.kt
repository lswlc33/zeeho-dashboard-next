package io.github.lswlc33.zeehocoui.surfaces

import io.github.lswlc33.zeehocoui.data.*
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.*
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class SystemSurfacesControllerTest {
    @Test fun unloadedAccountsNeverRevokeOrPublish() = runTest {
        val f=SyntheticSurfaceRepo();val c=f.controller()
        assertFalse(c.synchronize().ok);assertTrue(f.host.payloads.isEmpty());assertFalse(c.state.value.loaded)
    }
    @Test fun firstAttachmentStaysDisabledAndNeverExportsCredentials() = runTest {
        val f=SyntheticSurfaceRepo();f.repository.load();val c=f.controller()
        assertTrue(c.synchronize().ok);assertFalse(c.state.value.enabled)
        assertTrue(f.host.payloads.any { it["revokeCredential"]!=null })
        assertTrue(f.host.payloads.none { it["credential"]!=null })
    }
    @Test fun sameOwnerRestartPreservesPresentationAndRevokesIndependentCredential() = runTest {
        val f=SyntheticSurfaceRepo();val first=f.ready()
        assertTrue(first.setPresentation(true,true,false,false,1,listOf("soc","voltage"),true).ok)
        assertTrue(first.setBackgroundRefresh(true,true).ok)
        val previousOwner=f.host.owner;f.host.payloads.clear()
        val second=f.controller();assertTrue(second.synchronize().ok)
        assertEquals(previousOwner,f.host.owner);assertTrue(second.state.value.enabled)
        assertTrue(second.state.value.liveVehicle);assertTrue(second.state.value.liveCharging)
        assertFalse(second.state.value.showName);assertFalse(second.state.value.showTime)
        assertEquals(1,second.state.value.darkMode);assertTrue(second.state.value.statsHidden)
        assertEquals(listOf("soc","voltage"),second.state.value.stats)
        assertFalse(second.state.value.backgroundRefresh)
        assertTrue(f.host.payloads.none { it["clear"]!=null || it["credential"]!=null })
    }
    @Test fun changedOwnerDoesNotAdoptPriorSharing() = runTest {
        val f=SyntheticSurfaceRepo();f.ready();f.repository.selectAccount(syntheticB.id)
        val next=f.controller();assertTrue(next.synchronize().ok)
        assertFalse(next.state.value.enabled);assertNull(f.host.owner)
    }
    @Test fun foreignOwnerIsClearedBeforeCredentialOnlyCleanupCanFail() = runTest {
        val f=SyntheticSurfaceRepo();f.ready();f.repository.selectAccount(syntheticB.id)
        f.host.failRevoke=true;f.host.payloads.clear()
        val next=f.controller();assertTrue(next.synchronize().ok)
        assertNull(f.host.owner);assertFalse(next.state.value.enabled)
        assertTrue(f.host.payloads.any { it["clear"]!=null })
        assertTrue(f.host.payloads.none { it["revokeCredential"]!=null })
    }
    @Test fun independentRefreshNeedsSeparateExplicitApproval() = runTest {
        val f=SyntheticSurfaceRepo();val c=f.ready();f.host.payloads.clear()
        assertFalse(c.setBackgroundRefresh(true).ok)
        assertTrue(f.host.payloads.none { it["credential"]!=null })
        assertTrue(c.setBackgroundRefresh(true,true).ok)
        assertTrue(c.state.value.backgroundRefresh)
        val approved=f.host.payloads.single { it["credential"]!=null }
        assertEquals(true,approved.getValue("credentialApproved").jsonPrimitive.boolean)
        f.host.payloads.clear();assertTrue(c.synchronize().ok)
        assertTrue(f.host.payloads.none { it["credential"]!=null })
    }
    @Test fun staleSharingConsentCannotAuthorizeAnotherAccount() = runTest {
        val f=SyntheticSurfaceRepo();f.repository.load();val c=f.controller()
        val old=f.repository.state.value;f.repository.selectAccount(syntheticB.id)
        val result=c.setEnabled(true,old.accountEpoch,old.vehicleEpoch)
        assertFalse(result.ok);assertEquals("STALE_RESULT",result.code);assertTrue(f.host.payloads.isEmpty())
    }
    @Test fun staleCredentialConsentCannotExportAnotherAccountToken() = runTest {
        val f=SyntheticSurfaceRepo();val c=f.ready();val old=f.repository.state.value
        f.repository.selectAccount(syntheticB.id);f.host.payloads.clear()
        val result=c.setBackgroundRefresh(true,true,old.accountEpoch,old.vehicleEpoch)
        assertEquals("STALE_RESULT",result.code);assertTrue(f.host.payloads.isEmpty())
    }
    @Test fun failedNativeClearDoesNotClaimDisabled() = runTest {
        val f=SyntheticSurfaceRepo();val c=f.ready();f.host.failClear=true
        val result=c.setEnabled(false)
        assertFalse(result.ok);assertEquals("clear_failed",result.code);assertTrue(c.state.value.enabled)
    }
    @Test fun failedCredentialRevocationDoesNotFinishBootstrap() = runTest {
        val f=SyntheticSurfaceRepo();f.repository.load();f.host.failRevoke=true
        val c=f.controller();assertFalse(c.synchronize().ok)
        assertFalse(c.state.value.loaded);assertEquals("credential_revocation_failed",c.state.value.errorCode)
        f.host.failRevoke=false;assertTrue(c.synchronize().ok)
    }
    @Test fun mailboxControlOnlyPreparesOneUseConfirmationTicket() = runTest {
        val f=SyntheticSurfaceRepo();val c=f.ready();val sent=f.transport.requests.size
        f.host.action=f.command("horn")
        assertNotNull(c.consumePendingAction());assertNotNull(c.pendingControl.value)
        assertEquals("horn",c.pendingControl.value?.action);assertEquals(sent,f.transport.requests.size)
        assertNull(c.consumePendingAction());c.dismissPendingControl();assertNull(c.pendingControl.value)
    }
    @Test fun unsupportedMailboxCommandHasVisibleFailureAndNoRequest() = runTest {
        val f=SyntheticSurfaceRepo();val c=f.ready();val sent=f.transport.requests.size
        f.host.action=f.command("unlock")
        assertNull(c.consumePendingAction());assertEquals("SURFACE_ACTION_UNSUPPORTED",c.state.value.errorCode)
        assertEquals(sent,f.transport.requests.size);assertNull(c.pendingControl.value)
    }
    @Test fun mailboxFromAnotherOwnerNeverPreparesControl() = runTest {
        val f=SyntheticSurfaceRepo();val c=f.ready()
        val wrong=Json.parseToJsonElement(f.command("horn")).jsonObject
        f.host.action=JsonObject(wrong.toMutableMap().apply { put("ownerID",JsonPrimitive("synthetic_foreign_owner")) }).toString()
        assertNull(c.consumePendingAction());assertNull(c.pendingControl.value)
    }
    @Test fun alreadyRunningHostPollsMailboxWithoutRepositoryChanges() = runTest {
        val f=SyntheticSurfaceRepo();val c=f.ready()
        c.start(backgroundScope);runCurrent()
        f.host.action=f.command("unlock")
        advanceTimeBy(901);runCurrent()
        assertEquals("SURFACE_ACTION_UNSUPPORTED",c.state.value.errorCode)
        c.stop()
    }
}
